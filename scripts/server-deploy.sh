#!/usr/bin/env bash
# 云上部署：拉取镜像仓库里指定版本的镜像，重启 fit-app-server / web。
# 由发布流水线经 SSH 调用；也可在服务器上手动跑（回滚就是手动跑一个旧版本）。
#
#   bash server-deploy.sh <版本号> [web|fit-app-server|all]   # 版本号不带 v，如 1.1.0
#
# 从部署脚本继承下来的设计（要改这里之前先读这几条）：
#   * 数据库是**别人的容器**（quizzy-mysql，见 ADR 0005）：只检查它在跑，绝不 up / 重建 / 停止；
#   * 拉取镜像前必须完成业务库备份，失败时保留现有容器和版本记录。
#   * 等 healthcheck（无 healthcheck 的容器退回看 State.Status）；
#   * 失败时提示核对受控摘要与兼容回滚版本。
#
# ⚠️ 服务器上没有 git，版本号一律从参数拿。
# ⚠️ 必须显式 --env-file：云端 .env 不在 compose 所在目录，而 compose 默认只找自己所在的目录。
# ⚠️ 本文件必须是 LF 换行，CRLF 会让 bash 报 bad interpreter（见 .gitattributes）。
set -euo pipefail

cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

COMPOSE_FILE="${COMPOSE_FILE:-../docker-compose.prod.yml}"
SERVER_ROOT="${SERVER_ROOT:-/srv/fit-app}"
ENV_FILE="${ENV_FILE:-$SERVER_ROOT/.env}"
VERSION_FILE="${VERSION_FILE:-$SERVER_ROOT/compose/.current-version}"

RAW_VERSION="${1:-}"
SCOPE="${2:-all}"

# ⚠️ 两组名字别混：compose **服务名**（compose 子命令的参数）与 **容器名**（docker 子命令的参数）。
#    服务名定义在 docker-compose.prod.yml 的 services: 下（fit-app-server / web），
#    容器名是 container_name（fit-app-server / fit-app-web）。
#    给 compose 传容器名会报 `no such service`；给 docker 传服务名会报 `No such object`。
case "$SCOPE" in
  all)            SERVICES=(fit-app-server web) ;;
  fit-app-server) SERVICES=(fit-app-server) ;;
  web)            SERVICES=(web) ;;
  *)              echo "用法：$0 <版本号，如 1.1.0> [web|fit-app-server|all]" >&2; exit 1 ;;
esac

if [ -z "$RAW_VERSION" ]; then
  echo "用法：$0 <版本号，如 1.1.0> [web|fit-app-server|all]" >&2
  echo "服务器上没有 git，版本号必须显式给（CI 传 tag 去掉 v 前缀之后的值）。" >&2
  exit 1
fi

# 镜像 tag 不带 v（git tag 带）。compose 不支持 ${VAR#v} 截断，所以剥前缀只能发生在这里。
APP_VERSION="${RAW_VERSION#v}"
export APP_VERSION

compose() { docker compose -f "$COMPOSE_FILE" --env-file "$ENV_FILE" "$@"; }

fail() {
  local reason="$1"; shift
  echo "" >&2
  echo "部署失败：$reason" >&2
  echo "" >&2
  # 失败时可能仍运行着旧镜像，避免把旧容器的原始输出带到发布流水线。
  echo "请在宿主核对受控摘要和实际镜像。回退前隔离流量，执行 bash server-rollback.sh <已验证的兼容版本>。" >&2
  echo "  数据在 quizzy 的 MySQL 实例里（$MYSQL_CONTAINER 的 fit_app 库），不在容器里，不会被卷走。" >&2
  exit 1
}

# 等 healthcheck 跑到 healthy；没有 healthcheck 的容器（web）退回看 State.Status=running。
wait_ready() {
  local name="$1" limit="${2:-180}" elapsed=0 status=""
  while [ "$elapsed" -lt "$limit" ]; do
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}{{.State.Status}}{{end}}' "$name" 2>/dev/null || echo missing)"
    case "$status" in
      healthy|running) echo "    $name 就绪（$status，等了 ${elapsed}s）"; return 0 ;;
      missing)         echo "    $name 不存在" >&2; return 1 ;;
    esac
    sleep 5; elapsed=$((elapsed + 5))
  done
  echo "    等了 ${limit}s，$name 仍是 $status" >&2
  return 1
}

