#!/usr/bin/env bash
# 备份 fit_app 库（见 ADR 0026）。
#
# 用法：
#   bash backup-mysql.sh        # 手工跑；每日定时与「部署前钩子」调的都是它
#
#   bash backup-mysql.sh --print-path   # 部署时仅向标准输出写入成功落盘的文件路径
# 备份失败必须返回非零，部署脚本还会核对返回的文件。
#
# ⚠️ 两道保险（2026-10-19 加，起因是容器被 OOM 时留下 2.8K 的半截备份）：
#   ① 内存闸：备份前看 quizzy-mysql 的 cgroup 余量，低于阈值就明确失败，不去撞墙；
#   ② 原子落盘：先写 `.part`，校验通过才发布——失败时备份目录里不会留下
#      「看着像备份」的半截文件（0 字节文件比没有备份更危险）。
#
# ⚠️ 库仍在**别人的容器**里（quizzy-mysql，ADR 0005）：dump 走 `docker exec`，
#    不连宿主的 3306（那是 quizzy 自己的映射）。
set +x
set -euo pipefail
umask 077

SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
ENV_FILE="${ENV_FILE:-$SERVER_ROOT/.env}"
MYSQL_CONTAINER="${MYSQL_CONTAINER:-quizzy-mysql}"
BACKUP_DIR="${BACKUP_DIR:-$SERVER_ROOT/backups/db}"
KEEP="${BACKUP_KEEP:-30}"
DB="${DB_NAME:-fit_app}"
[[ $DB =~ ^[a-zA-Z0-9_]+$ && ${DB,,} != mysql ]] || exit 1
# 容器内存余量阈值（MB）。实测一次 dump 只多 6–7MB，32MB 是「明显异常才挡」的口径。
MIN_HEADROOM_MB="${MIN_HEADROOM_MB:-32}"

# 口令从 .env 读：① 不进仓库；② 用 MYSQL_PWD 传给客户端而不是 -p 参数——
# 命令行参数会出现在 ps 里，同一个实例上 quizzy 也在跑，没必要让别人看见。
ROOT_PW=$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' "$ENV_FILE" | head -1)
if [ -z "$ROOT_PW" ]; then
  echo "❌ 读不到 MYSQL_ROOT_PASSWORD（$ENV_FILE）" >&2
  exit 1
fi

# 容器必须在跑。只**检查**——绝不上拉/重建/停止别人的容器（ADR 0005）。
if ! docker inspect -f '{{.State.Running}}' "$MYSQL_CONTAINER" 2>/dev/null | grep -q true; then
  echo "❌ MySQL 容器 $MYSQL_CONTAINER 没在运行，无法备份" >&2
  exit 1
fi

# 内存闸：只读 cgroup v1 路径，取不到就跳过（别因平台差异挡住备份）。
CGROUP="/sys/fs/cgroup/memory/docker/$(docker inspect -f '{{.Id}}' "$MYSQL_CONTAINER" 2>/dev/null)"
if [ -r "$CGROUP/memory.usage_in_bytes" ] && [ -r "$CGROUP/memory.limit_in_bytes" ]; then
  USAGE=$(cat "$CGROUP/memory.usage_in_bytes")
  LIMIT=$(cat "$CGROUP/memory.limit_in_bytes")
  HEADROOM=$(((LIMIT - USAGE) / 1048576))
  echo "ℹ️ 容器 $MYSQL_CONTAINER 内存余量 ${HEADROOM}MB（阈值 ${MIN_HEADROOM_MB}MB）" >&2
  if [ "$HEADROOM" -lt "$MIN_HEADROOM_MB" ]; then
    echo "❌ 余量不足 ${MIN_HEADROOM_MB}MB（$((USAGE / 1048576))MB / $((LIMIT / 1048576))MB），" \
      "跳过备份以免把共用 MySQL 顶到 OOM" >&2
    exit 1
  fi
fi

mkdir -p "$BACKUP_DIR"
OUT="$BACKUP_DIR/${DB}-$(date +%Y%m%d-%H%M%S).sql.gz"
TMP=$(mktemp -- "$OUT.XXXXXXXX.part")
# 失败（含管道中途断掉）时把半成品删掉：目录里只允许出现校验过的正式文件。
trap 'rm -f "$TMP"' EXIT

# --single-transaction：InnoDB 一致性快照，不锁表（同一个实例上 quizzy 还在读写）
# 列举后显式指定业务表，避免两步间新建的诊断表混入全库转储。
export MYSQL_PWD="$ROOT_PW"
client=(docker exec -e MYSQL_PWD "$MYSQL_CONTAINER")
tables=$("${client[@]}" mysql -uroot -BN "$DB" -e 'SHOW TABLES')
MY() { "${client[@]}" mysql -uroot --default-character-set=utf8mb4 "$@"; }
source "$(dirname "$0")/backup-schema.sh"
manifest=$(schema_manifest "$DB" "$tables")
business=() schema=()
native=0
history=0
while read -r table; do
  [[ $table =~ ^[a-zA-Z0-9_]+$ ]] || exit 1
  case "${table,,}" in
    log_error_group|log_error_event|log_audit|traffic_event) schema+=("$table") ;;
    native_update_grant) schema+=("$table"); native=1 ;;
    flyway_native_update_history) business+=("$table"); history=1 ;;
    *) business+=("$table") ;;
  esac
done <<< "$tables"
(( ${#business[@]} > 0 )) || exit 1
(( native == history )) || { echo '邀请表与专用迁移历史不一致' >&2; exit 1; }
dump=("${client[@]}" mysqldump -uroot --single-transaction --default-character-set=utf8mb4)
"${dump[@]}" "$DB" "${business[@]}" | gzip > "$TMP"
if (( ${#schema[@]} )); then
  "${dump[@]}" --no-data "$DB" "${schema[@]}" | gzip >> "$TMP"
fi
after_tables=$("${client[@]}" mysql -uroot -BN "$DB" -e 'SHOW TABLES')
[[ $tables == "$after_tables" ]] || exit 1
after_manifest=$(schema_manifest "$DB" "$after_tables")
[[ $manifest == "$after_manifest" ]] || exit 1
unset MYSQL_PWD
check_dump_rows "$TMP"
# 元数据与 SQL 一起原子发布、轮换和异地复制。原生 mysql 恢复时将其当作注释。
if (( native )); then
  printf '\n-- fit-app-schema-v2 native_update_grant %s\n' "$manifest" | gzip >> "$TMP"
  # 不发布未实际恢复核验的邀请表结构。失败或超限均不出具同步回执。
  REQUIRE_MANIFEST=1 bash "$(dirname "$0")/restore-verify.sh" "$TMP" >/dev/null
else
  printf '\n-- fit-app-schema-v1 %s\n' "$manifest" | gzip >> "$TMP"
fi
gzip -t -- "$TMP"
publish_dump "$TMP" "$BACKUP_DIR/$DB"
rm -- "$TMP"
trap - EXIT

# 保留最近 $KEEP 份
rotate_dumps "$BACKUP_DIR/$DB" "$KEEP"

if [[ ${1:-} == --print-path ]]; then
  printf '%s\n' "$OUT"
else
  echo "✅ 库备份完成：$OUT（$(du -h "$OUT" | cut -f1)）"
fi
