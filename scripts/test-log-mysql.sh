#!/usr/bin/env bash
# 仅在一次性 MySQL 容器内执行，宿主和共享实例均不可作为目标。
set -euo pipefail
if [[ ${1:-} != --inside ]]; then
  cd "$(dirname "$0")/.."
  # 只用示例环境和合成密码渲染真实编排，不读取本机 .env。
  export MYSQL_ROOT_PASSWORD=fixture-host-only APP_VERSION=fixture
  compose_config() { docker compose --env-file deploy/.env.cloud.example -f docker-compose.prod.yml config --format json; }
  if FITAPP_DB_PASSWORD='' compose_config >/dev/null 2>&1; then echo '空应用密码未阻断'; exit 1; fi
  FITAPP_DB_PASSWORD=fixture-service-only compose_config | "${PYTHON:-python3}" -c '
import json, sys
services = json.load(sys.stdin)["services"]
env = services["fit-app-server"]["environment"]
assert env["SPRING_DATASOURCE_USERNAME"] == "fit_service"
assert env["SPRING_DATASOURCE_PASSWORD"] == "fixture-service-only"
assert "createDatabaseIfNotExist" not in env["SPRING_DATASOURCE_URL"]
assert "fixture-host-only" not in str(services)
assert "fixture-service-only" not in str(services["web"])
'
  name="fit-log-test-$$"
  docker run -d --network none --name "$name" -e MYSQL_ALLOW_EMPTY_PASSWORD=yes \
    -v "$PWD:/source:ro" mysql:8 --skip-log-bin >/dev/null
  trap 'docker rm -f "$name" >/dev/null' EXIT
  docker exec "$name" bash /source/scripts/test-log-mysql.sh --inside
  exit
fi
[[ -f /.dockerenv && ${MYSQL_ALLOW_EMPTY_PASSWORD:-} == yes && -d /source/scripts ]]
for i in {1..90}; do
  if mysql -uroot -e 'SELECT 1' >/dev/null 2>&1 && [[ $(cat /proc/1/comm) == mysqld ]]; then break; fi
  sleep 1
