#!/usr/bin/env bash
# 仅在发布 runner 上执行。部署已完成，保留演练的退出码供流水线单独判断。
set -euo pipefail
rc=0
ssh "$1" 'bash /srv/fit-app/compose/scripts/restore-verify.sh' || rc=$?
case "$rc" in
  0) result="恢复演练通过" ;;
  3) result="备份超过体积上限，已跳过恢复演练，请另行验证" ;;
  *) result="恢复演练未通过（退出码 $rc），请检查连接和备份" ;;
esac
printf '### 部署后备份核验\n\n%s\n' "$result" >> "$GITHUB_STEP_SUMMARY"
if (( rc != 0 )); then
  echo "::warning::$result"
fi
exit "$rc"
