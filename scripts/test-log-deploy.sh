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
cp "$source_dir"/{server-deploy,server-rollback,server-app-db,server-log-clean,server-log-db-clean}.sh "$SCRIPTS_DIR/"
cd "$SCRIPTS_DIR"
# 重定向锁位置，避免接触宿主 /run。实际清理另由 test-server-logs.py 在临时目录验证。
sed -i "s|/run/fit-app-log-clean.lock|$tmp/test.lock|g; s|/run/fit-app-log-db-clean.lock|$tmp/db-test.lock|g" server-log-clean.sh
# 测试入口使用隔离的项目目录。--help 只加载模块和校验版本，不读写日志。
cp "$source_dir"/{backup-schema.sh,server-logs.sh,server-logs.py,server-alerts.py,backup-monitored.sh,server-install-cron.sh} .
sed -i "s|^runtime=.*|runtime=$tmp/runtime|" server-logs.sh
chmod +x backup-monitored.sh server-log-db-clean.sh server-logs.sh server-logs.py server-log-clean.sh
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
sed -i '/^# <<< fit-app log cleanup/i 17 * * * * /legacy/server-logs.sh --renew --cron' tasks
PATH="$tmp/bin:$PATH" bash ./server-install-cron.sh >/dev/null
! grep -q -- '--renew' tasks || exit 1
grep -Fxq '15 2 * * * /opt/other' tasks
[[ $(grep -Fxc "5 * * * * $SCRIPTS_DIR/server-log-db-clean.sh" tasks) == 1 ]]
[[ $(grep -c 'backup-.*\.sh' tasks) == 5 ]]
[[ $(grep -Fxc "0 * * * * $SCRIPTS_DIR/server-log-clean.sh" tasks) == 1 ]]
[[ $(grep -Fc 'server-logs.sh --alerts' tasks) == 1 ]]
[[ $(grep -Fc './backup-monitored.sh' tasks) == 1 ]]
# 包装任务保留真实退出码，损坏的产物不能发布成功。
cat > backup-mysql.sh <<'BACKUP'
#!/usr/bin/env bash
if [[ ${FAIL:-} ]]; then exit 23; fi
if [[ ${BROKEN:-} ]]; then echo bad > fixture.gz; else echo sql | gzip > fixture.gz; fi
echo "$PWD/fixture.gz"
BACKUP
./backup-monitored.sh
grep -q ' OK ' "$SERVER_ROOT/log-status/backup"
if BROKEN=1 ./backup-monitored.sh 2>/dev/null; then exit 1; fi
grep -q ' FAILED ' "$SERVER_ROOT/log-status/backup"
FAIL=1 ./backup-monitored.sh && exit 1 || [[ $? == 23 ]]
cp tasks first-install
PATH="$tmp/bin:$PATH" bash ./server-install-cron.sh >/dev/null
cmp first-install tasks
if grep -qF -- "--renew" tasks; then exit 1; fi
rm "$tmp/bin/python3" backup-{mysql,system-mysql,uploads,to-oss}.sh
printf '%s\n' 'import os,sys' 'assert sys.flags.isolated and sys.dont_write_bytecode' 'sys.exit(int(os.getenv("CLEAN_EXIT","0")))' > server-logs.py
printf '%s\n' '#!/usr/bin/env bash' 'cat "$SCRIPTS_DIR/tasks"' > "$tmp/bin/crontab"
printf '%s\n' '#!/usr/bin/env bash' 'exit 0' > "$tmp/bin/systemctl"
cat > "$tmp/bin/docker" <<'MOCK'
#!/usr/bin/env bash
set -eu
case "$1" in
  ps) echo fixture-db ;;
  compose)
    if [[ "$*" == *"config --format json"* ]]; then
      printf '{"services":{"fit-app-server":{"image":"server:%s","environment":{"SPRING_DATASOURCE_USERNAME":"%s","SPRING_DATASOURCE_PASSWORD":"%s","FITAPP_DIAGNOSTICS_ENABLED":"false","FITAPP_SAFE_LOG":"true","FITAPP_LOGS_MIGRATE":"%s","FITAPP_LOGS_INDEX":"%s"}},"web":{"image":"web:%s"}}}\n' "$APP_VERSION" "${DB_USER:-fit_service}" "${DB_PASSWORD:-$TEST_APP_PASSWORD}" "${FITAPP_LOGS_MIGRATE:-false}" "${FITAPP_LOGS_INDEX:-false}" "$APP_VERSION"
    elif [[ "$*" == *" pull "* ]]; then
      echo pull >> "$EVENTS"
    elif [[ "$*" == *" up "* ]]; then
      echo up >> "$EVENTS"
      echo "$APP_VERSION ${FITAPP_DIAGNOSTICS_ENABLED:-} ${FITAPP_DIAGNOSTICS_IDENTITY:-} ${FITAPP_LOGS_EXTRA_MIGRATE:-} ${FITAPP_LOGS_AUDIT:-} ${FITAPP_LOGS_RECEIVE:-} ${FITAPP_LOGS_PROBE:-} ${*: -2}" >> "$ACTIONS"
    fi ;;
  container)
    case "${!#}" in fit-app-web) echo web:retained ;; fit-app-server) echo server:retained ;; *) exit 2 ;; esac ;;
  image)
    if [[ "$*" == *'io.fit-app.audit'* ]]; then echo legacy; exit 0; fi
    [[ "$*" == *'io.fit-app.logging'* && ${BAD_IMAGE:-} != inspect ]] || exit 2
    ref=${!#}
    if [[ "$ref" != *:0.46.0 && "${ref%:*}" != "${BAD_IMAGE:-}" ]]; then echo "${ref%:*}-v1"; fi ;;
  inspect)
    case "$3" in
      *State.Running*) echo true ;;
      *'.Id'*) echo fixture-db ;;
      *'json .Config.Env'*) printf '["SPRING_DATASOURCE_USERNAME=%s"]\n' "${RUNNING_DB_USER:-fit_service}" ;;
      *Config.Env*) echo "FITAPP_DIAGNOSTICS_PEER=${TEST_PEER:-}" ;;
      *NetworkSettings*) echo "172.19.0.3" ;;
      *State.Health*) echo healthy ;;
      *) exit 2 ;;
    esac ;;
  exec)
    if [[ "$*" == *'mysql --no-defaults'* ]]; then
      [[ $* != *"$TEST_APP_PASSWORD"* && $* != *root-secret* ]]
      if [[ "$*" == *-uroot* ]]; then
        [[ $MYSQL_PWD == root-secret ]]
        printf '1\t1\n1\n'
      else
        [[ $MYSQL_PWD == "$TEST_APP_PASSWORD" && ${DB_DOWN:-0} == 0 ]]
        cat <<'SQL'
