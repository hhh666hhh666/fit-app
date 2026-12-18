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
