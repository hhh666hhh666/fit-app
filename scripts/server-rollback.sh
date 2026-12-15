#!/usr/bin/env bash
# 回滚到**上一个已上线版本**（镜像仍在仓库里，不需要重新构建）。
#
#   bash server-rollback.sh            # 回到 .current-version 之前记录的那个版本
#   bash server-rollback.sh 1.0.3      # 显式指定已核验的兼容版本
#
# ⚠️ 它**不回滚数据库**：迁移是不可逆的，回滚只换代码。要回滚数据只能靠备份，
#    这就是为什么部署前必须先备份。
# ⚠️ 本文件必须是 LF 换行（见 .gitattributes）。
set -euo pipefail

cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
VERSION_FILE="${VERSION_FILE:-$SERVER_ROOT/compose/.current-version}"
HISTORY_FILE="${HISTORY_FILE:-$(dirname "$VERSION_FILE")/.version-history}"

TARGET="${1:-}"
if [[ -z $TARGET ]]; then
  [[ -s $HISTORY_FILE && -s $VERSION_FILE ]] || { echo "缺少完整版本记录，请显式指定兼容版本" >&2; exit 1; }
  # 忽略重复部署，记录与历史不一致时不猜测。
  TARGET=$(awk -v current="$(cat "$VERSION_FILE")" '
    NF && $0 != last { previous = last; last = $0 }
    END { if (last != current || !previous) exit 1; print previous }
  ' "$HISTORY_FILE") || { echo "无法确定上一个不同的完整版本，请显式指定兼容版本" >&2; exit 1; }
fi

# 本次重建强制关闭采集。宿主 .env 仍需由运维同步，清理任务继续运行。
export FITAPP_LOGS_QUERY=false FITAPP_LOGS_MIGRATE=false FITAPP_LOGS_INDEX=false FITAPP_LOGS_CHANGE=false
export FITAPP_LOGS_EXTRA_MIGRATE=false FITAPP_LOGS_AUDIT=false FITAPP_LOGS_RECEIVE=false FITAPP_LOGS_PROBE=false
export FITAPP_DIAGNOSTICS_ENABLED=false FITAPP_DIAGNOSTICS_IDENTITY=false
echo "==> 回滚到 $TARGET（追踪和身份采集关闭）"
bash ./server-deploy.sh "$TARGET" all
