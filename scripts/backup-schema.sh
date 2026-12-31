#!/usr/bin/env bash
# 调用者提供 MY（本机 mysql 客户端封装）并启用 pipefail。摘要包括表名、列、索引及约束。
schema_manifest() {
  local database=$1 tables=$2 table statements='' count=0 digest
  while IFS= read -r table; do
    [[ $table =~ ^[a-zA-Z0-9_]+$ ]] || return 1
    statements+="SHOW CREATE TABLE \`$table\`;"
    (( ++count ))
  done <<< "$tables"
  # SHOW CREATE 的自增游标会随写入变化，同字符集的显式声明也可能在重建后省略。
  digest=$(MY -BN "$database" -e "$statements" |
    sed -E 's/ AUTO_INCREMENT=[0-9]+//g; s/ CHARACTER SET ([a-z0-9]+) COLLATE \1_/ COLLATE \1_/g' |
    awk -v expected="$count" 'NF {print; n++} END {if (n != expected) exit 1}' |
    LC_ALL=C sort | sha256sum) || return 1
  printf '%s %s\n' "$count" "${digest%% *}"
}

# 需要多把锁时按批次 → 目录短锁 → 单份成品取锁，逆序释放。
# mkdir 在宿主、MySQL 容器和 Git Bash 均可用。残留须人工核对，不按锁龄抢占。
wait_for_lock() {
  local path=$1 retry
  for ((retry=0; retry<50; retry++)); do
    if (umask 077; mkdir -- "$path" 2>/dev/null); then return 0; fi
    sleep 0.1 || return 1
  done
  echo "无法锁定备份，请核查复验和在途状态：${path##*/}" >&2
  return 1
}

transition_lock=
lock_transition() {
  [[ -z $transition_lock && -z $dump_lock ]] || return 1
  wait_for_lock "$1/.backup-transition.lock" || return 1
  transition_lock=$1/.backup-transition.lock
}

unlock_transition() {
  [[ -n $transition_lock ]] || return 0
  # 先放弃本进程的所有权，避免 rmdir 后收到信号时 EXIT 再次删除下一任的锁。
  local path=$transition_lock
  transition_lock=
  rmdir -- "$path"
}

dump_lock=
lock_dump() {
  [[ -z $dump_lock ]] || return 1
  wait_for_lock "$1.lock" || return 1
  dump_lock=$1.lock
}

unlock_dump() {
  [[ -n $dump_lock ]] || return 0
  local path=$dump_lock
  dump_lock=
  rmdir -- "$path"
}

check_receipt() {
  local receipt=$1 digest=$2 value
  [[ -f $receipt && ! -L $receipt && $digest =~ ^[a-f0-9]{64}$ ]] || return 1
  value=$(< "$receipt") || return 1
  [[ $value == "$digest" ]]
}

# 业务库与系统库共用目录。轮换与数据库同步整批互斥，争用时立即返回。
# 不占用逐份锁等待网络，仍可发布新成品、复验和撤销资格。
batch_lock=
lock_batch() {
  local dir=$1
  [[ -z $batch_lock && -d $dir && -r $dir && -x $dir && ! -L $dir ]] || return 1
  if ! (umask 077; mkdir -- "$dir/.backup-batch.lock" 2>/dev/null); then
    echo '备份目录正忙或有遗留批次锁，本次不轮换或启动新批次，请核查运行状态' >&2
    return 1
  fi
  batch_lock=$dir/.backup-batch.lock
}

unlock_batch() {
  [[ -n $batch_lock ]] || return 0
  local path=$batch_lock
  batch_lock=
  rmdir -- "$path"
}

# 持有批次锁时进入单步操作。调用者须在 EXIT 时也释放短锁。
# 复验登记与最后一次目录检查互斥，直到删除一份旧件或启动一份上传。
begin_batch_step() {
  local dir=$1 mark
  [[ $batch_lock == "$dir/.backup-batch.lock" && -d $batch_lock && ! -L $batch_lock &&
     -r $dir && -x $dir ]] || return 1
  lock_transition "$dir" || return 1
  for mark in "$dir"/*.inflight "$dir"/*.sql.gz.lock; do
    [[ -e $mark || -L $mark ]] || continue
    echo "存在未核清的上传或成品锁，暂停同步与轮换，请核查：${mark##*/}" >&2
    return 1
  done
}

