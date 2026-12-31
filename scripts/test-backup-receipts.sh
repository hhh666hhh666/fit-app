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
mkdir bin tmp faults
export PATH="$root/bin:/usr/bin:/bin" TMPDIR="$root/tmp" ENV_FILE="$root/config"
export FAULT_PATH="$root/faults:$PATH"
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

# 拦截指定成品的回执移动。中断发生在原回执已移入锁目录之后。
cat > faults/mv <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
src=${@: -2:1}
dst=${!#}
if [[ $src == "$target.verified" && $dst == "$target.lock/receipt" && $FAULT != restore ]]; then
  [[ -f $target.lock/verifying ]]
  echo "$FAULT" > "$SERVER_ROOT/injected"
  if [[ $FAULT == withdraw ]]; then exit 9; fi
  [[ $FAULT == interrupt && $PPID == "$verify_pid" ]]
  /usr/bin/mv "$@"
  kill -TERM "$PPID"
  exit 0
fi
if [[ $src == "$target.lock/receipt" && $dst == "$target.verified" && $FAULT == restore ]]; then
  echo "$FAULT" > "$SERVER_ROOT/injected"
  exit 9
fi
exec /usr/bin/mv "$@"
MOCK

# 在目录初检之后、删除旧件或登记上传之前，插入另一份备份的复验或占住短锁。
cat > faults/ls <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
cmd=${0##*/}
if [[ $cmd == date && ${STAMP:-} && $1 == '+%Y%m%d-%H%M%S' ]]; then
  echo "$STAMP"
  exit
fi
if [[ -d $BACKUP_DIR/.backup-batch.lock && ! -e $SERVER_ROOT/injected &&
      ( ( $cmd == ls && $1 == -1t ) || ( $cmd == date && $1 == -u ) ) ]]; then
  [[ ! -e $first.inflight && ! -s $SERVER_ROOT/uploads.log && -f $first && -f $first.verified ]]
  if [[ $FAULT == hold ]]; then
    mkdir -- "$BACKUP_DIR/.backup-transition.lock"
    echo hold > "$SERVER_ROOT/injected"
  else
    status=0
    bash "$scripts/restore-verify.sh" "$target" >&2 || status=$?
    [[ $status == 1 && -f $target.lock/verifying && -f $target.verified ]]
  fi
  touch "$SERVER_ROOT/hook"
fi
exec "/usr/bin/$cmd" "$@"
MOCK
cp faults/ls faults/date
cat > faults/ln <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
if [[ $FAULT == link && ${!#} == "$target" ]]; then
  [[ -f $target.verified && ! -e $target ]]
  echo link > "$SERVER_ROOT/injected"
  exit 9
fi
exec /usr/bin/ln "$@"
MOCK

# 第一份已交给上传命令，第二份已暂存。此时同步制造变更，无需依赖 sleep 猜测时序。
cat > "$OSSUTIL" <<'MOCK'
#!/usr/bin/env bash
set -euo pipefail
echo "${3##*/}" >> "$SERVER_ROOT/uploads.log"
[[ $# == 4 && $1 == cp && $2 == -u && $4 == "oss://fixture/test/db/${3##*/}" ]]
[[ -d $BACKUP_DIR/.backup-batch.lock ]]
case $action in
  nested) exit 1 ;; # 内层即使错误进入上传，也不能再递归。
  retry) exit 0 ;;
  fail_second)
    [[ ${3##*/} == "${second##*/}" ]] || exit 0
    [[ ! -e $first.inflight && -f $second.inflight ]]
    touch "$SERVER_ROOT/hook"
    exit 9 ;;
esac
[[ ${3##*/} == "${first##*/}" ]] || exit 0
[[ -f ${3%/*}/${second##*/} && -f $first.inflight && -f $second.verified ]]
case $action in
  pending_inflight)
    status=0
    PATH="$FAULT_PATH" target=$first FAULT=withdraw bash "$scripts/restore-verify.sh" "$first" || status=$?
    [[ $status == 1 && -f $first.lock/verifying && -f $first.verified ]] ;;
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
    [[ $status == 1 && -f $first && -f $first.verified && -f $second && -f $second.verified ]] ;;
  overlap)
    status=0
    action=nested bash "$scripts/backup-to-oss.sh" || status=$?
    [[ $status == 1 && -f $first.inflight ]] ;;
  orphan) cp "$first.inflight" "$BACKUP_DIR/mysql-20000101-000000.sql.gz.inflight" ;;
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
chmod +x bin/* faults/*
[[ $(command -v docker) == "$root/bin/docker" ]]

sync_batch() {
  timeout 30 bash -c 'export sync_pid=$$; exec bash "$0"' "$scripts/backup-to-oss.sh"
}
deny_sync() {
  expect fail sync_batch
  [[ ! -s $SERVER_ROOT/uploads.log ]]
}
rotate() (
  source "$scripts/backup-schema.sh"
  rotate_dumps "$BACKUP_DIR/$1" "$2"
)

# 复用真实 v1、v2 业务成品，固定名称与时间，保证 A 先发送也先轮换。
pair() {
  fixture "$VERSION-$1"
  first="$BACKUP_DIR/${2:-fixture}-20000101-000000.sql.gz"
  second="$BACKUP_DIR/fixture-20000101-000001.sql.gz"
  for f in "$first" "$second"; do
    cp "$published" "$f"
    cp "$original_receipt" "$f.verified"
  done
  touch -t 200001010000 "$first"
  touch -t 200001010001 "$second"
}

interleave() {
  local mode=$1 prefix=fixture keep=2 next
  scenario="$VERSION 检查后交错 $mode/$FAULT"
  if [[ $mode == system ]]; then prefix=mysql; keep=1; fi
  pair "$mode-$FAULT" "$prefix"
  target=$second
  next="$BACKUP_DIR/$prefix-20000101-000002.sql.gz"
  sha256sum -- "$first" "$first.verified" "$second" "$second.verified" > "$SERVER_ROOT/previous"
  case $mode in
    rotate) STAMP=20000101-000002 PATH="$FAULT_PATH" BACKUP_KEEP=2 expect 1 bash "$scripts/backup-mysql.sh" --print-path ;;
    system) STAMP=20000101-000002 PATH="$FAULT_PATH" BACKUP_KEEP=1 expect 1 bash "$scripts/backup-system-mysql.sh" ;;
    upload) PATH="$FAULT_PATH" expect 1 sync_batch ;;
  esac
  [[ -e $SERVER_ROOT/hook && $(< "$SERVER_ROOT/injected") == "$FAULT" ]]
  [[ ! -e $first.inflight && ! -s $SERVER_ROOT/uploads.log ]]
  if [[ $mode != upload ]]; then [[ -f $next && -f $next.verified ]]; fi
  if [[ $FAULT == hold ]]; then
    if [[ $mode == upload ]]; then
      expect 1 bash "$scripts/restore-verify.sh" "$second"
      [[ ! -e $second.lock ]]
    fi
    rmdir -- "$BACKUP_DIR/.backup-transition.lock"
  else
    deny_sync
    rm -- "$second.lock/verifying"
    rmdir -- "$second.lock"
  fi
  sha256sum --check --status "$SERVER_ROOT/previous"
  # 模拟已核清，轮换只删 A。上传场景原先无 C，应恢复发送 A、B。
  if [[ $mode != upload ]]; then
    expect 0 rotate "$prefix" "$keep"
    [[ ! -e $first && ! -e $first.verified && -f $next && -f $second ]]
  fi
  action=retry
  expect 0 sync_batch
  printf '%s\n' "$BACKUP_DIR"/*.sql.gz | sed 's|.*/||' > "$SERVER_ROOT/expected"
  cmp "$SERVER_ROOT/expected" "$SERVER_ROOT/uploads.log"
}

# C 签出回执或链接成品失败后不得占一个保留名额。D 成功后仍能上传 B、D。
publish_failure() {
  scenario="$VERSION 发布中断 $FAULT"
  pair "publish-$FAULT"
  target="$BACKUP_DIR/fixture-20000101-000002.sql.gz"
  STAMP=20000101-000002 PATH="$FAULT_PATH" BACKUP_KEEP=2 expect 1 bash "$scripts/backup-mysql.sh" --print-path
  [[ $(< "$SERVER_ROOT/injected") == "$FAULT" && ! -e $target && ! -e $target.verified && ! -e $target.lock ]]
  [[ -f $first && -f $first.verified && -f $second && -f $second.verified ]]
  BACKUP_KEEP=2 expect 0 bash "$scripts/backup-mysql.sh" --print-path
  local last
  last=$(< "$root/result")
  [[ ! -e $first && ! -e $first.verified && -f $second && -f $second.verified && -f $last && -f $last.verified ]]
  action=retry
  expect 0 sync_batch
  [[ $(< "$SERVER_ROOT/uploads.log") == "${second##*/}"$'\n'"${last##*/}" ]]
}

# 先由备份脚本发布真实压缩包与匹配回执，再逐项注入查询故障。
export VERSION QUERY='' FAULT='' action first second target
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
  QUERY=''
  published=$dump
  original_receipt="$SERVER_ROOT/receipt"
  for FAULT in withdraw restore interrupt; do
    scenario="$VERSION 回执移动 $FAULT"
    fixture "$VERSION-$FAULT"
    target="$BACKUP_DIR/${published##*/}"
    cp "$published" "$target"
    cp "$original_receipt" "$target.verified"
    PATH="$FAULT_PATH" expect 1 bash -c 'export verify_pid=$$; exec bash "$0" "$target"' \
      "$scripts/restore-verify.sh"
    [[ $(< "$SERVER_ROOT/injected") == "$FAULT" && $(< "$root/result") == *'人工核对'* ]]
    # 即使另有合格的旧备份，也不允许进入同步或轮换。
    old="$BACKUP_DIR/fixture-20000101-000000.sql.gz"
    cp "$published" "$old"
    cp "$original_receipt" "$old.verified"
    touch -t 200001010000 "$old"
    deny_sync
    expect 1 rotate "$DB_NAME" 1
    [[ -f $target.lock/verifying && -f $old && -f $old.verified ]]
    cmp "$published" "$target"
    if [[ $FAULT == withdraw ]]; then
      cmp "$original_receipt" "$target.verified"
    else
      [[ ! -e $target.verified ]]
      cmp "$original_receipt" "$target.lock/receipt"
    fi
  done
  for FAULT in restore link; do publish_failure; done
  FAULT=withdraw
  for mode in rotate system upload; do interleave "$mode"; done
  if [[ $VERSION == v2 ]]; then
    FAULT=hold
    for mode in rotate upload; do interleave "$mode"; done
  fi
  FAULT=''
done
echo '发布失败保全有效份数、检查后同库与跨库复验交错、短锁争用及核清后恢复通过'
for QUERY in log cleanup drop; do
  scenario="v2 阻止发布 $QUERY"
  fixture "reject-$QUERY"
  FAULT=exit expect fail bash "$scripts/backup-mysql.sh" --print-path
  [[ $(< "$SERVER_ROOT/injected") == "$QUERY/exit" && -z $(ls -A "$BACKUP_DIR") ]]
done
QUERY=''
echo 'v1、v2 异常查询、清理失败、回执撤回或归还失败、移动中断及阻止发布通过'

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

for action in success revoke rotate missing replace interrupt failure inflight pending_inflight rotate_inflight overlap orphan; do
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
  case $action in success|rotate|rotate_inflight|overlap) expected=0 ;; esac
  expect "$expected" sync_batch
  [[ ! -e $BACKUP_DIR/.backup-batch.lock ]]
  [[ -e $SERVER_ROOT/hook && ! -e $second.lock && ! -e $second.inflight ]]
  if [[ $action == pending_inflight ]]; then
    [[ -f $first.lock/verifying && $(< "$SERVER_ROOT/injected") == withdraw ]]
  else
    [[ ! -e $first.lock ]]
  fi
  if [[ $expected == 0 ]]; then
    [[ $(< "$SERVER_ROOT/uploads.log") == "$name"$'\n'"${second##*/}" && ! -e $first.inflight ]]
  else
    [[ $(< "$SERVER_ROOT/uploads.log") == "$name" ]]
    case $action in
      revoke|missing) [[ ! -e $first.inflight && ! -e $second.verified ]] ;;
      replace) [[ ! -e $first.inflight && -f $second.verified ]] ;;
      orphan)
        [[ ! -e $first.inflight && -f $second.verified && -f $BACKUP_DIR/mysql-20000101-000000.sql.gz.inflight ]]
        : > "$SERVER_ROOT/uploads.log"
        deny_sync ;;
      interrupt|failure|inflight|pending_inflight)
        digest=$(sha256sum < "$first")
        [[ $(< "$first.inflight") == *" ${digest%% *}" ]]
        : > "$SERVER_ROOT/uploads.log"
        deny_sync ;;
    esac
  fi
done
echo '批量同步、撤回、轮换、回执消失、中断与在途记录阻止重传通过'

# 先成功传 A，再让 B 失败。轮换依赖修改时间，上传依赖文件名，分开控制两种顺序。
# 另测只有目录锁、尚未登记任何在途文件时，另一批也不能先行同步或轮换。
for pending in newer older isolated system batch_lock; do
  scenario="目录暂停 $pending"
  fixture "pending-$pending"
  first="$BACKUP_DIR/fixture-20000101-000000.sql.gz"
  second="$BACKUP_DIR/fixture-20000101-000001.sql.gz"
  system="$BACKUP_DIR/mysql-20000101-000000.sql.gz"
  if [[ $pending == system ]]; then second=$system; fi
  echo 'SELECT 1;' | gzip > "$first"
  echo 'SELECT 2;' | gzip > "$second"
  receipt "$first"
  receipt "$second"
  touch -t 200001010000 "$first"
  touch -t 200001010001 "$second"
  oldest=$first
  if [[ $pending == older ]]; then
    touch -t 199901010000 "$second"
    oldest=$second
  fi
  if [[ $pending == batch_lock ]]; then
    mkdir "$BACKUP_DIR/.backup-batch.lock"
  else
    action=fail_second
    expect 1 sync_batch
    [[ -f $SERVER_ROOT/hook && $(< "$SERVER_ROOT/uploads.log") == "${first##*/}"$'\n'"${second##*/}" ]]
    [[ -f $second.inflight && ! -e $first.inflight && ! -e $BACKUP_DIR/.backup-batch.lock ]]
    : > "$SERVER_ROOT/uploads.log"
    if [[ $pending == isolated ]]; then mv -- "$second" "$second.verified" "$SERVER_ROOT/"; fi
  fi
  if [[ $pending != system ]]; then
    echo 'SELECT 3;' | gzip > "$system"
    receipt "$system"
    touch -t 200001010000 "$system"
  fi

  # 两个备份入口均可保存新成品，但不得淘汰任何已有原件、回执或未决记录。
  business=("$BACKUP_DIR"/fixture-*.sql.gz)
  existing=("$BACKUP_DIR"/*.sql.gz "$BACKUP_DIR"/*.verified)
  if [[ $pending != batch_lock ]]; then existing+=("$second.inflight"); fi
  sha256sum -- "${existing[@]}" > "$SERVER_ROOT/previous"
  BACKUP_KEEP=${#business[@]} expect 1 bash "$scripts/backup-mysql.sh" --print-path
  BACKUP_KEEP=1 expect 1 bash "$scripts/backup-system-mysql.sh"
  deny_sync
  sha256sum --check --status "$SERVER_ROOT/previous"
  current=("$BACKUP_DIR"/fixture-*.sql.gz)
  systems=("$BACKUP_DIR"/mysql-*.sql.gz)
  (( ${#current[@]} == ${#business[@]} + 1 && ${#systems[@]} == 2 ))
  for file in "${current[@]}" "${systems[@]}"; do
    digest=$(sha256sum < "$file")
    [[ $(< "$file.verified") == "${digest%% *}" ]]
  done

  # 模拟人工核清，确认暂停解除后只淘汰各自前缀最早的一份，余下全部可同步。
  scenario="核清后恢复 $pending"
  if [[ $pending == batch_lock ]]; then
    rmdir "$BACKUP_DIR/.backup-batch.lock"
  else
    rm -- "$second.inflight"
  fi
  expect 0 rotate "$DB_NAME" "${#business[@]}"
  expect 0 rotate mysql 1
  [[ ! -e $oldest && ! -e $oldest.verified && ! -e $system && ! -e $system.verified ]]
  remaining=("$BACKUP_DIR"/*.sql.gz)
  (( ${#remaining[@]} == ${#business[@]} + 1 ))
  action=retry
  expect 0 sync_batch
  printf '%s\n' "${remaining[@]##*/}" > "$SERVER_ROOT/expected"
  cmp "$SERVER_ROOT/expected" "$SERVER_ROOT/uploads.log"
done
echo '跨库暂停、较新和较旧的在途记录、原件隔离、批次互斥与核清后恢复通过'