fit_service@%
GRANT USAGE ON *.* TO `fit_service`@`%`
GRANT SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES ON `fit\_app`.* TO `fit_service`@`%`
SQL
      fi
      exit 0
    fi
    if [[ "$*" == *"SHOW TABLES"* ]]; then echo food; fi
    if [[ "$*" == *"SHOW CREATE TABLE"* ]]; then echo "food CREATE TABLE food (id int)"; fi
    if [[ "$*" == *" mysqldump "* ]]; then
      if [[ ${CHECK_PRIVATE:-} == yes ]]; then
        [[ $(stat -c %a "$BACKUP_DIR"/fit_app-*.part) == 600 ]] || exit 1
      fi
      echo dump >> "$EVENTS"
      case "${DUMP_RESULT:-ok}" in
        failed) echo 'partial'; exit 7 ;;
        empty) exit 0 ;;
        schema) echo 'CREATE TABLE `log_error_event` (' ;;
        audit) printf 'CREATE TABLE `log_error_event` (\nCREATE TABLE `log_error_group` (\nCREATE TABLE `log_audit` (\n' ;;
        ok) echo 'SELECT 1;' ;;
      esac
    fi ;;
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
# 在发布 runner 上区分通过、超限跳过、恢复失败和连接失败，保留退出码。
printf '%s\n' '#!/usr/bin/env bash' '[[ $2 == *"REQUIRE_MANIFEST=1"* && $2 == *"/srv/fit-app/backups/db/fit_app-20261218-010101.sql.gz"* ]] || exit 90' 'exit "$SSH_RC"' > "$tmp/bin/ssh"
chmod +x "$tmp/bin/ssh"
echo '部署前备份完成：/srv/fit-app/backups/db/fit_app-20261218-010101.sql.gz' > "$tmp/deploy.log"
for code in 0 3 1 255; do
  : > "$tmp/summary"
  rc=0
  GITHUB_STEP_SUMMARY="$tmp/summary" SSH_RC="$code" \
    bash "$source_dir/ci-verify-restore.sh" fixture "$tmp/deploy.log" > "$tmp/report" || rc=$?
  [[ $rc == "$code" ]]
  case "$code" in
    0) grep -q '恢复演练通过' "$tmp/summary"; [[ ! -s $tmp/report ]] ;;
    3) grep -q '已跳过恢复演练' "$tmp/summary" ;;
    *) grep -q "恢复演练未通过（退出码 $code）" "$tmp/summary" ;;
  esac
  if (( code != 0 )); then grep -q '^::warning::' "$tmp/report"; fi