# ---- 1. 前置检查 ----
docker compose version >/dev/null 2>&1 || { echo "docker compose 用不了" >&2; exit 1; }
[ -f "$COMPOSE_FILE" ] || { echo "找不到 $COMPOSE_FILE" >&2; exit 1; }
[ -f "$ENV_FILE" ] || { echo "找不到 $ENV_FILE（云端 .env，模板见仓库 deploy/.env.cloud.example）" >&2; exit 1; }

echo "==> 部署 $APP_VERSION（范围：${SERVICES[*]}）"

# ---- 2. 只确认外部 MySQL 在跑，绝不碰它 ----
# ⚠️ 数据库是 quizzy 的容器（ADR 0005），不归本脚本管：
#    不 up、不 restart、不 down，连 --no-deps 都不需要——compose 里根本没有 mysql 服务。
#    它没在跑时**直接失败**，而不是把别人的容器拉起来（那会顺带影响 quizzy 的可用性）。
MYSQL_CONTAINER="${MYSQL_CONTAINER:-quizzy-mysql}"
if docker ps --format '{{.Names}}' | grep -qx "$MYSQL_CONTAINER"; then
  echo "==> 外部 MySQL $MYSQL_CONTAINER 已在运行"
else
  echo "" >&2
  echo "外部 MySQL 容器 $MYSQL_CONTAINER 没在运行。" >&2
  echo "它是 quizzy 的容器，请去 /srv/quizzy 那边处理（bash /srv/quizzy/compose/scripts/server-compose.sh ps）。" >&2
  echo "本脚本不会替你拉起它。" >&2
  exit 1
fi

# ---- 3. 所有部署路径共用这一步，包括单端发布和回退 ----
if [[ ! -f ./backup-mysql.sh || ! -s ./backup-mysql.sh || ! -x ./backup-mysql.sh ]]; then
  echo "部署前备份脚本 backup-mysql.sh 缺失、为空或不可执行，请检查脚本和权限" >&2
  exit 1
fi
echo "==> 部署前备份"
dump=$(ENV_FILE="$ENV_FILE" MYSQL_CONTAINER="$MYSQL_CONTAINER" bash ./backup-mysql.sh --print-path) || {
  echo "部署前备份失败，中止部署" >&2
  exit 1
}
if [[ $dump != *.sql.gz || ! -f $dump || ! -s $dump ]]; then
  echo "部署前备份未返回有效文件，中止部署" >&2
  exit 1
fi
echo "部署前备份完成：$dump"

