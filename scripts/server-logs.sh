#!/usr/bin/env bash
# 宿主查询、清理和安装检查共用的入口。项目运行时存在时不回落到系统解释器。
set -euo pipefail
cd "$(dirname "$0")"
runtime=/srv/fit-app/runtime
if [[ -e $runtime || -L $runtime ]]; then
  python="$runtime/python/bin/python3"
  [[ -x $python ]] || { echo "项目 Python 不可执行，停止日志操作" >&2; exit 1; }
else
  python=python3
fi
if [[ ${1:-} == --alerts ]]; then
  exec "$python" -IB ./server-alerts.py
fi
if [[ ${1:-} == --renew ]]; then
  shift
  exec "$python" -IB ./server-log-renew.py "$@"
fi
exec "$python" -IB ./server-logs.py "$@"
