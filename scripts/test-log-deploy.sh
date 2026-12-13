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
# 测试入口使用隔离的项目目录。--help 只加载模块和校验版本，不读写日志。
cp "$source_dir"/{server-logs.sh,server-logs.py,server-install-cron.sh} .
sed -i "s|^runtime=.*|runtime=$tmp/runtime|" server-logs.sh
chmod +x server-logs.sh server-logs.py server-log-clean.sh
./server-logs.sh --help >/dev/null
mkdir -p "$tmp/runtime/python/bin"
if ./server-logs.sh --help >"$tmp/check" 2>&1; then exit 1; fi
for name in backup-mysql backup-system-mysql backup-uploads backup-to-oss; do
  touch "$name.sh"
  chmod +x "$name.sh"
done
printf '%s\n' '#!/usr/bin/env bash' 'touch "$SCRIPTS_DIR/crontab-called"' > "$tmp/bin/crontab"
chmod +x "$tmp/bin/crontab"
if PATH="$tmp/bin:$PATH" bash ./server-install-cron.sh >"$tmp/log" 2>&1; then exit 1; fi
grep -q '日志运行时不可用' "$tmp/log"
[[ ! -e crontab-called ]]
ln -s "$(command -v python3)" "$tmp/runtime/python/bin/python3"
# 模拟 cron 找不到合格的系统 Python，项目副本仍须能启动。
printf '%s\n' '#!/usr/bin/env bash' 'exit 42' > "$tmp/bin/python3"
chmod +x "$tmp/bin/python3"
PATH="$tmp/bin:$PATH" ./server-logs.sh --help >/dev/null
# 正常安装和重复安装均写入临时文件，保留其他计划和五条备份。
cat > "$tmp/bin/crontab" <<'CRON'
#!/usr/bin/env bash
set -eu
case "$1" in
  -l) cat "$SCRIPTS_DIR/tasks" ;;
  -) cat > "$SCRIPTS_DIR/tasks" ;;
  *) exit 1 ;;
esac
CRON
echo '15 2 * * * /opt/other' > tasks
PATH="$tmp/bin:$PATH" bash ./server-install-cron.sh >/dev/null
grep -Fxq '15 2 * * * /opt/other' tasks
[[ $(grep -c 'backup-.*\.sh' tasks) == 5 ]]
[[ $(grep -Fxc "0 * * * * $SCRIPTS_DIR/server-log-clean.sh" tasks) == 1 ]]
cp tasks first-install
PATH="$tmp/bin:$PATH" bash ./server-install-cron.sh >/dev/null
cmp first-install tasks
rm "$tmp/bin/python3" backup-{mysql,system-mysql,uploads,to-oss}.sh
printf '%s\n' 'import os,sys' 'assert sys.flags.isolated and sys.dont_write_bytecode' 'sys.exit(int(os.getenv("CLEAN_EXIT","0")))' > server-logs.py
printf '%s\n' '#!/usr/bin/env bash' 'echo "0 * * * * $SCRIPTS_DIR/server-log-clean.sh"' > "$tmp/bin/crontab"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$tmp/bin/systemctl"
cat > "$tmp/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
case "$1" in
  ps) echo fixture-db ;;
  compose)
    if [[ "$*" == *"config --format json"* ]]; then
      printf '{"services":{"fit-app-server":{"image":"server:%s","environment":{"FITAPP_DIAGNOSTICS_ENABLED":"false","FITAPP_SAFE_LOG":"true"}},"web":{"image":"web:%s"}}}\n' "$APP_VERSION" "$APP_VERSION"
    elif [[ "$*" == *" up "* ]]; then
      echo "$APP_VERSION ${FITAPP_DIAGNOSTICS_ENABLED:-} ${FITAPP_DIAGNOSTICS_IDENTITY:-} ${*: -2}" >> "$ACTIONS"
    fi ;;
  container)
    case "${!#}" in fit-app-web) echo web:retained ;; fit-app-server) echo server:retained ;; *) exit 2 ;; esac ;;
  image)
    [[ "$*" == *'io.fit-app.logging'* && ${BAD_IMAGE:-} != inspect ]] || exit 2
    ref=${!#}
    if [[ "$ref" != *:0.46.0 && "${ref%:*}" != "${BAD_IMAGE:-}" ]]; then echo "${ref%:*}-v1"; fi ;;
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

# 不兼容镜像、检查异常和留用的旧容器均须在 up 之前阻止，保留版本记录。
export ACTIONS="$tmp/actions"
expect_block() {
  : > "$ACTIONS"
  cp "$VERSION_FILE" "$tmp/current-before"
  cp "$HISTORY_FILE" "$tmp/history-before"
  if "$@" > "$tmp/blocked" 2>&1; then echo "应被阻止的操作成功了" >&2; exit 1; fi
  [[ ! -s $ACTIONS ]]
  cmp "$VERSION_FILE" "$tmp/current-before"
  cmp "$HISTORY_FILE" "$tmp/history-before"
}
echo 1.0.0 > "$VERSION_FILE"
echo 1.0.0 > "$HISTORY_FILE"
expect_block bash ./server-rollback.sh
printf '0.46.0\n1.0.0\n1.0.0\n' > "$HISTORY_FILE"
expect_block bash ./server-rollback.sh
expect_block bash ./server-rollback.sh v0.46.0
expect_block bash ./server-deploy.sh 0.46.0
expect_block env BAD_IMAGE=web bash ./server-rollback.sh 1.1.0
expect_block env BAD_IMAGE=server bash ./server-rollback.sh 1.1.0
expect_block env BAD_IMAGE=inspect bash ./server-rollback.sh 1.1.0
expect_block env BAD_IMAGE=web bash ./server-deploy.sh 1.1.0 fit-app-server
expect_block env BAD_IMAGE=server bash ./server-deploy.sh 1.1.0 web
printf '1.0.0\n1.1.0\n1.1.0\n' > "$HISTORY_FILE"
echo 1.1.0 > "$VERSION_FILE"
FITAPP_DIAGNOSTICS_ENABLED=true FITAPP_DIAGNOSTICS_IDENTITY=true bash ./server-rollback.sh > "$tmp/log"
grep -Fxq '1.0.0 false false fit-app-server web' "$ACTIONS"
[[ $(tail -1 "$HISTORY_FILE") == 1.0.0 ]]
bash ./server-deploy.sh 1.2.0 fit-app-server > "$tmp/log"
[[ ! -s $VERSION_FILE && $(tail -1 "$HISTORY_FILE") == 1.0.0 ]]
expect_block bash ./server-rollback.sh

# 发布与回退都会在容器重建后检查，失配时告警并保留原有严格校验。
for peer in '' 172.19.0.3 172.19.0.9; do
  TEST_PEER="$peer" bash ./server-rollback.sh 1.0.0 > "$tmp/log" 2>&1
  if [[ "$peer" == 172.19.0.9 ]]; then
    grep -q '诊断代理地址失配' "$tmp/log"
  elif grep -q '诊断代理地址失配' "$tmp/log"; then
    exit 1
  fi
  [[ $(cat "$VERSION_FILE") == 1.0.0 ]]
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
echo '通过：独立运行时、安装前检查、回退脚本、代理地址核对、锁等待和失败分类'
