# 配置口径

这份文档回答的是**「配置值从哪来、冲突时听谁的、哪些值必须换」**。
具体的变量名与默认值**不在这里复述**——真相源是下面三个文件，本文件只写它们的**优先级与纪律**：

| 位置 | 作用 | 什么时候生效 |
|---|---|---|
| `backend/src/main/resources/application.yml` | 默认值（本机开发兜底） | 最低优先级；`mvn spring-boot:run` 直连本机 3306 时用它 |
| `.env`（由 `.env.example` 复制而来） | 本机 / 服务器真值 | `docker compose` 注入，覆盖上面的默认值 |
| 云主机上的编排文件与其 `.env` | 生产真值 | 只在服务器上有；口径同上 |

**判据**：同一项配置在三处都出现时，**后者覆盖前者**；改了值先去看现在到底生效的是哪一层的。

## 必须在本机完成的一次性动作

```bash
cp .env.example .env    # 然后至少把 JWT 密钥换成随机值（生成命令写在 .env.example 注释里）
```

⚠️ `.env` **不入库**（`.gitignore` 已拦），它是每台机器各填各的。
`docker compose` 会读它，`git` 不会碰它——这就是为什么不把真值写进 `docker-compose.*.yml`。

## 本机 dev 的应用端口：后端 8083、前端 5175

固定约定（2026-10-12 定的），起因是本机 8080 常被 quizzy 的 dev 后端占用，而 8081／8082
是两台容器 web 的端口。落点两处，**改端口必须同时改**：

| 端 | 落点 | 值 |
|---|---|---|
| 后端 | `backend/src/main/resources/application.yml` 的 `server.port` | `${SERVER_PORT:8083}` |
| 前端 | `frontend/vite.config.ts` 的 `server.proxy['/api'].target` | `http://127.0.0.1:8083` |

⚠️ **云上容器内的后端仍是 8080，不要跟着改**：`docker-compose.prod.yml` 注入 `SERVER_PORT: 8080`，
它与 `frontend/nginx.conf` 的反代、compose 的 healthcheck、`scripts/server-deploy.sh` 的探测是一套。
「8083」只约束本机裸跑。

⚠️ 起本机后端前先确认端口归属——8080 上有服务不代表是你的后端（症状：注册写错库、接口 500）。

原生 Android 在构建时用 Gradle 属性 `fitApi` 指定服务根地址。模拟器默认通过宿主机映射端口联调。QA 和正式构建要求显式提供 HTTPS 地址，见[原生构建说明](../../android-native/README.md)。

## 本机端口：3307 而不是 3306

开发机上的 3306 已被**另一个项目的 MySQL 容器**占用，所以 `MYSQL_PORT` 设为 3307，
`application.yml` 的默认连接串跟着走 3307。

**改端口要动两处**：`.env` 的 `MYSQL_PORT`（compose 映射）与 `application.yml` 的默认 URL（本机裸跑）。
两处不一致时，症状是「容器在跑但后端报连接被拒」。

## 本机数据库数据：命名卷 `fit-app-mysql-data`

`docker-compose.dev.yml` 把 MySQL 数据放在 Docker 命名卷里，**不绑定挂载宿主机目录**（2026-10-24 起；原先是 `MYSQL_DATA_DIR` → `./.data/mysql`）。理由两条：

- **表名大小写与线上一致**：Windows 盘不区分大小写，MySQL 在绑定挂载的目录上会自动设成 `lower_case_table_names=2`，而线上 Linux 区分大小写——SQL 里表名大小写写错，本机发现不了。
- **首次初始化快**：经 WSL 跨文件系统读写很慢，曾慢到 healthcheck 先把容器判成 unhealthy。

代价是数据不再是仓库旁一个可见目录，备份 / 清库走 docker：

```bash
docker exec fit-app-mysql sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" fit_app' > fit_app.sql   # 备份
docker compose -f docker-compose.dev.yml down -v                                                    # 清库（连卷一起删）
```

