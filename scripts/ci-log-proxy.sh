#!/usr/bin/env bash
set -euo pipefail

# PR 比较目标提交与检出的合并结果，主干推送比较整次推送。无法确定范围时照常跑。
base=${1:-}
if [[ "$base" =~ ^[0-9a-f]{40}$ && "$base" != 0000000000000000000000000000000000000000 ]] &&
  git diff --quiet --no-renames "$base" HEAD -- \
    deploy/nginx/site.conf.example frontend/nginx.conf scripts/test-log-proxy.py \
    scripts/ci-log-proxy.sh .github/workflows/ci.yml
then
  echo '双层代理配置、探针与 CI 入口均未变化，跳过容器演练'
  exit 0
fi

docker pull python:3.12-slim
docker pull nginx:1.30-alpine
python3 -B scripts/test-log-proxy.py
