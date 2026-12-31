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
set +x
set -euo pipefail
umask 077
source "$(dirname "$0")/backup-schema.sh"

SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
ENV_FILE="${ENV_FILE:-$SERVER_ROOT/.env}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-quizzy-mysql}"
BACKUP_DIR="${BACKUP_DIR:-$SERVER_ROOT/backups/db}"
DB="${DB_NAME:-fit_app}"
VERIFY_DB="${VERIFY_DB:-fit_app_verify_${BASHPID}_${RANDOM}}"

[[ $VERIFY_DB =~ ^[a-zA-Z0-9_]+$ && $DB =~ ^[a-zA-Z0-9_]+$ && ${VERIFY_DB,,} != ${DB,,} ]] || exit 1
DUMP="${1:-}"
if [ -z "$DUMP" ]; then
  candidates=$(ls -1t -- "$BACKUP_DIR"/"$DB"-????????-??????.sql.gz 2>/dev/null) || candidates=
  DUMP=${candidates%%$'\n'*}
fi
if [ -z "$DUMP" ] || [ ! -f "$DUMP" ] || [ -L "$DUMP" ]; then
  echo "❌ 找不到要演练的备份文件（看 $BACKUP_DIR）" >&2
  exit 1
fi

MY() { docker exec -i -e MYSQL_PWD "$MYSQL_CONTAINER" mysql -uroot --default-character-set=utf8mb4 "$@"; }

# 不在 [[ ... ]] 内执行查询。客户端可能在输出正确数字之后断连并返回非零。
require_zero() {
  local value
  value=$(MY "$@") || return 1
  [[ $value == 0 ]]
}

created=0
interrupted=0
receipt_state=pending
# 锁目录本身就是阻断标记。先登记未决，再移走原回执。任一步结果不明都保留现场。
settle_receipt() {
  local status=$1 checksum
  (( interrupted == 0 )) || return 1
  [[ ! -e $DUMP.verified && ! -L $DUMP.verified ]] || return 1
  case $receipt_state in
    withdrawn)
      [[ -f $dump_lock/receipt && ! -L $dump_lock/receipt ]] || return 1
      if (( status == 0 )); then
        checksum=$(sha256sum < "$DUMP") || return 1
        check_receipt "$dump_lock/receipt" "${checksum%% *}" || return 1
        mv -T -- "$dump_lock/receipt" "$DUMP.verified" || return 1
        check_receipt "$DUMP.verified" "${checksum%% *}" || return 1
      else
        rm -- "$dump_lock/receipt" || return 1
        echo "已撤下同步回执，请核查在途传输及异地副本：${DUMP##*/}" >&2
      fi ;;
    absent) ;; # 旧备份没有回执，禁止补发。
    *) return 1 ;;
  esac
  rm -- "$dump_lock/verifying" || return 1
  unlock_dump
}

finish_verify() {
  local status=$?
  trap - EXIT
  unlock_transition || status=1
  if (( created )); then
    if ! MY -e "DROP DATABASE IF EXISTS \`$VERIFY_DB\`;" >/dev/null 2>&1 ||
       ! require_zero -BN -e "SELECT COUNT(*) FROM information_schema.schemata WHERE schema_name='$VERIFY_DB'"; then
      echo '未能确认清理临时库，保持隔离并核查残留' >&2
      status=1
    fi
  fi
  if [[ -n $dump_lock ]] && ! settle_receipt "$status"; then
    echo "复验未决，保留成品锁并暂停同步与轮换，请人工核对原件及回执：${DUMP##*/}" >&2
    status=1
  fi
  if (( status == 0 )); then echo "✅ 恢复演练通过：这份备份可以恢复成可用的库"; fi
  exit "$status"
}
trap finish_verify EXIT
trap 'interrupted=1; exit 143' TERM
trap 'interrupted=1; exit 130' INT
trap 'interrupted=1; exit 129' HUP