done
export SERVER_ROOT=/tmp/fixture MYSQL_CONTAINER=fixture
mkdir -p "$SERVER_ROOT/bin"
cd "$SERVER_ROOT"
# 容器内直接运行真实客户端。只替换 docker 转发层和测试时钟。
cat > bin/docker <<'EOF'
#!/usr/bin/env bash
set -eu
if [[ $1 == inspect ]]; then echo true; exit; fi
while [[ $1 != fixture ]]; do shift; done
shift
if [[ $1 == mysqldump && $* == *--no-data* && ${PARTIAL:-} == 1 ]]; then echo partial; exit 9; fi
if [[ $* == *-uroot* ]]; then unset MYSQL_PWD; fi
exec "$@"
EOF
printf '%s\n' '#!/bin/bash' 'if [[ $* == "-u +%s%3N" ]]; then echo 1705190400000; else exec /bin/date "$@"; fi' > bin/date
chmod +x bin/*
export PATH="$PWD/bin:$PATH"
echo MYSQL_ROOT_PASSWORD=fixture > .env
export ENV_FILE="$PWD/.env"
chmod 600 "$ENV_FILE"
account() { bash /source/scripts/server-app-db.sh "$@"; }
deny() {
  if account "$@" >result 2>&1; then echo "专用账号应拒绝 $1" >&2; exit 1; fi
}
deny --provision  # 禁止自行建库
mysql -uroot -e 'CREATE DATABASE fit_app; CREATE DATABASE fitXapp'
deny --check
chmod 644 "$ENV_FILE"
deny --provision
chmod 600 "$ENV_FILE"
echo FITAPP_DB_PASSWORD= >> "$ENV_FILE"
cp "$ENV_FILE" duplicate
echo FITAPP_DB_PASSWORD= >>duplicate
chmod 600 duplicate
ENV_FILE="$PWD/duplicate" deny --provision
account --provision >result 2>&1 || { echo "专用账号初始化失败"; exit 1; }
[[ $(stat -c %a "$ENV_FILE") == 600 ]]
grep -Fxq 'MYSQL_ROOT_PASSWORD=fixture' "$ENV_FILE"
pw=$(sed -n 's/^FITAPP_DB_PASSWORD=//p' "$ENV_FILE")
[[ $pw =~ ^[0-9a-f]{64}$ && $(<result) != *"$pw"* ]]
deny --provision
account --check
app() { MYSQL_PWD="$pw" mysql --no-defaults -BNr --protocol=TCP -h127.0.0.1 -ufit_service fit_app "$@"; }
app -e 'CREATE TABLE food(id INT PRIMARY KEY); INSERT INTO food VALUES (7)'
if app -e 'USE fitXapp' 2>/dev/null; then exit 1; fi
if app -e 'SELECT COUNT(*) FROM mysql.user' 2>/dev/null; then exit 1; fi
[[ $(app -e "SELECT COUNT(*) FROM information_schema.user_privileges WHERE privilege_type <> 'USAGE'") == 0 ]]
app -e 'SELECT @@global.log_bin,@@global.binlog_format,@@global.binlog_expire_logs_auto_purge,
               @@global.binlog_expire_logs_seconds,@@global.general_log,@@global.slow_query_log' >/dev/null
# 角色、其他库授权和全局权限都不能夹带进部署。拒绝同名的另一个连接来源。
mysql -uroot -e "CREATE USER 'fit_service'@'localhost'"
deny --check
mysql -uroot -e "DROP USER 'fit_service'@'localhost'; GRANT REPLICATION SLAVE ON *.* TO 'fit_service'@'%'"
deny --check
mysql -uroot -e "REVOKE REPLICATION SLAVE ON *.* FROM 'fit_service'@'%'; GRANT SELECT ON fitXapp.* TO 'fit_service'@'%'"
deny --check
mysql -uroot -e "REVOKE SELECT ON fitXapp.* FROM 'fit_service'@'%'; CREATE ROLE 'extra'; GRANT 'extra' TO 'fit_service'@'%'"
deny --check
mysql -uroot -e "REVOKE 'extra' FROM 'fit_service'@'%'"
account --check
printf 'MYSQL_ROOT_PASSWORD=fixture\nFITAPP_DB_PASSWORD=%064d\n' 0 >wrong
chmod 600 wrong
ENV_FILE="$PWD/wrong" deny --check
[[ $(<result) != *"$pw"* ]]
# 专用密码不得复用宿主管理员密码，即使 SQL 客户端可以连上。
printf 'MYSQL_ROOT_PASSWORD=%s\nFITAPP_DB_PASSWORD=%s\n' "$pw" "$pw" >wrong
ENV_FILE="$PWD/wrong" deny --check
[[ $(<result) != *"$pw"* ]]
bash /source/scripts/backup-mysql.sh >/dev/null
app < /source/backend/src/main/resources/db/log-index/V1__error_index.sql
app < /source/backend/src/main/resources/db/log-extra/V2__client_audit.sql
mkdir -p log-status
touch log-status/audit-required
mysql -uroot fit_app <<'SQL'
INSERT INTO log_audit VALUES('keep',1,'STATUS','OK',1,1,4102444800000);
INSERT INTO log_audit WITH RECURSIVE seq(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM seq WHERE i<201)
SELECT MD5(i),2,'STATUS','OK',1,1,1 FROM seq;
CREATE TABLE traffic_event(id INT PRIMARY KEY);
INSERT INTO traffic_event VALUES(9);
CREATE TABLE ip_block(ip VARCHAR(45) PRIMARY KEY);
INSERT INTO ip_block VALUES('192.0.2.1');
CREATE TABLE linked(food_id INT REFERENCES food(id));
INSERT INTO linked VALUES(7);
SET time_zone='+08:00';
INSERT INTO log_error_group(fingerprint,first_ms,last_ms) VALUES ('a',1,1),('b',2,2),('c',3,3);
UPDATE log_error_group SET empty_ms=1 WHERE fingerprint='c';
INSERT INTO log_error_event(event_key,fingerprint,started_ms,terminal_ms,written_ms,expires_ms,source,route_key,site_key,error_type,reason_code)
WITH RECURSIVE seq(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM seq WHERE i<401),
times AS (SELECT i,IF(i<201,1704153300000,1704153900000) t FROM seq)
SELECT MD5(i),IF(i<201,'a','b'),t,t,t,LEAST(t+1209600000,(t DIV 86400000 + 13)*86400000),'SERVER','private','','IO','UNKNOWN' FROM times;
CREATE USER 'fit_log_clean'@'localhost' IDENTIFIED BY 'fixture';
GRANT SELECT,DELETE ON fit_app.log_audit TO 'fit_log_clean'@'localhost';
GRANT SELECT,DELETE ON fit_app.log_error_event TO 'fit_log_clean'@'localhost';
GRANT SELECT,DELETE,UPDATE(empty_ms) ON fit_app.log_error_group TO 'fit_log_clean'@'localhost';
SQL
echo fixture > log-clean.password
chmod 600 log-clean.password
[[ $(bash /source/scripts/server-log-db-clean.sh --batch) == 0 ]]
[[ $(mysql -uroot -BN fit_app -e "SELECT COUNT(*) FROM log_error_event") == 402 ]]
[[ $(mysql -uroot -BN fit_app -e "SELECT COUNT(*) FROM log_error_group") == 3 ]]
[[ $(mysql -uroot -BN fit_app -e 'SELECT COUNT(*) FROM log_audit') == 202 ]]
export BACKUP_DIR="$PWD/after"
if PARTIAL=1 bash /source/scripts/backup-mysql.sh; then exit 1; fi
[[ -z $(ls -A "$BACKUP_DIR") ]]
dump=$(umask 000; bash /source/scripts/backup-mysql.sh --print-path)
[[ $(stat -c %a "$dump") == 600 ]]
verify() { bash /source/scripts/restore-verify.sh "$1" >/dev/null; }
gzip -dc "$dump" | sed '/^-- fit-app-schema-/d' | gzip > legacy.sql.gz
verify legacy.sql.gz
mysql -uroot fit_app -e 'CREATE TABLE new_feature(id INT); ALTER TABLE linked ADD COLUMN note TEXT'
if verify legacy.sql.gz; then exit 1; fi
export REQUIRE_MANIFEST=1
verify "$dump"
for sql in 'DROP TABLE linked;' 'ALTER TABLE linked ADD COLUMN note TEXT;' 'INSERT INTO traffic_event SELECT * FROM fit_app.traffic_event;'; do
  { gzip -dc "$dump"; echo "$sql"; } | gzip > broken.sql.gz
  if verify broken.sql.gz; then exit 1; fi
done
if verify legacy.sql.gz; then exit 1; fi
gzip -dc "$dump" | sed '/^-- fit-app-schema-/p' | gzip > duplicate.sql.gz
if verify duplicate.sql.gz; then exit 1; fi
mysql -uroot -e 'CREATE DATABASE restored'
gunzip -c "$dump" | mysql -uroot restored
[[ $(mysql -uroot -BN restored -e 'SELECT COUNT(*) FROM traffic_event') == 0 ]]
[[ $(mysql -uroot -BN restored -e 'SELECT ip FROM ip_block') == 192.0.2.1 ]]
[[ $(mysql -uroot -BN restored -e 'SELECT id FROM food JOIN linked ON id=food_id') == 7 ]]
# 模拟时间点重放后的四种结果。仅在演练库事务中注入旧记录，不清除任何数据。
counts='SELECT COUNT(*) FROM log_error_event; SELECT COUNT(*) FROM log_error_group;'
[[ $(mysql -uroot -BN restored -e "$counts") == $'0\n0' ]]
for expires in 1 4102444800000 group; do
  event=''
  expected=$'0\n1'
  if [[ $expires != group ]]; then
    event="INSERT INTO log_error_event SELECT * FROM fit_app.log_error_event LIMIT 1;
           UPDATE log_error_event SET expires_ms=$expires;"
    expected=$'1\n1'
  fi
  result=$(mysql -uroot -BN restored -e "START TRANSACTION;
    INSERT INTO log_error_group SELECT * FROM fit_app.log_error_group WHERE fingerprint='b';
    $event $counts ROLLBACK;")
  [[ $result == "$expected" && $result != $'0\n0' ]]
done
echo 'B3 隔离 MySQL 清理、两步转储、结构、空表和关联恢复通过'
