#!/usr/bin/env bash
# 仅由 test.mjs 在专用实例内调用。替换容器和 OSS 边界，运行原备份与恢复脚本。
set -euo pipefail
umask 077
[[ ${FIT_TEST_DISPOSABLE_NATIVE_DB:-} == true && $FIT_MYSQL_PORT =~ ^[0-9]+$ ]]
cd "$(dirname "$0")/../.."
export SERVER_ROOT=$PWD/native-release/db/target/"$1"/fixture
export ENV_FILE="$SERVER_ROOT/.env" MYSQL_CONTAINER=fixture OSS_BUCKET=fixture
export OSSUTIL="$SERVER_ROOT/bin/ossutil" PATH="$SERVER_ROOT/bin:$PATH"
unset BACKUP_DIR VERIFY_DB VERIFY_MAX_MB DB_NAME SYS_DB
[[ -f $ENV_FILE && ${1:-} == mysql-* ]]
mkdir -p "$SERVER_ROOT/bin" "$SERVER_ROOT/remote"
cat > "$SERVER_ROOT/bin/docker" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
if [[ $1 == inspect ]]; then echo true; exit; fi
[[ $1 == exec ]]
while [[ $1 != fixture ]]; do shift; done
shift
tool=$1
shift
[[ $tool == mysql || $tool == mysqldump ]]
opts=(--no-defaults --no-login-paths --protocol=tcp --host=127.0.0.1 --port="$FIT_MYSQL_PORT")
actual=$(mysql "${opts[@]}" -uroot -BNr -e "SELECT @@datadir" </dev/null)
actual=${actual%$'\r'}
actual=${actual//\\//}
[[ ${actual%/} == "$FIT_EXPECTED_DATA" ]]
if [[ $tool == mysqldump && $* == *--no-data* && ${BAD_DUMP:-0} == 1 ]]; then
  echo 'INSERT INTO native_update_grant VALUES(1,0,0);'
fi
if [[ $tool == mysql && $* == *"DROP DATABASE"* && ${FAIL_CLEANUP:-0} == 1 ]]; then exit 2; fi
"$tool" "${opts[@]}" "$@" | sed 's/\r$//'
EOF
cat > "$OSSUTIL" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
[[ $# == 4 && $1 == cp && $2 == -u && $4 == "oss://fixture/fit-app/db/${3##*/}" ]]
cp -- "$3" "$SERVER_ROOT/remote/"
EOF
chmod +x "$SERVER_ROOT/bin/"*
[[ $(command -v docker) == "$SERVER_ROOT/bin/docker" ]]
# 在 Git Bash 减少启动子进程的开销，同名脚本仍用于 timeout 启动的子命令。
docker() ( source "$SERVER_ROOT/bin/docker" "$@" )
export -f docker
db=$SERVER_ROOT/backups/db
verify() { REQUIRE_MANIFEST=1 bash restore-verify.sh "$1" >/dev/null; }
reject() { if "$@" >"$SERVER_ROOT/rejected" 2>&1; then echo '异常备份未被拦截' >&2; exit 1; fi; }
if [[ $2 == pre || $2 == ready ]]; then
  file=$(bash backup-mysql.sh --print-path)
  verify "$file"
  basename "$file" > "$SERVER_ROOT/$2"
  exit
fi
[[ $2 == full ]]
verify "$db/$(cat "$SERVER_ROOT/pre")"
BAD_DUMP=1 reject bash backup-mysql.sh
[[ -z $(find "$db" -name '*.part' -print -quit) ]]
# 按部署时的执行权限运行 cron 入口，不能依赖开发机或检出目录的执行位。
mkdir "$SERVER_ROOT/scripts"
cp backup-{monitored,mysql,schema}.sh restore-verify.sh "$SERVER_ROOT/scripts/"
chmod +x "$SERVER_ROOT/scripts/backup-mysql.sh"
bash "$SERVER_ROOT/scripts/backup-monitored.sh"
grep -q ' OK ' "$SERVER_ROOT/log-status/backup"
bash backup-mysql.sh >/dev/null
dump=$(bash backup-mysql.sh --print-path)
verify "$dump"
for sql in 'DROP TABLE native_update_grant;' 'ALTER TABLE native_update_grant DROP FOREIGN KEY native_update_account;' \
           'INSERT INTO native_update_grant SELECT * FROM fit_app.native_update_grant;' \
           'INSERT INTO
native_update_grant SELECT * FROM fit_app.native_update_grant;'; do
  { gzip -dc "$dump"; echo "$sql"; } | gzip > "$SERVER_ROOT/broken.sql.gz"
  reject verify "$SERVER_ROOT/broken.sql.gz"
done
cp "$dump" "$SERVER_ROOT/cleanup.sql.gz"
FAIL_CLEANUP=1 reject verify "$SERVER_ROOT/cleanup.sql.gz"
grep -q '未能确认清理临时库' "$SERVER_ROOT/rejected"
bash backup-system-mysql.sh >/dev/null
mkdir "$db/quarantine"
cp "$SERVER_ROOT/broken.sql.gz" "$db/quarantine/fit_app-20010101-000000.sql.gz"
cp "$SERVER_ROOT/broken.sql.gz" "$db/partial.sql.gz.part"
tampered="$db/fit_app-20990101-000000.sql.gz"
cp "$SERVER_ROOT/broken.sql.gz" "$tampered"
cp "$dump.verified" "$tampered.verified"
reject bash backup-to-oss.sh
[[ -z $(ls -A "$SERVER_ROOT/remote") ]]
rm "$tampered" "$tampered.verified"
bash backup-to-oss.sh >/dev/null
for file in "$db"/*.sql.gz; do
  cmp "$file" "$SERVER_ROOT/remote/${file##*/}"
done
basename "$dump" > "$SERVER_ROOT/full"
