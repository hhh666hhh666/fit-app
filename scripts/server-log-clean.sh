#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
root=${SERVER_ROOT:-/srv/fit-app}
dir="$root/log-status"
task=file minute=0 limit=3295 script=server-log-clean.sh lock=/run/fit-app-log-clean.lock
if [[ ${1:-} == --database ]]; then
  shift
  task=db minute=5 limit=2995 script=server-log-db-clean.sh lock=/run/fit-app-log-db-clean.lock
fi
if [[ ${1:-} == --retry ]]; then
  while :; do
    start=$SECONDS
    if [[ $task == db ]]; then
      if [[ ! -e $dir/db-required ]]; then
        # 迁移前可未启用。已有成功记录时，标记缺失不能停掉清理。
        if [[ ! -f $dir/db ]] || grep -Eq '^db [0-9]+ [0-9]+ 0 DISABLED 0$' "$dir/db"; then
          echo disabled
          exit 0
        fi
      fi
      if count=$(timeout -k 5s 290s ./server-log-db-clean.sh --batch); then echo "$count"; exit 0; fi
    elif output=$(timeout -k 5s 290s ./server-logs.sh clean); then
      awk '/清理 [0-9]+ 份/ {n=$2} END {print n+0}' <<<"$output"
      exit 0
    fi
    echo "fit-app $task 清理失败" >&2
    [[ $2 == cron ]] || exit 1
    sleep "$((300 - SECONDS + start > 0 ? 300 - SECONDS + start : 1))"
  done
fi

mode=cron wait=0
if [[ ${1:-} == --check ]]; then
  mode=check wait=10 limit=55
  tasks=$(crontab -l)
  [[ $(grep -Fxc "$minute * * * * $PWD/$script" <<<"$tasks") == 1 ]]
  [[ $(grep -Fc "$script" <<<"$tasks") == 1 ]]
  systemctl is-active --quiet cron || systemctl is-active --quiet crond
fi
umask 077
now=$(date +%s)
scheduled=$((now - (now + 3600 - minute*60)%3600))
rc=0
exec 9>"$lock"
flock -w "$wait" -E 75 9 || { echo "清理锁仍被占用" >&2; exit 75; }
out=$(timeout -k 5s "$limit" "./$script" --retry "$mode") || rc=$?
code=OK
if (( rc != 0 )); then
  code=FAILED out=0
  if (( rc == 124 || rc == 137 )); then code=TIMEOUT; fi
  echo "$task 清理试跑失败，退出码 $rc" >&2
elif [[ $out == disabled ]]; then
  code=DISABLED out=0
elif [[ ! $out =~ ^[0-9]+$ ]]; then
  code=FAILED out=0 rc=1
fi
# 固定六列。发布故障单报，不能吞掉清理的退出码。
publish() (
  set -e
  [[ ! -L $dir ]]
  mkdir -p "$dir"
  last=0
  if [[ -f $dir/$task && ! -L $dir/$task ]]; then
    read -r _ _ _ previous _ _ < "$dir/$task" || previous=0
    if [[ $previous =~ ^[0-9]+$ ]]; then last=$previous; fi
  fi
  end=$(date +%s)
  if [[ $code == OK ]]; then last=$end; fi
  tmp=$(mktemp "$dir/.$task.XXXXXX")
  printf '%s %s %s %s %s %s\n' "$task" "$scheduled" "$end" "$last" "$code" "$out" > "$tmp"
  mv -T "$tmp" "$dir/$task"
)
set +e
publish
published=$?
if (( published )); then
  echo "$task 清理状态发布失败" >&2
  if [[ $mode == check && $rc == 0 ]]; then exit 2; fi
fi
exit "$rc"