done

cat "$tmp/deploy.log" "$tmp/deploy.log" > "$tmp/multiple.log"
for report in /dev/null "$tmp/multiple.log"; do
  if GITHUB_STEP_SUMMARY="$tmp/summary" SSH_RC=0 bash "$source_dir/ci-verify-restore.sh" fixture "$report"; then exit 1; fi
done

# 临时备份目录中使用真实备份脚本和 gzip，模拟 Docker 的导出结果。
export BACKUP_DIR="$tmp/db" DB_NAME=fit_app BACKUP_KEEP=30 EVENTS="$tmp/events"
export TEST_APP_PASSWORD
TEST_APP_PASSWORD=$(printf 'a%.0s' {1..64})
printf 'MYSQL_ROOT_PASSWORD=root-secret\nFITAPP_DB_PASSWORD=%s\n' "$TEST_APP_PASSWORD" > "$ENV_FILE"
chmod 600 "$ENV_FILE"
expect_backup_block() {
  : > "$EVENTS"
  expect_block "$@"
  grep -Eq '部署前备份(脚本|失败|未返回)' "$tmp/blocked"
  if grep -q '^pull$' "$EVENTS"; then echo '备份失败后仍拉取了镜像' >&2; exit 1; fi
}
expect_backup_block bash ./server-deploy.sh 1.1.0
mkdir backup-mysql.sh
expect_backup_block bash ./server-deploy.sh 1.1.0
rmdir backup-mysql.sh
touch backup-mysql.sh
chmod +x backup-mysql.sh
expect_backup_block bash ./server-deploy.sh 1.1.0
printf 'exit 0\n' > backup-mysql.sh
expect_backup_block bash ./server-deploy.sh 1.1.0
printf '%s\n' 'echo "$BACKUP_DIR/missing.sql.gz"' > backup-mysql.sh
expect_backup_block bash ./server-deploy.sh 1.1.0
mkdir -p "$BACKUP_DIR"
touch "$BACKUP_DIR/missing.sql.gz"
expect_backup_block bash ./server-deploy.sh 1.1.0
rm "$BACKUP_DIR/missing.sql.gz"
cp "$source_dir/backup-mysql.sh" .
chmod -x backup-mysql.sh
expect_backup_block bash ./server-deploy.sh 1.1.0 web
chmod +x backup-mysql.sh
for result in failed empty; do
  expect_backup_block env DUMP_RESULT="$result" bash ./server-deploy.sh 1.1.0 fit-app-server
  grep -Fxq dump "$EVENTS"
  expect_backup_block env DUMP_RESULT="$result" bash ./server-rollback.sh 1.1.0
  grep -Fxq dump "$EVENTS"
  [[ -z $(find "$BACKUP_DIR" -type f -print -quit) ]]
done