⚠️ **从旧版升级的机器**：新卷是空的，起来后是空库（后端启动时 Flyway 建表）。旧数据还在 `./.data/mysql`，
要留的话先用旧版 compose 起一次、按上面备份，再换新版起来导入：
`docker exec -i fit-app-mysql sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" fit_app' < fit_app.sql`。
确认不要了再手工删 `.data/`；`.env` 里残留的 `MYSQL_DATA_DIR` 已无人读，删不删都行。

## 本机裸跑的后端读不到 compose 那套环境变量

`mvn spring-boot:run` 只认**自己进程的环境变量**，不会去读 `.env`，所以数据源密码要靠
`SPRING_DATASOURCE_PASSWORD` 单独给一份，且必须与 `MYSQL_ROOT_PASSWORD` 相同。

⚠️ **遗漏它的症状很会骗人**：`docker ps` 显示数据库 healthy、端口也通，
但后端启动报 `Access denied for user 'root'@'172.19.0.1'`——看着像数据库坏了，其实是**密码没传过去**。
（连本机映射端口时，MySQL 看到的来源 IP 是 Docker 网关地址，不是 127.0.0.1，这一样是正常的。）

**本机裸跑的起法（PowerShell）**：先把 `.env` 注入当前进程的环境变量，再启动——

```powershell
Get-Content .env -Encoding UTF8 | ForEach-Object {
  if ($_ -match '^\s*([A-Za-z_][A-Za-z0-9_]*)\s*=\s*(.+?)\s*$') {
    Set-Item -Path "Env:\$($matches[1])" -Value $matches[2]
  }
}
mvn -B -ntp spring-boot:run
```

⚠️ 读 `.env` 必须显式 `-Encoding UTF8`（PowerShell 5.1 默认按 ANSI 读、遇中文注释会静默丢行——丢的正好可能是要用的那行）。
漏 `FITAPP_JWT_SECRET` 的症状是 `PlaceholderResolutionException`（JwtUtil 的 `@Value` 没有默认值）；漏 `SPRING_DATASOURCE_PASSWORD` 的症状是 `Access denied`。

## 密钥这条为什么特殊

- `FITAPP_JWT_SECRET` 必须是**随机值，至少 32 字节**。
- `application.yml` 里那串默认密钥是**随仓库公开的兜底值**，`JwtUtil` 检测到它时会**拒绝使用**，
  改为启动时随机生成（代价是重启后旧 token 失效、需要重新登录）。

所以「忘了配」的后果是**不便，不是安全漏洞**；但正式环境必须在 `.env` 里给真值，
否则每次重启都会把所有人踢下线——那是个容易被误判成「登录有 bug」的现象。

> 环境变量统一前缀 `FITAPP_`，它从项目名 `fit-app` 派生；改项目名则前缀跟着变。

## 云上：数据库不是自己的容器

`docker-compose.prod.yml` 里**没有 mysql 服务**——云上复用 quizzy 的 `quizzy-mysql` 容器，
只用其中的 `fit_app` 库（[ADR 0005](../adr/0005-deploy-with-quizzy-infra.md)）。生产账号与本地开发分开配置。

