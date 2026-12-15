#!/usr/bin/env bash
# 每日备份专用。部署前临时备份不得覆盖计划任务结果。
set -euo pipefail
cd "$(dirname "$0")"
umask 077
dir="${SERVER_ROOT:-/srv/fit-app}/log-status"
scheduled=$(date -d 'today 03:35' +%s)
rc=0
dump=$(timeout -k 5s 890s ./backup-mysql.sh --print-path) || rc=$?
if (( rc == 0 )); then
  [[ -f $dump && ! -L $dump && -s $dump ]] && gzip -t -- "$dump" || rc=1
fi
publish() (
  set -e
  [[ ! -L $dir ]]
  mkdir -p "$dir"
  last=0
  if [[ -f $dir/backup && ! -L $dir/backup ]]; then
    read -r _ _ _ last _ _ < "$dir/backup" || last=0
    [[ $last =~ ^[0-9]+$ ]] || last=0
  fi
  end=$(date +%s)
  code=FAILED
  if (( rc == 0 )); then code=OK last=$end; fi
  if (( rc == 124 || rc == 137 )); then code=TIMEOUT; fi
  tmp=$(mktemp "$dir/.backup.XXXXXX")
  printf 'backup %s %s %s %s 0\n' "$scheduled" "$end" "$last" "$code" > "$tmp"
  mv -T "$tmp" "$dir/backup"
)
set +e
publish
status=$?
if (( rc != 0 )); then exit "$rc"; fi
exit "$status"