# ---- 4. 拉取新镜像并替换业务容器 ----
# 先 pull 再 up：把「拉不到镜像」这类失败挡在替换之前。
# 有留存文件时，即使关闭采集，回退部署仍需清理。
LOG_ROOT="$SERVER_ROOT/logs"
[[ ! -L "$LOG_ROOT" && ! -L "$LOG_ROOT/current" ]] || { echo "拒绝日志目录软链接"; exit 1; }
[[ ! -L "$SERVER_ROOT/log-status" ]] || exit 1
[[ ! -L "$SERVER_ROOT/log-health" ]] || exit 1
install -d -m 700 "$SERVER_ROOT/log-status" "$SERVER_ROOT/log-health"
install -d -m 700 "$LOG_ROOT" "$LOG_ROOT/current"
# 在拉取和重建前用实际专用密码试连，并核对 Compose 渲染出的凭据。
ENV_FILE="$ENV_FILE" MYSQL_CONTAINER="$MYSQL_CONTAINER" bash ./server-app-db.sh --check
# 完整配置仅进入解析器，只返回镜像名与开关。
settings=$(compose config --format json | python3 -c '
import json, sys
services = json.load(sys.stdin)["services"]
backend = services["fit-app-server"]
env = backend["environment"]
with open(sys.argv[1], encoding="utf-8") as f:
    passwords = [line.rstrip("\n").split("=", 1)[1] for line in f if line.startswith("FITAPP_DB_PASSWORD=")]
if (env.get("SPRING_DATASOURCE_USERNAME") != "fit_service" or not env.get("SPRING_DATASOURCE_PASSWORD")
        or passwords != [env["SPRING_DATASOURCE_PASSWORD"]] or "MYSQL_ROOT_PASSWORD" in env):
    sys.exit("后端必须使用已核验的本站专用数据库账号")
if str(env.get("FITAPP_SAFE_LOG")).lower() != "true":
    sys.exit("后端必须启用受控日志输出")
db = any(str(env.get("FITAPP_LOGS_" + key, "false")).lower() != "false" for key in ("MIGRATE", "INDEX"))
print(backend["image"], services["web"]["image"], str(env["FITAPP_DIAGNOSTICS_ENABLED"]).lower(), int(db))
' "$ENV_FILE")
read -r server_image web_image capture db_enabled <<< "$settings"
# 首次切换不能只换 Web，防止保留使用旧管理员账号的后端。
check_running_account() {
  docker inspect --format '{{json .Config.Env}}' fit-app-server | python3 -c '
import json, sys
env = dict(item.split("=", 1) for item in json.load(sys.stdin) if "=" in item)
if env.get("SPRING_DATASOURCE_USERNAME") != "fit_service" or "MYSQL_ROOT_PASSWORD" in env:
    sys.exit("运行中的后端未隔离数据库账号，请使用专用账号整套部署")
'
}
if [[ $SCOPE == web ]]; then check_running_account; fi
# 旧版本首次交付脚本时尚无数据库 cron。已落库后即使回退也必须继续清理。
marker="$SERVER_ROOT/log-status/db-required"
tables=$(gzip -dc "$dump" | awk '/^CREATE TABLE `log_error_(group|event)`/ {found++} END {print found+0}')
audit_marker="$SERVER_ROOT/log-status/audit-required"
audit_tables=$(gzip -dc "$dump" | awk '/^CREATE TABLE `log_audit`/ {found++} END {print found+0}')
if [[ -L $audit_marker || ( $audit_tables != 0 && ! -f $audit_marker ) || ( $audit_tables == 0 && -e $audit_marker ) ]]; then
  echo "审计表和清理标记不一致，停止部署" >&2
  exit 1
fi
if [[ -L $marker || ( $tables != 0 && ! -f $marker ) ]]; then
  echo "已存在日志表，禁止跳过数据库清理" >&2
  exit 1
fi
if [[ $db_enabled == 1 || -e $marker || -L $marker ]]; then
  [[ -x ./server-log-db-clean.sh ]] && ./server-log-db-clean.sh --check || { echo "数据库清理检查失败"; exit 1; }
else
  echo "尚无日志索引，迁移前请安装并核验数据库清理 cron"
fi
if [[ $db_enabled == 1 ]]; then
  if [[ $tables == 0 && ! -e $marker ]]; then
    grep -Eq '^db [0-9]+ [0-9]+ 0 DISABLED 0$' "$SERVER_ROOT/log-status/db" || exit 1
  elif [[ $tables != 2 || ! -f $marker ]] || ! grep -q ' OK ' "$SERVER_ROOT/log-status/db"; then
    echo "日志表、标记或清理结果不一致，停止部署" >&2
    exit 1
  fi
fi
if [[ $db_enabled == 0 && $capture == false ]] &&
   [ -z "$(find "$LOG_ROOT" -type f -print -quit)" ]; then
  echo "日志采集关闭，目录为空"
else
  [ -x ./server-log-clean.sh ] && [ -x ./server-logs.sh ] && [ -r ./server-logs.py ] || { echo "缺少日志脚本"; exit 1; }
  ./server-log-clean.sh --check || { echo "日志清理检查未通过，停止部署"; exit 1; }
  python3 -c 'import shutil,sys
if shutil.disk_usage(sys.argv[1]).free < 100 * 1024**2:
    sys.exit("日志目录可用空间低于 100 MiB")' "$LOG_ROOT/current"
fi

echo "==> 拉取镜像 $APP_VERSION"
compose pull "${SERVICES[@]}" || fail "拉取镜像失败（仓库上有 $APP_VERSION 这个 tag 吗？）" "${SERVICES[@]}"

# 同时检查将要部署的镜像和单端部署时保留的另一端。未通过时绝不重建。
check_log_image() {
  local service=$1 ref=$2 container=$3 expected=$4 actual
  if [[ $SCOPE != all && $SCOPE != "$service" ]]; then
    ref=$(docker container inspect --format '{{.Image}}' "$container") || return 1
  fi
  actual=$(docker image inspect --format '{{index .Config.Labels "io.fit-app.logging"}}' "$ref") || return 1
  if [[ $actual != "$expected" ]]; then
    echo "$service 镜像缺少日志兼容标记 $expected，拒绝部署。请使用已验证的兼容版本。" >&2
    return 1
  fi
}
check_log_image fit-app-server "$server_image" fit-app-server server-v1
check_log_image web "$web_image" fit-app-web web-v1
if [[ $audit_tables != 0 ]]; then
  ref=$server_image
  if [[ $SCOPE == web ]]; then ref=$(docker container inspect --format '{{.Image}}' fit-app-server); fi
  [[ $(docker image inspect --format '{{index .Config.Labels "io.fit-app.audit"}}' "$ref") == delete-v1 ]] ||
    { echo "该镜像不能在注销时清理审计记录，禁止回退" >&2; exit 1; }
fi

# --no-deps：不动依赖链（fit-app-server/web 都在 SERVICES 里显式给出，不需要额外拉起谁）
echo "==> 重建并启动：${SERVICES[*]}"
maintenance="$SERVER_ROOT/log-status/maintenance"
if [[ $SCOPE != web ]]; then
  start=$(date +%s)
  tmp=$(mktemp "$maintenance.XXXXXX")
  printf '%s %s\n' "$start" "$((start+120))" > "$tmp"
  mv -T "$tmp" "$maintenance"
fi
compose up -d --pull never --no-deps "${SERVICES[@]}" || fail "compose up 失败" "${SERVICES[@]}"

# ---- 5. 等健康检查 ----
echo "==> 等待容器就绪"
# wait_ready 走 docker inspect，要用**容器名**；fail 里的 compose logs 用**服务名**
case "$SCOPE" in
  fit-app-server|all) wait_ready "fit-app-server" 180 || fail "后端未通过健康检查" fit-app-server
    rm -f -- "$maintenance" ;;