# 按实际父目录识别受控成品，包括裸文件名、相对路径和带 ./ 的路径。
# 同一份文件复验期间先收回回执，成功且字节仍匹配才原样归还。旧备份不补回执。
parent=$(dirname -- "$DUMP")
if [[ $parent -ef $BACKUP_DIR && ${DUMP##*/} =~ ^[a-zA-Z0-9_]+-[0-9]{8}-[0-9]{6}\.sql\.gz$ ]]; then
  DUMP="$BACKUP_DIR/${DUMP##*/}"
  lock_transition "$BACKUP_DIR"
  lock_dump "$DUMP"
  printf '%s\n' pending > "$dump_lock/verifying"
  # 未决成品锁已可见。后续移动回执和数据库复验都不占用目录短锁。
  unlock_transition
  [[ -f $DUMP && ! -L $DUMP && ! -L $DUMP.verified ]] || exit 1
  if [[ -e $DUMP.verified ]]; then
    [[ -f $DUMP.verified ]] || exit 1
    mv -T -- "$DUMP.verified" "$dump_lock/receipt"
    [[ ! -e $DUMP.verified && ! -L $DUMP.verified && -f $dump_lock/receipt && ! -L $dump_lock/receipt ]] || exit 1
    receipt_state=withdrawn
  else
    receipt_state=absent
  fi
fi
ROOT_PW=$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' "$ENV_FILE" | head -1)
if [ -z "$ROOT_PW" ]; then
  echo "❌ 读不到 MYSQL_ROOT_PASSWORD（$ENV_FILE）" >&2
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

export MYSQL_PWD="$ROOT_PW"

check_dump_rows "$DUMP"
manifest=$(gzip -dc -- "$DUMP" | awk '/^-- fit-app-schema-/ {print}')
native=0
if [[ $manifest =~ ^--\ fit-app-schema-v2\ native_update_grant\ [1-9][0-9]*\ [0-9a-f]{64}$ ]]; then
  native=1
elif [[ -n $manifest ]]; then
  [[ $manifest =~ ^--\ fit-app-schema-v1\ [1-9][0-9]*\ [0-9a-f]{64}$ ]] || { echo "备份结构摘要无效" >&2; exit 1; }
elif [[ ${REQUIRE_MANIFEST:-0} == 1 ]]; then
  echo "本次部署备份缺少结构摘要" >&2
  exit 1
fi

echo "==> 演练对象：$DUMP（$(du -h "$DUMP" | cut -f1)）"

MY -e "CREATE DATABASE \`$VERIFY_DB\` DEFAULT CHARACTER SET utf8mb4;"
created=1

echo "==> 灌入临时库 $VERIFY_DB"
gunzip -c "$DUMP" | MY "$VERIFY_DB" >/dev/null 2>&1 || { echo '导入临时库失败' >&2; exit 1; }

# 判据 ②：新版本增删表、改列均不影响本次备份的结构基线。
names=$(MY -BN "$VERIFY_DB" -e 'SHOW TABLES')
actual=$(schema_manifest "$VERIFY_DB" "$names")
if [[ -z $manifest ]]; then
  echo "旧备份无摘要，严格比对当前业务库"
  live=$(MY -BN "$DB" -e 'SHOW TABLES')
  expected=$(schema_manifest "$DB" "$live")
elif (( native )); then
  expected=${manifest#-- fit-app-schema-v2 native_update_grant }
else
  expected=${manifest#-- fit-app-schema-v1 }
fi
[[ $actual == "$expected" ]] || { echo "恢复库表数量或结构不一致" >&2; exit 1; }
RES_TABLES=${actual%% *}
grant_found=0
history_found=0
while IFS= read -r table; do
  case "${table,,}" in
    native_update_grant) grant_found=1 ;;
    flyway_native_update_history) history_found=1 ;;
    log_error_group|log_error_event|log_audit|traffic_event)
      require_zero -BN "$VERIFY_DB" -e "SELECT COUNT(*) FROM $table" </dev/null ||
        { echo "未能确认日志或访问表为空" >&2; exit 1; } ;;
  esac
done <<< "$names"
(( native == grant_found && native == history_found )) ||
  { echo '邀请表、迁移历史与转储基线不符' >&2; exit 1; }
if (( native )); then
  check=$(MY -BN "$VERIFY_DB" <<'SQL'
SELECT COUNT(*) FROM native_update_grant;
SELECT COUNT(*) FROM information_schema.referential_constraints r
  JOIN information_schema.key_column_usage k USING (constraint_schema, constraint_name, table_name)
 WHERE r.constraint_schema=DATABASE() AND r.table_name='native_update_grant'
   AND r.delete_rule='CASCADE' AND k.column_name='user_id'
   AND k.referenced_table_schema=DATABASE() AND k.referenced_table_name='user'
   AND k.referenced_column_name='id';
SQL
  )
  [[ $check == $'0\n1' ]] || { echo '恢复库含邀请行或缺少注销级联' >&2; exit 1; }
fi
echo "✅ 表数量一致：$RES_TABLES 张"

# 判据 ③：预置食物库非空（它来自迁移种子，必然存在；为空说明 dump 被截断了）
FOOD_ROWS=$(MY -N -e "SELECT COUNT(*) FROM \`$VERIFY_DB\`.food")
if [[ ! $FOOD_ROWS =~ ^[1-9][0-9]*$ ]]; then
  echo "❌ 无法确认恢复库的 food 表非空" >&2
  exit 1
fi
echo "✅ 预置食物库非空：$FOOD_ROWS 行"
