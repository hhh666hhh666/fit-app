#!/usr/bin/env bash
# 仅在一次性 MySQL 容器内执行，宿主和共享实例均不可作为目标。
set -euo pipefail
if [[ ${1:-} != --inside ]]; then
  cd "$(dirname "$0")/.."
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
mysql -uroot -e 'CREATE DATABASE fit_app; CREATE TABLE fit_app.food(id INT PRIMARY KEY); INSERT INTO fit_app.food VALUES (7)'
bash /source/scripts/backup-mysql.sh >/dev/null
mysql -uroot fit_app < /source/backend/src/main/resources/db/log-index/V1__error_index.sql
mysql -uroot fit_app <<'SQL'
CREATE TABLE log_audit(id INT);
INSERT INTO log_audit VALUES(1);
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
GRANT SELECT,DELETE ON fit_app.log_error_event TO 'fit_log_clean'@'localhost';
GRANT SELECT,DELETE,UPDATE(empty_ms) ON fit_app.log_error_group TO 'fit_log_clean'@'localhost';
SQL
echo fixture > log-clean.password
chmod 600 log-clean.password
[[ $(bash /source/scripts/server-log-db-clean.sh --batch) == 202 ]]
[[ $(mysql -uroot -BN fit_app -e "SELECT COUNT(*) FROM log_error_event WHERE fingerprint='b'") == 201 ]]
[[ $(mysql -uroot -BN fit_app -e "SELECT COUNT(*) FROM log_error_event WHERE fingerprint='a'") == 0 ]]
[[ $(mysql -uroot -BN fit_app -e "SELECT empty_ms FROM log_error_group WHERE fingerprint='a'") == 1705190400000 ]]
[[ $(mysql -uroot -BN fit_app -e 'SELECT COUNT(*) FROM log_audit') == 1 ]]
export BACKUP_DIR="$PWD/after"
if PARTIAL=1 bash /source/scripts/backup-mysql.sh; then exit 1; fi
[[ -z $(ls -A "$BACKUP_DIR") ]]
dump=$(bash /source/scripts/backup-mysql.sh --print-path)
bash /source/scripts/restore-verify.sh "$dump" >/dev/null
mysql -uroot -e 'CREATE DATABASE restored'
gunzip -c "$dump" | mysql -uroot restored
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