# 账号不匹配、错密、回退使用 root 或仅更新 Web 留用旧后端，均在重建前拒绝。
(
  export BACKUP_DIR="$tmp/account-check-db"
  for bad in DB_USER=root DB_PASSWORD=wrong DB_DOWN=1; do
    : > "$EVENTS"
    expect_block env "$bad" bash ./server-rollback.sh 1.1.0
    ! grep -Eq "root-secret|$TEST_APP_PASSWORD" "$tmp/blocked" || exit 1
    [[ $(cat "$EVENTS") == dump ]]
  done
  expect_block env RUNNING_DB_USER=root bash ./server-deploy.sh 1.1.0 web
  grep -q '未隔离数据库账号' "$tmp/blocked"
  # 重建后的核对仍须拦截不符合预期的后端，禁止把异常版本登记为成功。
  cp "$HISTORY_FILE" history-before-account
  if RUNNING_DB_USER=root bash ./server-deploy.sh 1.1.0 > "$tmp/blocked" 2>&1; then exit 1; fi
  grep -q '未隔离数据库账号' "$tmp/blocked"
  cmp "$HISTORY_FILE" history-before-account
  [[ $(cat "$VERSION_FILE") == 1.0.0 ]]
)

# 首次从首期升级，仅保留文件任务。全关且无表应当允许部署和回退。
grep -v 'server-log-db-clean.sh' first-install > tasks
# 成功时备份先于拉取及重建，保留原有的整套、单端和回退版本语义。
: > "$EVENTS"
(umask 000; CHECK_PRIVATE=yes bash ./server-deploy.sh 1.1.0 > "$tmp/log")
[[ $(stat -c %a "$BACKUP_DIR"/fit_app-*.sql.gz) == 600 ]]
printf 'dump\npull\nup\n' | cmp - "$EVENTS"
[[ $(gzip -dc "$BACKUP_DIR"/fit_app-*.sql.gz) == $'SELECT 1;\n\n-- fit-app-schema-v1 1 '* ]]
[[ $(cat "$VERSION_FILE") == 1.1.0 && $(tail -1 "$HISTORY_FILE") == 1.1.0 ]]
: > "$EVENTS"
bash ./server-rollback.sh > "$tmp/log"
printf 'dump\npull\nup\n' | cmp - "$EVENTS"
[[ $(cat "$VERSION_FILE") == 1.0.0 ]]

for flag in MIGRATE INDEX; do
  expect_block env "FITAPP_LOGS_$flag=true" bash ./server-deploy.sh 1.1.0
  grep -q '数据库清理检查失败' "$tmp/blocked"
done
expect_block env DUMP_RESULT=schema bash ./server-deploy.sh 1.1.0
grep -q '已存在日志表' "$tmp/blocked"
touch "$SERVER_ROOT/log-status/db-required"
expect_block bash ./server-deploy.sh 1.1.0
expect_block env DUMP_RESULT=schema bash ./server-rollback.sh 1.1.0
grep -q '数据库清理检查失败' "$tmp/blocked"
cp first-install tasks
expect_block env DUMP_RESULT=audit bash ./server-deploy.sh 1.1.0
grep -q '审计表和清理标记不一致' "$tmp/blocked"
touch "$SERVER_ROOT/log-status/audit-required"
# 单独验证镜像门禁，模拟成功的清理检查。
(
  mv server-log-db-clean.sh original-clean.sh
  trap 'mv original-clean.sh server-log-db-clean.sh' EXIT
  printf '%s\n' '#!/usr/bin/env bash' 'exit 0' >server-log-db-clean.sh
  chmod +x server-log-db-clean.sh
  expect_block env DUMP_RESULT=audit bash ./server-deploy.sh 1.1.0
  grep -q '不能在注销时清理审计记录' "$tmp/blocked"
)
rm "$SERVER_ROOT/log-status/audit-required" "$SERVER_ROOT/log-status/db-required"
# 即使不采集且目录为空，首次迁移也必须同时试跑两项清理。
grep -v 'server-log-clean.sh' first-install > tasks
expect_block env FITAPP_LOGS_MIGRATE=true bash ./server-deploy.sh 1.1.0
grep -q '日志清理检查未通过' "$tmp/blocked"
cp first-install tasks
expect_block env FITAPP_LOGS_MIGRATE=true CLEAN_EXIT=1 bash ./server-deploy.sh 1.1.0
grep -q '日志清理检查未通过' "$tmp/blocked"
(
  export VERSION_FILE="$tmp/version-probe" HISTORY_FILE="$tmp/history-probe"
  FITAPP_LOGS_MIGRATE=true bash ./server-deploy.sh 1.1.0 > "$tmp/log"
  grep -q ' DISABLED ' "$SERVER_ROOT/log-status/db"
  grep -q ' OK ' "$SERVER_ROOT/log-status/file"
)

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
FITAPP_LOGS_EXTRA_MIGRATE=true FITAPP_LOGS_AUDIT=true FITAPP_LOGS_RECEIVE=true FITAPP_LOGS_PROBE=true \
  FITAPP_DIAGNOSTICS_ENABLED=true FITAPP_DIAGNOSTICS_IDENTITY=true bash ./server-rollback.sh > "$tmp/log"
