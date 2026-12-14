#!/usr/bin/env bash
# 只在宿主运行。发布和回退仅调用 --check，绝不自动建库、改账号或扩权。
set +x
set -euo pipefail
umask 077
env_file=${ENV_FILE:-/srv/fit-app/.env}
container=${MYSQL_CONTAINER:-quizzy-mysql}
mode=${1:-}
abort() { echo "应用数据库账号：$1" >&2; exit 1; }
[[ $mode == --check || $mode == --provision ]] || abort '仅支持 --check 或 --provision'
[[ -f $env_file && ! -L $env_file && $(stat -c '%a:%u' "$env_file") == "600:$EUID" ]] ||
  abort '环境文件须为执行用户持有的 0600 普通文件'
root_pw=$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' "$env_file")
app_pw=$(sed -n 's/^FITAPP_DB_PASSWORD=//p' "$env_file")
[[ -n $root_pw && $root_pw != change-me && $root_pw != *$'\n'* ]] || abort '请检查宿主管理员配置'

# Docker 只接收变量名。密码不放在参数中，不回显 MySQL 原始错误或授权内容。
mysql_exec() {
  docker exec -i -e MYSQL_PWD "$container" mysql --no-defaults -BNr --connect-timeout=3 "$@" 2>/dev/null
}
# 只支持默认库名通配规则。反斜杠将 fit_app 的下划线限定为字面字符。
# 拒绝同名的其他 Host 记录及强制角色，避免本机核验与后端实际命中的权限不同。
state=$(MYSQL_PWD="$root_pw" mysql_exec -uroot fit_app <<'SQL'
SELECT COUNT(*), COALESCE(SUM(Host='%'),0) FROM mysql.user
 WHERE User='fit_service';
SELECT @@global.partial_revokes=0 AND @@global.mandatory_roles='';
SQL
) || abort '无法核对账号，请检查实例、库名及宿主凭据'

grants='SELECT, INSERT, UPDATE, DELETE, CREATE, DROP, REFERENCES, INDEX, ALTER, CREATE TEMPORARY TABLES'
scope='`fit\_app`.*'
account='`fit_service`@`%`'
if [[ $mode == --provision ]]; then
  [[ $state == $'0\t0\n1' ]] || abort '账号已存在或实例授权规则不兼容，禁止覆盖'
  [[ -z $app_pw ]] || abort '专用密码已配置，禁止覆盖'
  # 只接受一个空占位或缺省。保留原文件中所有其他行。
  tmp=$(mktemp "$env_file.XXXXXX")
  trap 'rm -f -- "$tmp"' EXIT
  awk '/^[[:space:]]*(export[[:space:]]+)?FITAPP_DB_PASSWORD[[:space:]]*=/ {
         if ($0 != "FITAPP_DB_PASSWORD=" || ++seen > 1) exit 1
         next
       } { print }' "$env_file" >"$tmp" || abort '请检查专用密码占位'
  app_pw=$(openssl rand -hex 32)
  [[ $app_pw =~ ^[0-9a-f]{64}$ && $app_pw != "$root_pw" ]] || abort '生成独立凭据失败'
  printf 'FITAPP_DB_PASSWORD=%s\n' "$app_pw" >>"$tmp"
  # 先锁定再授权，凭据落盘后才允许连接。中途失败保留现场，人工核实后处理。
  MYSQL_PWD="$root_pw" mysql_exec -uroot fit_app <<SQL || abort '创建或授权失败，核实账号及锁定状态'
CREATE USER $account IDENTIFIED BY '$app_pw' ACCOUNT LOCK;
GRANT $grants ON $scope TO $account;
SQL
  mv -T -- "$tmp" "$env_file" || abort '账号已锁定，保存凭据失败，请核实账号状态'
  trap - EXIT
  MYSQL_PWD="$root_pw" mysql_exec -uroot fit_app <<<"ALTER USER $account ACCOUNT UNLOCK" ||
    abort '凭据已保存，解锁失败，请核实账号状态'
else
  [[ $state == $'1\t1\n1' ]] || abort '账号缺失、同名冲突或实例授权规则不兼容'
fi

[[ $app_pw =~ ^[0-9a-f]{64}$ && $app_pw != "$root_pw" ]] || abort '须配置独立专用密码'
actual=$(MYSQL_PWD="$app_pw" mysql_exec --protocol=TCP -h127.0.0.1 -ufit_service fit_app <<'SQL'
SELECT CURRENT_USER();
SHOW GRANTS;
SQL
) || abort '专用账号连接失败'
expected="fit_service@%
GRANT USAGE ON *.* TO $account
GRANT $grants ON $scope TO $account"
[[ $actual == "$expected" ]] || abort '实际账号或授权与本站库权限清单不符'
echo '应用数据库账号及库级权限检查通过'