| 项 | 云上 |
|---|---|
| `MYSQL_ROOT_PASSWORD` | 宿主备份、恢复及账号检查使用，与共享实例管理员密码一致，不传入应用容器 |
| `FITAPP_DB_PASSWORD` | 生产必填，由[专用账号初始化](../../deploy/README.md#应用数据库账号)生成。后端和 Flyway 固定使用 `fit_service`，密码不得与管理员相同 |
| 库不存在时 | 首次由管理员预建 `fit_app`，已有实例缺库须停止并核查恢复条件 |

⚠️ 备份脚本要 `docker exec` 进 `quizzy-mysql` 去 dump `fit_app`，不能连 `localhost:3306`
（宿主上 3306 只绑回环，且那是 quizzy 的映射；容器里的 localhost 是它自己）。

## 同源部署不需要配 CORS

`fitapp.cors.allowed-origins` 默认为空（= 完全不注册），因为 web 容器与 `/api` 同域。
只有出现**跨域消费者**（独立的移动端域名、第三方页面）时才需要填。
同源却配了 `*` 属于把门拆了，没必要。

本机开发即使把 `.env` 里给 apk 的白名单一起注入后端，也不影响浏览器经 Vite 访问：
`frontend/vite.config.ts` 的 `/api` 代理会去掉 `Origin` 头，让后端按同源请求处理。
⚠️ 绕过代理、从浏览器直连 `:8083` 仍会被判跨域 `403 Invalid CORS request`——那是白名单在正常工作，不是故障。

⚠️ 线上一旦配了白名单，「同源」的判定就依赖后端看到正确的协议：TLS 在宿主 nginx 终止，
后端靠 `server.forward-headers-strategy: native` 读 `X-Forwarded-Proto` 才知道外层是 https。
这条链上任何一环丢了这个头（宿主反代没设、web 容器 nginx 没透传），网页版的 POST 就会
`403 Invalid CORS request`。自查：`curl -X POST https://<域名>/api/auth/login -H 'Origin: https://<域名>'`
不应返回 403。

## 请求诊断开关

[生产编排](../../docker-compose.prod.yml)通过 `FITAPP_SAFE_LOG=true` 启用新版镜像内的 `logback-safe.xml` 与 INFO，控制台只输出受控运行摘要。请勿在共享编排中设置 `LOGGING_CONFIG` 指向新版专有资源，旧镜像回退时没有该文件。生产启动必须保留该配置，禁止把凭据放入 JVM 命令行或 `JAVA_TOOL_OPTIONS`。本地默认日志配置只用于合成数据。

启动期间出现 `CONFIG_BIND` 时检查配置类型和格式，出现 `CONFIG_MISSING` 时检查必需文件及挂载位置。两者均只报告固定原因码，不回显原值。回退时按[部署手册](../../deploy/README.md#回滚)核验镜像能力和开关。

| 配置 | 默认值 | 启用条件 |
|---|---|---|
| `FITAPP_LOGS_EXTRA_MIGRATE` | false | 搭配 MIGRATE、已安装的 V1 和宿主授权标记才执行 V2 |
| `FITAPP_LOGS_AUDIT` | false | 查日志或改状态时记录操作者。依赖 V2、权限和巡检 |
| `FITAPP_LOGS_RECEIVE` | false | 接收登录客户端事件。与审计独立授权 |
| `FITAPP_LOGS_HMAC`、`FITAPP_LOGS_PREVIOUS` | 空 | 当前、轮换前独立持久密钥，各 64 位小写十六进制。明确无旧键时后者填 NONE，缺失停收 |
| `FITAPP_LOGS_ASSETS` | 空 | 逗号分隔的 `版本=assets/产物名.js` 发布清单。空清单拒收带栈上报 |
| `VITE_CLIENT_REPORTS` | false | H5 和内置端构建期开关，同名仓库变量。详见[部署步骤](../../deploy/README.md#客户端异常和审计) |
| `FITAPP_LOGS_PROBE`、`FITAPP_LOGS_PROBE_PASSWORD` | false、空 | 独立账号 fit_probe 密码。探测依赖追踪和查询。SMTP 配置只在[宿主](../../deploy/README.md#邮件告警)保存 |
| `FITAPP_LOGS_QUERY` | false | 管理端只读入口。概览和文件查询依赖追踪 |
| `FITAPP_LOGS_MIGRATE` | false | 仅本次启动申请独立 Flyway 迁移。须通过巡检、告知及[迁移检查](../../deploy/README.md#日志中心) |
| `FITAPP_LOGS_INDEX` | false | 单实例异步写入。启动时检查，之后每 270 秒核验专用账号权限、索引表、时钟及文件和数据库巡检结果。关闭开关、存在 `index-paused` 标记或巡检失效时阻断索引读写 |
| `FITAPP_LOGS_CHANGE` | false | 启用状态更新。依赖查询、索引及同源验证 |
| `FITAPP_LOGS_ORIGIN` | 空 | 唯一可信管理端源，协议、主机和非默认端口，末尾不带斜杠。空值拒绝修改 |
| `FITAPP_DIAGNOSTICS_ENABLED` | false | 后端请求追踪和结构化文件。先通过[宿主检查](../../deploy/README.md#技术日志) |
| `FITAPP_DIAGNOSTICS_PEER` | 空 | 只填写隔离网络中 Web 容器的实际 TCP 对端 IP。即使关闭诊断，该值也决定是否接受单值 X-Real-IP 作为统计与封禁依据，见[来源核对](../../deploy/README.md#访问统计与安全中心)。留空或地址变化时后端生成新编号。部署后检查运行中的 Web 地址，失配时告警，不自动信任新地址 |
| `FITAPP_DIAGNOSTICS_IDENTITY` | false | 依赖追踪开关。完成告知、清理与旧客户端验证后才允许开启 |
| `VITE_DIAGNOSTICS_ENABLED` | false | 构建 H5、内置端和管理端时设为 true。发布流水线通过同名仓库变量传给 Web 构建，先部署兼容服务端 |

迁移与巡检使用 3 秒只读检查预算。检查应用账号、表和宿主巡检状态。紧急停用使用 `log-status/index-paused`，见[日志中心](../../deploy/README.md#日志中心)。

开关变更需要重建对应容器或客户端。关闭采集不会删除既有文件，保留宿主清理。严禁向代理、备份、对象存储或其他采集器复制请求记录。

## 原生更新与隔离迁移

普通整站编排固定 `FIT_NATIVE_UPDATES_ENABLED=false`。禁止依靠普通发版建邀请表或开启更新。隔离实例使用[独立只读挂载示例](../../deploy/native-updates.isolated.yml)，运行前完成[受限数据库准备](../../scripts/native-release/db/README.md)。

| 变量 | 隔离环境要求 |
|---|---|
| `FIT_NATIVE_UPDATES_ENABLED` | 仅显式 `true` 允许检查，且同时关闭 `SPRING_FLYWAY_ENABLED` 和 `FITAPP_LOGS_MIGRATE` |
| `FIT_NATIVE_UPDATES_DIR` | 挂载校验器的整个只读 public 目录，含现行状态、成品及内容为认证代次的 `migration.ready` |
| `FIT_NATIVE_UPDATES_APPLICATION_ID`、`FIT_NATIVE_UPDATES_API_ORIGIN` | 普通演练和无描述三版为 `com.fitapp.nativeapp.updateTest`，限 `https://updates.test.invalid` 或 HTTPS 的 `127.0.0.1`、`10.0.2.2` 加 1024–65535 端口。[隔离 HTTPS 三版](../../scripts/native-release/https/README.md)为 `com.fitapp.nativeapp.repair9.updateTest`，只允许 `https://127.0.0.1:<端口>`，端口范围相同。源不含路径。普通部署示例仍用旧标识 |
| `FIT_NATIVE_UPDATES_TRUST_EPOCH` | 清单信任代次，首代 1，与认证代次分开 |
| `FIT_NATIVE_UPDATES_SIGNER_SHA256` | 唯一 APK 签名证书 DER 的 64 位小写十六进制 SHA-256 |
| `FIT_NATIVE_UPDATES_PUBLIC_KEYS` | 主、备用 P-256 公钥各一项，用逗号连接。每项为 `keyId:标准Base64编码的SPKI` |

原生演练构建的公开属性文件按顺序对应 `apiOrigin`、`trustEpoch`、`signerSha256`、`manifestKeys`。Android 业务 API 在源后拼接 `/api`。禁止把私钥、口令或管理凭据放进配置。独立迁移仅由指定进程读取 `FIT_MIGRATION_URL`、`FIT_MIGRATION_PASSWORD_FILE`，日志检查读取 `FIT_LOG_STATUS_DIR` 和 `FITAPP_LOGS_EXTRA_MIGRATE`。
