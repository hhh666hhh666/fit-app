#!/usr/bin/env bash
# 沿用本地和 CI 的原入口。Node 只读核对工作区，包括未跟踪的待办。
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
exec node scripts/ai/check-todo-archive.mjs
