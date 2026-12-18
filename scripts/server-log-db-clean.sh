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
# 保留巡检、权限和调度状态，不再按旧到期字段删除任何行。
audit=$(docker exec -i -e MYSQL_PWD "${MYSQL_CONTAINER:-quizzy-mysql}" \
  mysql -BN --connect-timeout=3 -ufit_log_clean fit_app \
  -e "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE() AND table_name='log_audit'")
[[ $audit == 0 || $audit == 1 ]]
checks="SELECT 1 FROM log_error_group LIMIT 1; SELECT 1 FROM log_error_event LIMIT 1;"
if [[ $audit == 1 || -e $root/log-status/audit-required ]]; then
  checks+=" SELECT 1 FROM log_audit LIMIT 1;"
fi
docker exec -i -e MYSQL_PWD "${MYSQL_CONTAINER:-quizzy-mysql}" \
  mysql -BN --connect-timeout=3 -ufit_log_clean fit_app -e "$checks" >/dev/null
echo 0
