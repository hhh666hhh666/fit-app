#!/usr/bin/env bash
# 把备份同步到阿里云 OSS（异地副本，见 ADR 0026）。
#
# 用法：
#   bash backup-to-oss.sh
#
# 异地副本防的是「服务器整个没了」——所以它只关心「手上还有没有一整套数据」，
# **不需要留历史版本**（那是本地快照的职责）。由此有两条与本地备份不同的做法：
#   * 图片推的是 `uploads/` 的**当前状态**，刻意**不推** backups/uploads/ 下的快照目录
#     —— OSS 没有硬链接，30 份快照推上去会变成 30 份完整拷贝（占用放大 30 倍）；
#   * 只复制有校验回执的数据库成品，不递归扫描备份目录和隔离副本。
#
# 前置：服务器上装好并配置好 ossutil（见 deploy/README.md 的「异地备份」一节），
#       .env 里放 OSS_BUCKET。
set -euo pipefail
umask 077
source "$(dirname "$0")/backup-schema.sh"

SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
ENV_FILE="${ENV_FILE:-$SERVER_ROOT/.env}"
OSSUTIL="${OSSUTIL:-ossutil}"

# 桶名从 .env 读（与口令同一种做法：配置不进仓库）
OSS_BUCKET="${OSS_BUCKET:-$(sed -n 's/^OSS_BUCKET=//p' "$ENV_FILE" 2>/dev/null | head -1)}"
PREFIX="${OSS_PREFIX:-fit-app}"

# 没配桶 ＝ 还没启用异地备份，**优雅跳过**（退出 0），不是失败。
# 这样「先发版、桶以后再说」不会让每天的定时任务在日志里刷错误。
# 反过来说：桶配了却同步不了，那是真问题，下面照常报错退出。
if [ -z "$OSS_BUCKET" ]; then
  echo "ℹ️ 未配置 OSS_BUCKET（$ENV_FILE）——跳过异地同步（配好桶名与 ossutil 后会自动生效）"
  exit 0
fi
if ! command -v "$OSSUTIL" >/dev/null 2>&1; then
  echo "❌ 找不到 ossutil（$OSSUTIL）；安装与配置见 deploy/README.md" >&2
  exit 1
fi

sync_dir() {
  local src="$1" dst="$2"
  if [ ! -d "$src" ]; then
    echo "ℹ️ 跳过（本地不存在）：$src"
    return 0
  fi
  # -u：只传新增与更新的，天然增量；-r 递归
  "$OSSUTIL" cp -r -u "$src" "oss://$OSS_BUCKET/$dst" >/dev/null
  echo "✅ 已同步 $src → oss://$OSS_BUCKET/$dst"
}

db_dir="$SERVER_ROOT/backups/db"
db_name=${DB_NAME:-fit_app}
[[ $db_name =~ ^[a-zA-Z0-9_]+$ && ${db_name,,} != mysql && -d $db_dir && ! -L $db_dir ]] ||
  { echo '数据库备份目录或库名无效，停止同步' >&2; exit 1; }
stage=$(mktemp -d)
inflight=
finish_sync() {
  local status=$?
  trap - EXIT
  unlock_dump || status=1
  unlock_transition || status=1
  unlock_batch || status=1
  if [[ -n $inflight ]]; then
    echo "在途结果未确认，禁止重传。请核查本机原件、异地对象及其历史版本：$inflight" >&2
    status=1
  fi
  rm -f -- "$stage"/*.sql.gz || status=1
  rmdir -- "$stage" || status=1
  exit "$status"
}
trap finish_sync EXIT
trap 'exit 143' TERM
trap 'exit 130' INT
trap 'exit 129' HUP

# 整批先验。记下原件和回执的文件身份，轮换后同名文件须等下一批重新核验。
declare -A identities digests
shopt -s nullglob
lock_batch "$db_dir"
begin_batch_step "$db_dir"
unlock_transition
business_ready=0
for dump in "$db_dir"/*.sql.gz; do
  name=${dump##*/}
  [[ $name =~ ^($db_name|mysql)-[0-9]{8}-[0-9]{6}\.sql\.gz$ ]] || continue
  lock_dump "$dump"
  [[ ! -e $dump.inflight && ! -L $dump.inflight ]] ||
    { echo "存在未核对的在途记录，禁止重传：$name" >&2; exit 1; }
  [[ -f $dump && ! -L $dump && ! -L $dump.verified ]] || exit 1
  if [[ ! -f $dump.verified ]]; then
    unlock_dump
    echo '跳过没有校验回执的历史备份，请单独核实' >&2
    continue
  fi
  identities[$name]=$(stat -c '%d:%i:%s:%y' -- "$dump" "$dump.verified")
  # 只上传本次核验的私有副本，避免轮换或原路径被替换后误传。
  cp -pP -- "$dump" "$stage/$name"
  [[ -f $stage/$name && ! -L $stage/$name ]] || exit 1
  checksum=$(sha256sum < "$stage/$name")
  digests[$name]=${checksum%% *}
  check_receipt "$dump.verified" "${digests[$name]}" || { echo '备份与校验回执不符，停止外传' >&2; exit 1; }
  unlock_dump
  check_dump_rows "$stage/$name"
  if [[ $name == "$db_name"-* ]]; then business_ready=1; fi
done
(( business_ready )) || { echo '没有带有效回执的业务库备份，停止同步' >&2; exit 1; }

still_eligible() {
  local current original copy
  [[ -f $dump && ! -L $dump && -f $file && ! -L $file ]] || return 1
  check_receipt "$dump.verified" "${digests[$name]}" || return 1
  current=$(stat -c '%d:%i:%s:%y' -- "$dump" "$dump.verified") || return 1
  [[ $current == "${identities[$name]}" ]] || return 1
  original=$(sha256sum < "$dump") || return 1
  copy=$(sha256sum < "$file") || return 1
  [[ ${original%% *} == "${digests[$name]}" && $original == "$copy" ]]
}

# 每份启动前与撤销、轮换串行。进程一旦启动即视为在途，释放锁后才等待网络。
# 仅在上传命令成功且再次核实资格后移除记录。中断或在途撤权须人工核对远端。
for file in "$stage"/*.sql.gz; do
  name=${file##*/}
  dump="$db_dir/$name"
  started=$(date -u +%FT%TZ)
  begin_batch_step "$db_dir"
  lock_dump "$dump"
  [[ ! -e $dump.inflight && ! -L $dump.inflight ]] && still_eligible ||
    { echo "待传备份已失去同步资格，停止上传：$name" >&2; exit 1; }
  (set -C; printf '%s %s\n' "$started" "${digests[$name]}" > "$dump.inflight")
  inflight=$name
  echo "数据库备份进入在途状态：$name" >&2
  "$OSSUTIL" cp -u "$file" "oss://$OSS_BUCKET/$PREFIX/db/$name" >/dev/null &
  upload_pid=$!
  unlock_dump
  unlock_transition
  wait "$upload_pid"
  lock_dump "$dump"
  [[ -f $dump.inflight && ! -L $dump.inflight ]] && still_eligible || exit 1
  rm -- "$dump.inflight"
  inflight=
  unlock_dump
done
unlock_batch
shopt -u nullglob
sync_dir "$SERVER_ROOT/uploads" "$PREFIX/uploads"

echo "✅ 异地同步完成"