grep -Fxq '1.0.0 false false false false false false fit-app-server web' "$ACTIONS"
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

# 只核实备份脚本选择的源目录和成品，禁止同步技术日志、临时文件及未核实的转储。
(
  export SERVER_ROOT="$tmp/backup-site" OSS_BUCKET=fixture OSS_PREFIX=fixture OSSUTIL="$tmp/bin/ossutil"
  unset UPLOADS_DIR UPLOADS_BACKUP_DIR UPLOADS_BACKUP_KEEP
  mkdir -p "$SERVER_ROOT"/{uploads,logs/current,logs/isolated-20261214000100}
  touch "$SERVER_ROOT"/logs/{current,isolated-20261214000100}/access-2026-12-14.0.log
  cat > "$tmp/bin/rsync" <<'MOCK'
#!/usr/bin/env bash
set -eu
[[ $# == 3 && $1 == -a && $2 == "$SERVER_ROOT/uploads/" && $3 == "$SERVER_ROOT/backups/uploads/"* ]]
echo "$2" >> "$SERVER_ROOT/sources"
MOCK
  cat > "$OSSUTIL" <<'MOCK'
#!/usr/bin/env bash
set -eu
if [[ $# == 5 && $1 == cp && $2 == -r && $3 == -u ]]; then
  echo "$4" >> "$SERVER_ROOT/sources"
else
  [[ $# == 4 && $1 == cp && $2 == -u && $4 == "oss://fixture/fixture/db/${3##*/}" ]]
  cmp "$3" "$SERVER_ROOT/backups/db/${3##*/}"
  echo "${3##*/}" >> "$SERVER_ROOT/sources"
fi
MOCK
  chmod +x "$tmp/bin/rsync" "$OSSUTIL"
  bash "$source_dir/backup-uploads.sh" >/dev/null
  deny_sync() {
    if bash "$source_dir/backup-to-oss.sh" > /dev/null 2>&1; then exit 1; fi
    [[ $(cat "$SERVER_ROOT/sources") == "$SERVER_ROOT/uploads/" ]]
  }
  deny_sync
  db="$SERVER_ROOT/backups/db"
  mkdir -p "$db/quarantine"
  deny_sync
  business="$db/fit_app-20261231-030000.sql.gz"
  system="$db/mysql-20261231-030000.sql.gz"
  printf 'SELECT 1;\n-- fit-app-schema-v1 1 %064d\n' 0 | gzip > "$business"
  deny_sync
  cp "$business" "$system"
  sha256sum < "$system" | cut -d' ' -f1 > "$system.verified"
  deny_sync
  sha256sum < "$business" | cut -d' ' -f1 > "$business.verified"
  touch "$db/quarantine/fit_app-20261231-030001.sql.gz" "$db/partial.sql.gz.part"
  bash "$source_dir/backup-to-oss.sh" >/dev/null
  printf '%s\n' "$SERVER_ROOT/uploads/" "${business##*/}" "${system##*/}" "$SERVER_ROOT/uploads" | diff -u - "$SERVER_ROOT/sources"
)

./server-log-db-clean.sh --check
grep -q ' DISABLED ' "$SERVER_ROOT/log-status/db"
touch "$SERVER_ROOT/log-status/db-required"
if ./server-log-db-clean.sh --check 2>/dev/null; then exit 1; fi
grep -q ' FAILED ' "$SERVER_ROOT/log-status/db"
./server-log-clean.sh --check
grep -q ' OK ' "$SERVER_ROOT/log-status/file"
grep -q ' FAILED ' "$SERVER_ROOT/log-status/db"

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
echo '通过：备份目录隔离、部署前备份、独立运行时、安装前检查、回退脚本、代理地址核对、锁等待和失败分类'
