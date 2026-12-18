#!/usr/bin/env bash
# 仅在发布 runner 上执行。部署已完成，保留演练的退出码供流水线单独判断。
set -euo pipefail
rc=0
dump=$(sed -nE 's|^部署前备份完成：(/srv/fit-app/backups/db/fit_app-[0-9]{8}-[0-9]{6}\.sql\.gz)$|\1|p' "$2")
if [[ -z $dump || $dump == *$'\n'* ]]; then
  echo '本次部署前备份路径缺失或不唯一' >&2
  rc=1
else
  ssh "$1" "REQUIRE_MANIFEST=1 bash /srv/fit-app/compose/scripts/restore-verify.sh '$dump'" || rc=$?
fi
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
