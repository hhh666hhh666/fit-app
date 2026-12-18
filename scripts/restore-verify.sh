#!/usr/bin/env bash
# 恢复演练：证明「最新那份备份**真的能恢复**」（见 ADR 0026）。
#
# 用法：
#   bash restore-verify.sh              # 用最近一份备份演练
#   bash restore-verify.sh <文件.sql.gz> # 指定某一份
#
# 为什么要这一步：dump 命令返回 0 只说明「它没崩」，不说明「导出来的东西能用」。
# 没验过的备份不是备份，是安慰剂——真出事时才发现恢复不了，那比没有备份更伤人。
# 所以把它挂进发版流水线（每次发版顺手验一份），而不是靠人记得。
#
# 判据（刻意不比对「行数与线上库相等」——备份比当前早，本来就该不同）：
#   ① 导入全过程无错误（set -e + 管道失败可见）；
#   ② 恢复出的表名及结构与备份时一致，旧备份仍严格比对当前库；
#   ③ 预置数据表 food 非空（dump 若被截断成空壳，这里会兜住）。
set -euo pipefail

SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
ENV_FILE="${ENV_FILE:-$SERVER_ROOT/.env}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-quizzy-mysql}"
BACKUP_DIR="${BACKUP_DIR:-$SERVER_ROOT/backups/db}"
DB="${DB_NAME:-fit_app}"
VERIFY_DB="${VERIFY_DB:-fit_app_verify_${BASHPID}_${RANDOM}}"

ROOT_PW=$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' "$ENV_FILE" | head -1)
if [ -z "$ROOT_PW" ]; then
  echo "❌ 读不到 MYSQL_ROOT_PASSWORD（$ENV_FILE）" >&2
  exit 1
fi

DUMP="${1:-}"
if [ -z "$DUMP" ]; then
  DUMP=$(ls -1t "$BACKUP_DIR"/${DB}-*.sql.gz 2>/dev/null | head -1 || true)
fi
if [ -z "$DUMP" ] || [ ! -f "$DUMP" ] || [ -L "$DUMP" ]; then
  echo "❌ 找不到要演练的备份文件（看 $BACKUP_DIR）" >&2
  exit 1
fi

# ── 体积闸：过大的 dump 不往这个实例里灌 ──
# 这个 MySQL 与 quizzy 共用，容器内存上限只有 384MB。2026-10-16 实测踩过：
#   一份含 12.77MB 餐照的 15MB dump，灌入时把 mysqld 撑爆——内核 OOM-killer 直接杀了它
#   （`dmesg` 里 oom_memcg 指向 quizzy-mysql 的 cgroup），容器随之重启。
# 图片移出数据库之后 dump 只有 120K，演练是秒级的事；这道闸只为「万一又出现大 dump」
# 时不重演那次事故。要强行演练，把 VERIFY_MAX_MB 设大一点。
MAX_BYTES=$(( ${VERIFY_MAX_MB:-8} * 1024 * 1024 ))
DUMP_BYTES=$(stat -c %s "$DUMP")
if [ "$DUMP_BYTES" -gt "$MAX_BYTES" ]; then
  echo "⚠️ 跳过恢复演练：这份备份 $((DUMP_BYTES / 1024 / 1024))MB，超过上限 $((MAX_BYTES / 1024 / 1024))MB" >&2
  echo "   原因：该实例与 quizzy 共用、内存上限 384MB，灌大 dump 会把 mysqld 撑爆（2026-10-16 实测过一次）。" >&2
  echo "   要强行演练：VERIFY_MAX_MB=999 bash restore-verify.sh '$DUMP'" >&2
  exit 3
fi

[[ $VERIFY_DB =~ ^[a-zA-Z0-9_]+$ && $DB =~ ^[a-zA-Z0-9_]+$ && ${VERIFY_DB,,} != ${DB,,} ]] || exit 1
export MYSQL_PWD="$ROOT_PW"
MY() { docker exec -i -e MYSQL_PWD "$MYSQL_CONTAINER" mysql -uroot --default-character-set=utf8mb4 "$@"; }

source "$(dirname "$0")/backup-schema.sh"
manifest=$(gzip -dc -- "$DUMP" | awk '/^-- fit-app-schema-/ {print}')
if [[ -n $manifest ]]; then
  [[ $manifest =~ ^--\ fit-app-schema-v1\ [1-9][0-9]*\ [0-9a-f]{64}$ ]] || { echo "备份结构摘要无效" >&2; exit 1; }
elif [[ ${REQUIRE_MANIFEST:-0} == 1 ]]; then
  echo "本次部署备份缺少结构摘要" >&2
  exit 1
fi

# 临时库用完即删——异常路径也要清掉，别在共享实例上留垃圾
cleanup() { MY -e "DROP DATABASE IF EXISTS \`$VERIFY_DB\`;" >/dev/null 2>&1 || true; }

echo "==> 演练对象：$DUMP（$(du -h "$DUMP" | cut -f1)）"

MY -e "CREATE DATABASE \`$VERIFY_DB\` DEFAULT CHARACTER SET utf8mb4;"
trap cleanup EXIT

echo "==> 灌入临时库 $VERIFY_DB"
gunzip -c "$DUMP" | MY "$VERIFY_DB"

# 判据 ②：新版本增删表、改列均不影响本次备份的结构基线。
names=$(MY -BN "$VERIFY_DB" -e 'SHOW TABLES')
actual=$(schema_manifest "$VERIFY_DB" "$names")
if [[ -z $manifest ]]; then
  echo "旧备份无摘要，严格比对当前业务库"
  live=$(MY -BN "$DB" -e 'SHOW TABLES')
  expected=$(schema_manifest "$DB" "$live")
else
  expected=${manifest#-- fit-app-schema-v1 }
fi
[[ $actual == "$expected" ]] || { echo "恢复库表数量或结构不一致" >&2; exit 1; }
RES_TABLES=${actual%% *}
while IFS= read -r table; do
  case "${table,,}" in
    log_error_group|log_error_event|log_audit|traffic_event)
      [[ $(MY -BN "$VERIFY_DB" -e "SELECT COUNT(*) FROM $table" </dev/null) == 0 ]] || { echo "恢复库包含日志或访问明细" >&2; exit 1; } ;;
  esac
done <<< "$names"
echo "✅ 表数量一致：$RES_TABLES 张"

# 判据 ③：预置食物库非空（它来自迁移种子，必然存在；为空说明 dump 被截断了）
FOOD_ROWS=$(MY -N -e "SELECT COUNT(*) FROM \`$VERIFY_DB\`.food")
if [ "$FOOD_ROWS" -le 0 ]; then
  echo "❌ 恢复库的 food 表为空——dump 很可能被截断了" >&2
  exit 1
fi
echo "✅ 预置食物库非空：$FOOD_ROWS 行"

echo "✅ 恢复演练通过：这份备份可以恢复成可用的库"
