#!/usr/bin/env bash
# Linux 隔离回归。模拟 docker、systemctl、crontab，使用临时文件上的真实 flock。
set -euo pipefail
source_dir="$(cd "$(dirname "$0")" && pwd)"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
export SERVER_ROOT="$tmp/site" SCRIPTS_DIR="$tmp/scripts" ENV_FILE="$tmp/env" COMPOSE_FILE="$tmp/compose.yml"
export VERSION_FILE="$tmp/version" HISTORY_FILE="$tmp/history" MYSQL_CONTAINER=fixture-db
mkdir -p "$SCRIPTS_DIR" "$SERVER_ROOT" "$tmp/bin"
touch "$ENV_FILE" "$COMPOSE_FILE"
cp "$source_dir"/{server-deploy,server-rollback,server-log-clean}.sh "$SCRIPTS_DIR/"
cd "$SCRIPTS_DIR"
# 重定向锁位置，避免接触宿主 /run。实际清理另由 test-server-logs.py 在临时目录验证。
sed -i "s|/run/fit-app-log-clean.lock|$tmp/test.lock|g" server-log-clean.sh
printf '%s\n' '#!/usr/bin/env bash' 'exit "${CLEAN_EXIT:-0}"' > server-logs.py
printf '%s\n' '#!/usr/bin/env bash' 'echo "0 * * * * $SCRIPTS_DIR/server-log-clean.sh"' > "$tmp/bin/crontab"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$tmp/bin/systemctl"
cat > "$tmp/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
case "$1" in
  ps) echo fixture-db ;;
  compose)
    if [[ "$*" == *"config --format json"* ]]; then
      echo '{"services":{"fit-app-server":{"environment":{"FITAPP_DIAGNOSTICS_ENABLED":"false"}}}}'
    fi ;;
  inspect)
    case "$3" in
      *Config.Env*) echo "FITAPP_DIAGNOSTICS_PEER=${TEST_PEER:-}" ;;
      *NetworkSettings*) echo "172.19.0.3" ;;
      *State.Health*) echo healthy ;;
      *) exit 2 ;;
    esac ;;
  exec) exit 0 ;;
  *) exit 2 ;;
esac
MOCK
chmod +x "$tmp/bin/"* server-logs.py server-log-clean.sh
export PATH="$tmp/bin:$PATH"
for file in *.sh; do bash -n "$file"; done

# 发布与回退都会在容器重建后检查，失配时告警并保留原有严格校验。
for peer in '' 172.19.0.3 172.19.0.9; do
  TEST_PEER="$peer" bash ./server-rollback.sh 0.46.0 > "$tmp/log" 2>&1
  if [[ "$peer" == 172.19.0.9 ]]; then
    grep -q '诊断代理地址失配' "$tmp/log"
  elif grep -q '诊断代理地址失配' "$tmp/log"; then
    exit 1
  fi
  [[ $(cat "$VERSION_FILE") == 0.46.0 ]]
done

exec 9>"$tmp/test.lock"
flock -n 9
(sleep 1; flock -u 9) &
./server-log-clean.sh --check
wait
flock -n 9
rc=0
./server-log-clean.sh --check 2>"$tmp/log" || rc=$?
[[ "$rc" == 75 ]]
grep -q '清理锁仍被占用' "$tmp/log"
flock -u 9
rc=0
CLEAN_EXIT=1 ./server-log-clean.sh --check 2>"$tmp/log" || rc=$?
[[ "$rc" == 1 ]]
grep -q '清理试跑失败' "$tmp/log"
echo '通过：回退脚本、代理地址核对、锁等待和失败分类'
