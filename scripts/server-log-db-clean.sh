#!/usr/bin/env bash
# 与文件任务只共享调度和状态格式，不共享锁、凭据或重试。
set -euo pipefail
cd "$(dirname "$0")"
if [[ ${1:-} != --batch ]]; then
  exec ./server-log-clean.sh --database "$@"
fi

root=${SERVER_ROOT:-/srv/fit-app}
secret="$root/log-clean.password"
[[ -f $secret && ! -L $secret && $(stat -c '%a:%u' "$secret") == "600:$EUID" ]]
MYSQL_PWD=$(<"$secret")
[[ -n $MYSQL_PWD ]]
export MYSQL_PWD
# 不读取事件内容。删除、空组计时与容量淘汰使用同一语义。
# 即使标记误丢，已授予清理账号的审计表仍须继续清理。
audit=$(docker exec -i -e MYSQL_PWD "${MYSQL_CONTAINER:-quizzy-mysql}" \
  mysql -BN --connect-timeout=3 -ufit_log_clean fit_app \
  -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='log_audit'")
[[ $audit == 0 || $audit == 1 ]]
total=0
while :; do
  now=$(date -u +%s%3N)
  [[ $now =~ ^[0-9]{13}$ ]]
  clean_audit=''
  if [[ $audit == 1 || -e $root/log-status/audit-required ]]; then
    clean_audit="DELETE FROM log_audit WHERE expires_ms <= $now ORDER BY expires_ms,event_key LIMIT 200; SET @removed=@removed+ROW_COUNT();"
  fi
  result=$(docker exec -i -e MYSQL_PWD "${MYSQL_CONTAINER:-quizzy-mysql}" \
    mysql -BN --connect-timeout=3 -ufit_log_clean fit_app <<SQL
SET SESSION innodb_lock_wait_timeout=3;
START TRANSACTION;
DELETE FROM log_error_event WHERE expires_ms <= $now ORDER BY expires_ms,event_key LIMIT 200;
SET @removed=ROW_COUNT();
$clean_audit
UPDATE log_error_group g SET empty_ms=$now
 WHERE empty_ms IS NULL AND NOT EXISTS (SELECT 1 FROM log_error_event e WHERE e.fingerprint=g.fingerprint);
DELETE FROM log_error_group WHERE empty_ms <= $now-7776000000 ORDER BY empty_ms LIMIT 200;
SELECT @removed+ROW_COUNT();
COMMIT;
SQL
  )
  [[ $result =~ ^[0-9]+$ ]]
  total=$((total + result))
  (( result > 0 )) || break
done
echo "$total"
