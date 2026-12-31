#!/usr/bin/env bash
# 只使用临时目录、合成转储和本地命令替身。运行原始备份、复验与同步脚本。
set -euo pipefail
umask 077
exec </dev/null
scripts=$(cd "$(dirname "$0")" && pwd -P)
export scripts
root=$(mktemp -d /tmp/fit-receipts.XXXXXXXX)
trap 'cd / && rm -rf -- "$root"' EXIT
cd "$root"
mkdir bin tmp
export PATH="$root/bin:/usr/bin:/bin" TMPDIR="$root/tmp" ENV_FILE="$root/config"
export DB_NAME=fixture MYSQL_CONTAINER=fixture VERIFY_DB=fixture_verify VERIFY_MAX_MB=8
export BACKUP_KEEP=30 REQUIRE_MANIFEST=1 OSS_BUCKET=fixture OSS_PREFIX=test OSSUTIL="$root/bin/ossutil"
printf 'MYSQL_ROOT_PASSWORD=%s\n' fixture > "$ENV_FILE"

fail() {
  printf '备份回执回归失败，场景 %s，%s\n' "${scenario:-初始化}" "$1" >&2
  cat "$root/result" >&2
  exit 1
}
trap 'fail "第 $LINENO 行"' ERR
expect() {
  local expected=$1 status=0
  shift
  "$@" > "$root/result" 2>&1 || status=$?
  if [[ $expected == fail ]]; then
    (( status > 0 && status < 124 )) || fail "预期失败，实际退出 $status"
  else
    [[ $status == "$expected" ]] || fail "预期退出 $expected，实际退出 $status"
  fi
}
fixture() {
  export SERVER_ROOT="$root/$1"
  export BACKUP_DIR="$SERVER_ROOT/backups/db"
  mkdir -p "$BACKUP_DIR"
  : > "$SERVER_ROOT/uploads.log"
}

cat > bin/docker <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ $1 == inspect ]]; then echo true; exit; fi
[[ $1 == exec && $* == *' fixture '* ]]
answer() {
  if [[ $1 == "$QUERY" ]]; then
    echo "$QUERY/$FAULT" > "$SERVER_ROOT/injected"
    case $FAULT in
      empty) return ;;
      malformed) echo invalid; return ;;
      wrong)
        case $1 in
          food) echo 0 ;;
          grant) printf '1\n1\n' ;;
          *) echo 1 ;;
        esac
        return ;;
      exit) echo "$2"; exit 9 ;;
    esac
  fi
  echo "$2"
}
case "$*" in
  *' mysqldump '*) echo 'SELECT 1;' ;;
  *'SHOW TABLES'*|*'SHOW CREATE TABLE'*)
    printf 'food\nlog_audit\n'
    if [[ $VERSION == v2 ]]; then printf 'native_update_grant\nflyway_native_update_history\n'; fi ;;
  *'CREATE DATABASE '*) ;;
  *'DROP DATABASE '*) answer drop 0 ;;
  *'information_schema.schemata'*) answer cleanup 0 ;;
  *'COUNT(*) FROM log_audit'*) answer log 0 ;;
  *'.food'*) answer food 7 ;;
  *)
    sql=$(cat)
    if [[ $sql == *'information_schema.referential_constraints'* ]]; then
      answer grant $'0\n1'
    else
      [[ $sql == *"-- fit-app-schema-$VERSION "* ]]
    fi ;;
esac
MOCK

# 第一份已交给上传命令，第二份已暂存。此时同步制造变更，无需依赖 sleep 猜测时序。
cat > "$OSSUTIL" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
[[ $# == 4 && $1 == cp && $2 == -u && $4 == "oss://fixture/test/db/${3##*/}" ]]
echo "${3##*/}" >> "$SERVER_ROOT/uploads.log"
[[ ${3##*/} == "${first##*/}" ]] || exit 0
[[ -f ${3%/*}/${second##*/} && -f $first.inflight && -f $second.verified ]]
case $action in
  revoke|inflight)
    target=$second
    if [[ $action == inflight ]]; then target=$first; fi
    status=0
    VERIFY_MAX_MB=0 bash "$scripts/restore-verify.sh" "$target" || status=$?
    [[ $status == 3 && ! -e $target.verified ]] ;;
  rotate|rotate_inflight)
    source "$scripts/backup-schema.sh"
    status=0
    rotate_dumps "$BACKUP_DIR/$DB_NAME" 1 || status=$?
    if [[ $action == rotate ]]; then
      [[ $status == 0 && ! -e $second && ! -e $second.verified ]]
    else
      [[ $status != 0 && -f $first && ! -e $first.verified ]]
    fi ;;
  missing) rm -- "$second.verified" ;;
  replace)
    mv -- "$second" "$second.old"
    cp -p -- "$second.old" "$second" ;;
  interrupt) [[ $PPID == "$sync_pid" ]] ;;
  success|failure) ;;
  *) exit 1 ;;
