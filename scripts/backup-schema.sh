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

# 在受控备份目录内将校验结果绑定到完整压缩包。旧文件、.part 和隔离区不补发凭据。
publish_dump() {
  local tmp=$1 prefix=$2 checksum attempt
  checksum=$(sha256sum < "$tmp") || return 1
  # 硬链接确保并发时绝不覆盖另一次备份。回执缺失或不匹配时同步脚本拒绝该文件。
  for attempt in 1 2 3; do
    if ln -T -- "$tmp" "$OUT" 2>/dev/null; then break; fi
    [[ -e $OUT && $attempt -lt 3 ]] || return 1
    sleep 1
    OUT="$prefix-$(date +%Y%m%d-%H%M%S).sql.gz"
  done
  (set -C; printf '%s\n' "${checksum%% *}" > "$OUT.verified") || return 1
}

rotate_dumps() {
  local prefix=$1 keep=$2 old
  [[ $keep =~ ^[1-9][0-9]*$ ]] || return 1
  ls -1t -- "$prefix"-????????-??????.sql.gz | tail -n +"$((keep + 1))" |
    while IFS= read -r old; do rm -f -- "$old.verified" "$old"; done
}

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
