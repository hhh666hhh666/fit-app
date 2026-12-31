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

# 一个成品一把锁。只允许持有一把，不等待网络传输。中断残留须核对后手工处理，
# 不以时间或 PID 推断锁已失效。mkdir 在宿主、MySQL 容器和 Git Bash 均可用。
dump_lock=
lock_dump() {
  local path=$1.lock retry
  [[ -z $dump_lock ]] || return 1
  for ((retry=0; retry<50; retry++)); do
    if (umask 077; mkdir -- "$path" 2>/dev/null); then
      dump_lock=$path
      return 0
    fi
    sleep 0.1 || return 1
  done
  echo "无法锁定备份，请核查复验和在途状态：${1##*/}" >&2
  return 1
}

unlock_dump() {
  [[ -n $dump_lock ]] || return 0
  rmdir -- "$dump_lock" || return 1
  dump_lock=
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
  rmdir -- "$batch_lock" || return 1
  batch_lock=
}

# 只在持有批次锁且本批没有在途文件时检查。原件移走也不能隐藏未决记录。
batch_ready() {
  local dir=$1 mark
  [[ $batch_lock == "$dir/.backup-batch.lock" && -d $batch_lock && ! -L $batch_lock &&
     -r $dir && -x $dir ]] || return 1
  for mark in "$dir"/*.inflight "$dir"/*.sql.gz.lock; do
    [[ -e $mark || -L $mark ]] || continue
    echo "存在未核清的上传或成品锁，暂停同步与轮换，请核查：${mark##*/}" >&2
    return 1
  done
}

# 发布先占用本次文件名再签出回执。已有文件、孤立回执或尚待核对的上传均不得覆盖。
publish_once() (
  local tmp=$1 out=$2 digest=$3
  lock_dump "$out" || exit 1
  trap 'rm -f -- "$dump_lock/receipt"; unlock_dump' EXIT
  [[ ! -e $out && ! -L $out && ! -e $out.verified && ! -L $out.verified &&
     ! -e $out.inflight && ! -L $out.inflight ]] || exit 2
  printf '%s\n' "$digest" > "$dump_lock/receipt" || exit 1
  ln -T -- "$tmp" "$out" || exit 1
  mv -T -- "$dump_lock/receipt" "$out.verified" || exit 1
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
  local old=$1
  lock_dump "$old" || exit 1
  trap unlock_dump EXIT
  [[ ! -e $old.inflight && ! -L $old.inflight ]] || exit 1
  rm -f -- "$old.verified" || exit 1
  rm -f -- "$old"
)

rotate_dumps() (
  local prefix=$1 keep=$2 old dir
  [[ $keep =~ ^[1-9][0-9]*$ ]] || exit 1
  dir=$(dirname -- "$prefix") || exit 1
  lock_batch "$dir" || exit 1
  trap 'unlock_batch || exit 1' EXIT
  batch_ready "$dir" || exit 1
  ls -1t -- "$prefix"-????????-??????.sql.gz | tail -n +"$((keep + 1))" |
    while IFS= read -r old; do
      [[ $old == "$prefix"-* && ${old#"$prefix"-} =~ ^[0-9]{8}-[0-9]{6}\.sql\.gz$ ]] || exit 1
      rotate_one "$old" || exit 1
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