# 在同一把成品锁内先签出回执，最后才把 .part 链接为正式成品。
# 回执失败时不会留下挤占轮换名额的转储，链接失败只清理本次签出的回执。
publish_once() (
  local tmp=$1 out=$2 digest=$3
  lock_transition "${out%/*}" || exit 1
  trap 'unlock_transition || exit 1' EXIT
  lock_dump "$out" || exit 1
  trap 'rm -f -- "$dump_lock/receipt" && unlock_dump && unlock_transition || exit 1' EXIT
  [[ ! -e $out && ! -L $out && ! -e $out.verified && ! -L $out.verified &&
     ! -e $out.inflight && ! -L $out.inflight ]] || exit 2
  printf '%s\n' "$digest" > "$dump_lock/receipt" || exit 1
  mv -T -- "$dump_lock/receipt" "$out.verified" || exit 1
  if ! ln -T -- "$tmp" "$out"; then
    if [[ ! -e $out && ! -L $out ]]; then rm -f -- "$out.verified"; fi
    exit 1
  fi
)

# 在受控备份目录内将校验结果绑定到完整压缩包。旧文件、.part 和隔离区不补发凭据。
publish_dump() {
  local tmp=$1 prefix=$2 checksum attempt
  checksum=$(sha256sum < "$tmp") || return 1
  # 硬链接确保并发时绝不覆盖另一次备份。回执缺失或不匹配时同步脚本拒绝该文件。
  for attempt in 1 2 3; do
    if publish_once "$tmp" "$OUT" "${checksum%% *}"; then
      return 0
    else
      [[ $? == 2 && $attempt -lt 3 ]] || return 1
    fi
    sleep 1
    OUT="$prefix-$(date +%Y%m%d-%H%M%S).sql.gz"
  done
}

rotate_one() (
  local dir=$1 old=$2
  trap 'unlock_dump && unlock_transition || exit 1' EXIT
  begin_batch_step "$dir" || exit 1
  lock_dump "$old" || exit 1
  [[ ! -e $old.inflight && ! -L $old.inflight ]] || exit 1
  rm -f -- "$old.verified" || exit 1
  rm -f -- "$old"
)

rotate_dumps() (
  local prefix=$1 keep=$2 old dir
  [[ $keep =~ ^[1-9][0-9]*$ ]] || exit 1
  dir=$(dirname -- "$prefix") || exit 1
  lock_batch "$dir" || exit 1
  trap 'unlock_transition && unlock_batch || exit 1' EXIT
  begin_batch_step "$dir" || exit 1
  unlock_transition || exit 1
  ls -1t -- "$prefix"-????????-??????.sql.gz | tail -n +"$((keep + 1))" |
    while IFS= read -r old; do
      [[ $old == "$prefix"-* && ${old#"$prefix"-} =~ ^[0-9]{8}-[0-9]{6}\.sql\.gz$ ]] || exit 1
      rotate_one "$dir" "$old" || exit 1
    done
)

# 业务和系统备份仅接受受控 mysqldump 输出。额外拒绝常见的 INSERT / REPLACE 等行数据；
# 对含邀请表的转储还必须实际恢复、比对结构并检查零行。
check_dump_rows() {
  gzip -dc -- "$1" | LC_ALL=C awk '
    /^[[:space:]]*[a-zA-Z]/ {
      line=tolower($0)
      if (line ~ /^[[:space:]]*(insert|replace|update|load[[:space:]]+data)[[:space:]]/ &&
          line ~ /^[^(]*[[:space:].`]native_update_grant[`[:space:](]/) bad=1
    }
    END {if (!NR || bad) exit 1}
  ' || { echo '转储为空、损坏或含邀请写入，禁止复制' >&2; return 1; }
}
