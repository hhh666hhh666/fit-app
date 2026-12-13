#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if [[ ${1:-} == --check ]]; then
  tasks=$(crontab -l)
  [[ $(grep -Fxc "0 * * * * $PWD/server-log-clean.sh" <<<"$tasks") == 1 ]]
  [[ $(grep -Fc 'server-log-clean.sh' <<<"$tasks") == 1 ]]
  systemctl is-active --quiet cron || systemctl is-active --quiet crond
  # 75 单独表示锁等待超时，清理工具自身的错误码保留给调用方。
  timeout -k 5s 1m flock -w 10 -E 75 /run/fit-app-log-clean.lock ./server-logs.py clean || {
    rc=$?
    if (( rc == 75 )); then
      echo "日志清理锁仍被占用，已等待 10 秒，请稍后重试" >&2
    else
      echo "日志清理试跑失败，退出码 $rc" >&2
    fi
    exit "$rc"
  }
  exit 0
fi
if [[ ${1:-} != --retry ]]; then
  exec timeout -k 5s 3295s flock -n /run/fit-app-log-clean.lock "$PWD/server-log-clean.sh" --retry
fi
for attempt in {1..11}; do
  if timeout -k 5s 290s ./server-logs.py clean; then exit 0; fi
  echo "fit-app 日志清理失败，第 $attempt 次" >&2
  if (( attempt < 11 )); then sleep 300; fi
done
exit 1
