#!/usr/bin/env bash
# 只导出首个日志版本的兼容回退构建上下文。固定来源，不使用工作树中的配置或产物。
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
base=88e78ced90f78f211b584e86e4c3b2d70ffde28e
fix=58838b2e2d8b49e951b4b1b5b727663f62227e4e
out=${1:?请指定新的输出目录}
mkdir -- "$out"
out=$(cd "$out" && pwd)
cd "$repo"
app=backend/src/main/java/com/example/fitapp
git archive "$base" -- backend frontend admin CHANGELOG.md | tar -xf - -C "$out"
# 旧业务沿用受控日志入口和实现所需的类，不带 RequestTracking 过滤器和请求采集配置。
git archive "$fix" -- backend/Dockerfile "$app/FitAppApplication.java" \
  "$app/diagnostics/"{ClockGuard,DailyFiles,DiagnosticStore,SafeLog,Trace}.java \
  backend/src/main/resources/logback-safe.xml \
  backend/src/test/java/com/example/fitapp/diagnostics/StartupDiagnosticsTest.java \
  frontend/Dockerfile frontend/nginx.conf frontend/src/pages/account/index.vue \
  frontend/src/utils/diagnostics.ts | tar -xf - -C "$out"
cp "$out/CHANGELOG.md" "$out/frontend/CHANGELOG.md"
test ! -e "$out/$app/diagnostics/RequestTracking.java"
printf '已导出业务基线 %s 与日志兼容修复 %s\n' "$base" "$fix"