esac
touch "$SERVER_ROOT/hook"
if [[ $action == interrupt ]]; then kill -TERM "$PPID"; fi
if [[ $action == failure ]]; then exit 9; fi
MOCK
chmod +x bin/*
[[ $(command -v docker) == "$root/bin/docker" ]]

sync_batch() {
  timeout 30 bash -c 'export sync_pid=$$; exec bash "$0"' "$scripts/backup-to-oss.sh"
}
deny_sync() {
  expect fail sync_batch
  [[ ! -s $SERVER_ROOT/uploads.log ]]
}

# 先由备份脚本发布真实压缩包与匹配回执，再逐项注入查询故障。
export VERSION QUERY='' FAULT=''
for VERSION in v1 v2; do
  scenario="$VERSION 正常发布和恢复"
  fixture "$VERSION"
  expect 0 bash "$scripts/backup-mysql.sh" --print-path
  dump=$(< "$root/result")
  [[ $dump == "$BACKUP_DIR/"*.sql.gz && -f $dump.verified ]]
  cp "$dump.verified" "$SERVER_ROOT/receipt"
  expect 0 bash "$scripts/restore-verify.sh" "$dump"
  cmp "$SERVER_ROOT/receipt" "$dump.verified"
  rm -- "$dump.verified"
  expect 0 bash "$scripts/restore-verify.sh" "$dump"
  [[ ! -e $dump.verified ]]
  queries=(log cleanup food drop)
  if [[ $VERSION == v2 ]]; then queries+=(grant); fi
  for QUERY in "${queries[@]}"; do
    for FAULT in exit empty malformed wrong; do
      if [[ $QUERY == drop && $FAULT != exit ]]; then continue; fi
      scenario="$VERSION $QUERY/$FAULT"
      cp "$SERVER_ROOT/receipt" "$dump.verified"
      rm -f "$SERVER_ROOT/injected"
      expect fail bash "$scripts/restore-verify.sh" "$dump"
      [[ $(< "$SERVER_ROOT/injected") == "$QUERY/$FAULT" && ! -e $dump.verified ]]
      [[ $(< "$root/result") != *'恢复演练通过'* ]]
      deny_sync
    done
  done
  QUERY='' FAULT=''
done
for QUERY in log cleanup drop; do
  scenario="v2 阻止发布 $QUERY"
  fixture "reject-$QUERY"
  FAULT=exit expect fail bash "$scripts/backup-mysql.sh" --print-path
  [[ $(< "$SERVER_ROOT/injected") == "$QUERY/exit" && -z $(ls -A "$BACKUP_DIR") ]]
done
QUERY=''
echo 'v1、v2 异常查询、临时库清理失败、撤销回执及阻止发布通过'

receipt() { sha256sum < "$1" | cut -d' ' -f1 > "$1.verified"; }
fixture paths
name=fixture-20260101-000000.sql.gz
dump="$BACKUP_DIR/$name"
echo 'SELECT 1;' | gzip > "$dump"
for entry in absolute relative dot latest bare; do
  case $entry in
    absolute) args=("$dump") ;;
    relative) args=("paths/backups/db/$name") ;;
    dot) args=("$BACKUP_DIR/./$name") ;;
    latest) args=() ;;
    bare) args=("$name") ;;
  esac
  for limit in 0 8; do
    scenario="$entry 上限 $limit MB"
    receipt "$dump"
    expected=1
    if [[ $limit == 0 ]]; then expected=3; fi
    (
      if [[ $entry == bare ]]; then cd "$BACKUP_DIR"; fi
      VERIFY_MAX_MB=$limit expect "$expected" bash "$scripts/restore-verify.sh" "${args[@]}"
    )
    [[ -f $dump && ! -e $dump.verified ]]
    deny_sync
  done
done
scenario='受控目录和文件名边界'
for other in "$root/$name" "$BACKUP_DIR/unrelated.sql.gz"; do
  cp "$dump" "$other"
  receipt "$other"
  expect fail bash "$scripts/restore-verify.sh" "$other"
  [[ -f $other.verified ]]
done

# Git Bash 默认可能将 ln -s 降级为复制，显式选用系统文件模拟的符号链接。
scenario='成品和回执的符号链接'
link="$BACKUP_DIR/fixture-20260101-000001.sql.gz"
MSYS=winsymlinks:sys ln -s "$dump" "$link"
receipt "$link"
expect fail bash "$scripts/restore-verify.sh" "$link"
[[ -L $link && -f $link.verified ]]
deny_sync
rm -- "$link" "$link.verified"
MSYS=winsymlinks:sys ln -s "$root/$name.verified" "$dump.verified"
expect fail bash "$scripts/restore-verify.sh" "$dump"
[[ -L $dump.verified && -f $root/$name.verified ]]
deny_sync
echo '路径别名、默认最新入口的超限、缺摘要、撤回范围与符号链接限制通过'

export action first second
for action in success revoke rotate missing replace interrupt failure inflight rotate_inflight; do
  scenario="批量同步 $action"
  fixture "batch-$action"
  first="$BACKUP_DIR/$name"
  second="$BACKUP_DIR/fixture-20260101-000001.sql.gz"
  cp "$dump" "$first"
  echo 'SELECT 2;' | gzip > "$second"
  touch -t 200001010000 "$second"
  if [[ $action == rotate_inflight ]]; then touch -t 199901010000 "$first"; fi
  receipt "$first"
  receipt "$second"
  expected=fail
  if [[ $action == success ]]; then expected=0; fi
  expect "$expected" sync_batch
  [[ -e $SERVER_ROOT/hook && ! -e $first.lock && ! -e $second.lock && ! -e $second.inflight ]]
  if [[ $action == success ]]; then
    [[ $(< "$SERVER_ROOT/uploads.log") == "$name"$'\n'"${second##*/}" && ! -e $first.inflight ]]
  else
    [[ $(< "$SERVER_ROOT/uploads.log") == "$name" ]]
    case $action in
      revoke|rotate|missing) [[ ! -e $first.inflight && ! -e $second.verified ]] ;;
      replace) [[ ! -e $first.inflight && -f $second.verified ]] ;;
      interrupt|failure|inflight|rotate_inflight)
        digest=$(sha256sum < "$first")
        [[ $(< "$first.inflight") == *" ${digest%% *}" ]]
        : > "$SERVER_ROOT/uploads.log"
        deny_sync ;;
    esac
  fi
done
echo '批量同步、撤回、轮换、回执消失、中断与在途记录阻止重传通过'