esac
case "$SCOPE" in
  web|all)    wait_ready "fit-app-web" 60    || fail "前端容器没起来" web ;;
esac

check_running_account
# 重建后检查实际运行的后端和 Web，即使只部署其中一端也检查。
# 仅提取代理配置，不打印容器环境，不自动修改信任范围。
check_log_peer() {
  local setting expected actual
  setting=$(docker inspect --format '{{range .Config.Env}}{{if eq (index (split . "=") 0) "FITAPP_DIAGNOSTICS_PEER"}}{{println .}}{{end}}{{end}}' fit-app-server) || {
    echo "⚠️ 无法读取后端诊断代理配置，请人工核对" >&2
    return
  }
  expected=${setting#FITAPP_DIAGNOSTICS_PEER=}
  [[ -n "$expected" ]] || return 0
  actual=$(docker inspect --format '{{with index .NetworkSettings.Networks "fit-app_default"}}{{.IPAddress}}{{end}}' fit-app-web) || actual=""
  if [[ -z "$actual" || "$expected" != "$actual" ]]; then
    echo "⚠️ 诊断代理地址失配或无法核验。请核对 FITAPP_DIAGNOSTICS_PEER 并重建后端，未匹配请求由后端重新编号。" >&2
  fi
}
check_log_peer

# ---- 6. 探一下真实端口（只告警，不中断）----
if command -v curl >/dev/null 2>&1; then
  case "$SCOPE" in
    fit-app-server|all)
      docker exec "fit-app-server" curl -fsS --max-time 5 -o /dev/null http://127.0.0.1:8080/v3/api-docs \
        && echo "    后端 /v3/api-docs 正常" \
        || echo "    ⚠️ 后端探测失败，看容器日志" ;;
  esac
fi

# ---- 7. 记下已上线版本，供回滚读取 ----
# 历史只记录完整的版本对。单端操作不应让后续回退把两个镜像误当成同一版本。
if [[ $SCOPE == all ]]; then
  mkdir -p "$(dirname "$VERSION_FILE")"
  echo "$APP_VERSION" > "$VERSION_FILE"
  echo "$APP_VERSION" >> "${HISTORY_FILE:-$(dirname "$VERSION_FILE")/.version-history}"
else
  mkdir -p "$(dirname "$VERSION_FILE")"
  : > "$VERSION_FILE"
  echo "单端部署，已清空当前整套版本号。回退时请显式指定兼容版本。"
fi

echo "==> 部署完成，当前状态"
compose ps
echo "已上线：$APP_VERSION（范围：$SCOPE）"
