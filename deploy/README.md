# 部署侧配置模板

这里放**要传到服务器上、但不随镜像走**的东西：宿主反代的站点配置、云端环境变量样例。

**不在这里的东西**：compose 编排（`docker-compose.prod.yml` 在仓库根）、部署脚本（`scripts/server-*.sh`）、
发布流水线（`.github/workflows/release.yml`）——它们由发布流程自动送到服务器，不需要手工传。

**机器级档案也不在这里**：部署主机 `aliyun` 的规格、端口总表、域名解析（灰云 / 橙云）与 SSH / Cloudflare 隧道接入方式，
统一维护在 GitHub 仓库 [hhh666hhh666/servers](https://github.com/hhh666hhh666/servers) 的 `aliyun/` 目录
（查阅以 GitHub 为准，不假设本机有克隆副本）；本文件只管 fit-app 自己的部署、备份与回滚。

## 首次上线前的准备清单

1. **镜像仓库 = ghcr.io**：无需任何配置——CI 用内置 `GITHUB_TOKEN` 推送（workflow 已声明 `packages: write`）。
   首次推送后，把两个包（fit-app-server / fit-app-web）的可见性改成 **public**，服务器才能匿名拉取。
2. **服务器**：装好容器运行时；确认 80/443 上的对外入口归谁管（若已有面板或反代，就让它反代到本项目的 web 端口，别抢端口）。
3. **仓库 Secrets**：`DEPLOY_SSH_KEY` / `DEPLOY_SSH_KNOWN_HOSTS`（后者可选，不配则 CI 现场 ssh-keyscan）。
4. **服务器上的 `.env`**：照 `.env.cloud.example` 填好，放在 `/srv/fit-app/.env`。**这个文件不入库**。
5. **数据库**：云上**不自带 MySQL**——复用同机 quizzy 的 `quizzy-mysql` 容器里的 `fit_app` 库
   （[ADR 0005](../docs/adr/0005-deploy-with-quizzy-infra.md)）。前提：quizzy 已在跑，
   且 `.env` 里的 `MYSQL_ROOT_PASSWORD` 与 `/srv/quizzy/.env` **同值**；`fit_app` 库首次部署自动建。
6. **宿主反代**：web 容器只绑回环 `127.0.0.1:8082`（8081 已被 quizzy-web 占）。
   用面板就加一条反代到 `http://127.0.0.1:8082`；不用面板就照 `nginx/site.conf.example`。
   ⚠️ 安全组与防火墙都**不要**放行 8082——反代走机器内部回环。
   ⚠️ 站点里要设 `client_max_body_size 55m`：单张图片最多 50MB（ADR 0051），宝塔全局默认是 50m，刚好 50MB 的图会被拦成 413。线上已在 fit 站点的 vhost 里加了（2026-11-06）。
7. **图片目录**：餐照实体存在服务器文件系统上（[ADR 0026](../docs/adr/0026-photo-storage-and-backup.md)），
   compose 已把 `/srv/fit-app/uploads` 绑定到容器的 `/data/uploads`。
   ⚠️ 这个目录**必须持久**——它不随容器重建消失，但也绝不能写成容器里的可写层路径
   （那会导致「库还在、照片全没」）。建议先手工 `mkdir -p /srv/fit-app/uploads`，
   免得 Docker 自动创建时属主不对。备份目录 `/srv/fit-app/backups/` 与它分开，别放在 uploads 里面。
   动作动图另放在同一目录的 `exercise-media/` 下（[ADR 0055](../docs/adr/0055-exercise-dataset-and-media.md)），
   不随镜像发布：在本机跑 `bash scripts/exercise-dataset/sync-media.sh aliyun:/srv/fit-app/uploads` 同步上去，
   重跑只补缺。没同步时动作详情页照常显示文字，只是没有动图。
8. **异地备份（OSS）**——**可后补，不挡发版**：没配 `OSS_BUCKET` 时 `backup-to-oss.sh` 会优雅跳过
   （不是失败），库与图片的本地备份照常。想启用时再补这一项：服务器上装并配置 ossutil，
   凭据只存在于服务器、**不进仓库**：
   ```bash
   curl -fsSL -o /usr/local/bin/ossutil \
     https://gosspublic.alicdn.com/ossutil/1.7.19/ossutil64 && chmod 755 /usr/local/bin/ossutil
   ossutil config -e oss-cn-<地域>-internal.aliyuncs.com -i <AccessKeyId> -k <AccessKeySecret>
   ```
   然后在 `/srv/fit-app/.env` 里加 `OSS_BUCKET=<桶名>`。**桶建成私有的**——里面有训练记录与餐照。

## 怎么传

发布流水线每次部署都会把 compose 与脚本 scp 到 `/srv/fit-app/compose/`。
本目录下的两份模板只在**首次**手工传一次：

```bash
scp deploy/.env.cloud.example  <user>@<host>:/srv/fit-app/.env   # 然后改真值
scp deploy/nginx/site.conf.example <user>@<host>:/etc/nginx/conf.d/<site>.conf
```

## 线上代码只能靠发版换（没有「手工同步」这条捷径）

线上跑的是镜像，不是源码：服务器上**没有仓库、没有 git**，编排里也**没有 `build:`**（小机器跑 Maven 必 OOM，
构建一律在流水线上做）。所以「把新代码同步到线上」= 换镜像 tag，而镜像由发布流水线构建。

真要绕开版本 tag 也有一条手工路径：本机构建后推一个非版本 tag，再到服务器上 `bash server-deploy.sh <tag>`——
脚本不挑 tag，能跑。但代价是 `.current-version` / `.version-history` 会记下它，回滚链从此混入一个与 git tag
对不上的落点；同时绕开版本门禁与迁移重放。**结论：要动线上就发版；只想看效果用本机，别动线上。**

compose 与本目录下的脚本倒是可以不发版就换（`scp` 到 `/srv/fit-app/compose/`），但下次发版会被整体覆盖——
这是「服务器上的编排 = 这个 tag 的编排」这条设计的一部分，仓库始终是真相源。

## 备份与恢复

设计见 [ADR 0026](../docs/adr/0026-photo-storage-and-backup.md)。**日常不需要人工介入**：

| 时机 | 做什么 | 脚本 |
|---|---|---|
| 全量部署、单端部署和回退拉取镜像前 | 强制备份业务库，**失败即中止部署** | `backup-mysql.sh` |
| 每天 03:25 | **quizzy 库**（与 fit_app 共用实例，用它自己的脚本） | `quizzy/.../backup-mysql.sh` |
| 每天 03:27 | **MySQL 系统库**（账号与权限） | `backup-system-mysql.sh` |
| 每天 03:30 | 给餐照目录打一份硬链接快照（保留 30 册） | `backup-uploads.sh` |
| 每天 03:35 | fit_app 库全量 dump（保留 30 份） | `backup-mysql.sh` |
| 每天 03:50 | 推一份异地副本到 OSS | `backup-to-oss.sh` |
| 每次发版、部署**之后** | 用最新备份做一次恢复演练 | `restore-verify.sh` |

**范围说明**：`fit_app`、`quizzy`、`mysql` 三个库**共用同一个 MySQL 实例**（`quizzy-mysql`），
故障域完全相同，所以每日任务也覆盖另外两个——quizzy 用它自己的脚本（那是它仓库管的东西，
这里只调用），系统库用本仓库的 `backup-system-mysql.sh`。⚠️ 三者保留策略不同：
fit_app 与系统库留 **30 份**、quizzy 按它自己的规则留 **7 天**、且 quizzy 的 dump **未压缩**。

⚠️ 顺序是**先图片、后数据库**。两者没法在同一瞬间完成，顺序决定「万一卡在中间」的最坏结果：
先图后库最坏是多一张没人认领的图片（无害）；反过来会出现「记录指向不存在的图」（空号，最麻烦）。

部署脚本调用 `backup-mysql.sh --print-path`，备份脚本完整解压校验并确认内容非空后才将临时文件改名，返回落盘路径。脚本缺失、为空、不可执行、导出失败或未返回非空备份文件时，部署停止，不拉取镜像、不重建容器、不更新版本和历史记录。手工更新脚本时须一同更新部署和备份脚本，并恢复执行权限。

⚠️ **恢复演练是把备份灌进同一个 MySQL 实例**的临时库，而它与 quizzy 共用、容器内存上限 384 MB。
图片移出数据库之后 dump 只有 120 K 左右，演练是秒级的事；脚本另有一道**体积闸**
（默认 8 MB，可用 `VERIFY_MAX_MB` 覆盖），过大的 dump 会**跳过而不去灌**——2026-10-16 踩过一次：
一份含图片的 15 MB dump 把 mysqld 灌到被内核 OOM-killer 杀掉。恢复演练发生在部署完成后，保留 `continue-on-error`。发布摘要单列演练结果。超限跳过（退出码 3）和执行失败都会告警，须另行核验。检查演练对象与部署前备份路径是否一致，若期间产生了更新的备份，须指定部署前的文件另行验证。

**装定时任务**（只在服务器上跑一次；幂等，重复跑不会重复添加）：

```bash
bash /srv/fit-app/compose/scripts/server-install-cron.sh
```

**手工跑 / 看日志**：

```bash
cd /srv/fit-app/compose/scripts
bash backup-uploads.sh && bash backup-mysql.sh && bash backup-to-oss.sh   # 立刻备一轮
bash restore-verify.sh                                                   # 验最新那份能不能恢复
tail -50 /var/log/fit-app-backup.log
```

## 技术日志

按 [RFC 0002](../docs/rfc/0002-logging.md) A1 至 A13 在隔离环境验收。[功能开关](../docs/operations/configuration.md#请求诊断开关)默认关闭。上线前核对旧日志副本与期限，取得旧客户端等效告知的证据。身份采集最后开启。任何一项未通过都保持关闭。

1. 对照[宿主样例](nginx/site.conf.example)和 [Web 配置](../frontend/nginx.conf)检查两层 `nginx -T`，含默认站点、嵌套位置、重写和面板采集。只允许宿主反代访问 Web 入口，确认公网编号已覆盖。用合成标记触发拒绝、超时和重写，两层文件及 Docker 输出均不得有请求明细。无法隔离时停止发布。重建后脚本核对后端实际配置的可信对端与 Web 在 `fit-app_default` 的地址。失配时仅告警，后端为未匹配请求重新编号。核实网络隔离后再更新 `FITAPP_DIAGNOSTICS_PEER` 并重建后端，不自动信任重建后的地址。
2. 仅后端挂载 `/srv/fit-app/logs/current`。宿主目录限 root，单写进程，禁用备份和快照。历史按类别限额，当前预留至少 100 MiB 可用空间。核实挂载、磁盘水位、配额、时钟同步和写权限。容器进入降级时检查受控原因及丢弃计数。
3. 宿主需要 Linux、Python 3.11 以上、cron、systemd、flock 和 timeout。首次随关闭开关的版本交付脚本。在 `/srv/fit-app/compose/scripts` 执行 `bash server-install-cron.sh`，核对原备份不变，文件与数据库清理各只有一条任务。执行 `./server-log-clean.sh --check` 实际清除到期文件并核验句柄。部署试跑遇到锁占用最多等待 10 秒，退出码 75 表示锁超时，待整点清理结束后再试。定时清理每轮互斥，失败后 5 分钟重试，最多 55 分钟。停止应用或回退时保留任务。
4. 获准运维在宿主执行 `./server-logs.sh query`，默认最近一小时。用 `--trace`、`--operation`、`--error` 传完整编号，或用 `--user` 在终端隐式输入内部编号。可加 `--category error` 查关联异常。禁止把用户编号写入命令行，身份不明时停用账号查询。按写入时间查询，`--start` 和 `--end` 接受带时区的 ISO 时间，省略时区按北京，左闭右开，最长一天。按原请求时间排查时预留一小时延迟。结果截断时分段缩小范围，不能判定操作属于同一人。
5. 发现超期、时钟异常、不可写或清理失败时，关闭身份及采集，隔离问题目录，核验旧句柄、空间与副本，按故障处理。回退时保留 `FITAPP_SAFE_LOG=true`，无受控输出能力的旧镜像不能作为回退目标。禁止向旧镜像注入不存在的 `LOGGING_CONFIG`。回退前核实旧镜像的控制台输出和代理配置通过 A3、A5、A6。清理继续运行，禁止回灌业务库来撤销日志。

时钟跳变后，写线程暂停并丢弃队列。恢复需要两次间隔至少 30 秒的稳定巡检采样和正常目录检查。宿主按待删文件的链接数、路径、目录同步和句柄核验删除，允许活跃日志继续增长。空探针满 5 分钟且无占用时清理。归档中断后，原件仍在时可重建临时压缩件。若原件与已发布归档内容冲突，保留文件并报告故障。压缩文件截断时可查看完整行并按提示续查，无法确认完整性的操作编号查询拒绝拼接。

### 日志中心

生产操作须获授权。沿用 [RFC 0002 第 2 节](../docs/rfc/0002-logging.md#2-现状与依据)，原实例本地恢复日志的例外见 [RFC 0003](../docs/rfc/0003-recovery-binlog.md)。禁止调整共享实例、强制轮转或清除共享日志。

1. 关闭所有 `FITAPP_LOGS_*` 功能，先交付新备份、恢复和清理脚本。仅当迁移与索引开关均关闭、备份中无日志索引表且没有 `db-required` 标记时，首次部署和回退可先交付脚本。交付后、迁移前重装受管 cron，核对脚本权限及唯一路径。`server-log-clean.sh` 整点、`server-log-db-clean.sh` 第 5 分钟各运行一次。后者独立锁，每 5 分钟重试，整轮 50 分钟。两者分别执行 `--check`，先确认数据库显示 DISABLED。应用仅只读挂载 `/srv/fit-app/log-status` 目录。文件 `file` 和 `db` 每行依次为任务、计划秒、完成秒、最近成功秒、结果码、数量，时间为 Unix 秒。未知或逾期先查调度与时钟。
2. 发布前核对首期 `VITE_DIAGNOSTICS_ENABLED` 构建值，保留现有诊断能力。迁移前实测账号页常驻提示和注销确认，记录旧端等效告知覆盖情况。确认应用无权读取 binlog，只有恢复人员能将原实例本地副本用于恢复。禁止用于查询、导出或回填。仅第二阶段两张索引表在本地恢复日志中的记录适用例外。写入和删除都可能留下关联信息，30 天是过期配置，实际清除无确定上限。旧端覆盖、访问权限或用途不明时停在此步。
3. 按下文逐项核实副本和清除记录，核对备份、回退条件及两项清理试跑后才可签发。签发、续期和撤销都记录时间、范围、证据与复核人，禁止记录行内容或凭据。
4. 停旧写入者，先在隔离库验证两步转储及恢复。迁移和备份不得并行。仅本轮打开迁移开关启动，检查独立历史和两张空表，随即关闭迁移开关。禁止回填。主转储只含业务表和迁移历史，诊断与审计表仅追加结构。任一步失败禁止发布备份。保留新版脚本，含回退期间。
5. 为宿主清理配置 MySQL 本地账号 `fit_log_clean`，只授予 `fit_app.log_error_event` 和 `fit_app.log_error_group` 的 SELECT、DELETE 以及组表 UPDATE(empty_ms)。密码只保存在 `/srv/fit-app/log-clean.password`，属执行用户、0600，禁止放进命令行或挂给应用。创建持久空标记 `log-status/db-required`，禁止随停用或回退移除。再次执行两项 `--check`，确认锁冲突会拒绝、结果文件更新且数据库为 OK。缺表或凭据失效必须先恢复清理。
6. 获准后按[配置表](../docs/operations/configuration.md#请求诊断开关)启用单写实例、查询，最后按需启用同源状态修改。反代原样保留 Origin 和 Sec-Fetch-Site。巡检启动先验，之后每 270 秒复查，3 秒超时，满 5 分钟失效。失效即停用索引相关操作。文件排查独立。第二阶段无法追溯操作者，不启用客户端上报或审计。
7. 回退先关闭修改、查询、索引、迁移，撤销证明，停止写入者。旧服务禁止恢复索引读写。保留兼容的清理、备份脚本和遗留副本告知。回退不会清除已写入的恢复日志。禁止用业务库回灌撤销日志功能。时间点恢复另见[从备份恢复](#从备份恢复)。

#### 留期证明的签发和续期

只读核验普通和慢查询日志、其他日志去向、复制与离线归档、备份、快照，包括复制出的 binlog。无活跃连接不能证明无副本。核实云快照和实例级备份是否包含共享 MySQL 数据盘。计入写入、重写、删除及清理延迟，从原请求到最后一份关联副本删除，按最坏小时数向上取整。无副本才填 0。覆盖范围不明、缺证或超过 336 小时均禁止签发。

每次记录核验时间、`max_binlog_size`、分片数量、活动分片大小、最早分片年龄、各已关闭分片最后修改时间、最近启动或自然轮转时间。比较上次清单和清除记录。不能由文件大小预测轮转日期，也不能用修改时间推断最早写入。按以下规则处理低流量实例。

- 首次无历史，能证明没有已关闭且到期的分片时，可保留初始清单。活动分片超过 30 天仍可等待自然轮转。
- 已关闭分片最后修改满 30 天后，有证据证明尚无启动或刷新机会才可记为等待清除。续期沿用等待记录。出现清除机会后核实已移除。首次已有到期分片且缺乏历史、刷新后仍残留、清理报错、证据中断时拒签或立即撤销。

在对应实例宿主只读挂载目录原子替换 `log-status/retention`，宿主管理员持有，目录 0700、文件 0600，普通文件最多 256 字节，禁止软链。证明限本实例，不自动续期。复核和失效用 Unix 秒，最近失败秒 < 复核秒 ≤ 当前秒 < 失效秒。任选一种格式。

- 旧格式依次写复核秒、失效秒、二进制日志及上述六项最坏小时数，共九项。七类均限 0–336 小时。开启 binlog 时须有实际清除证据，自动清理开启且过期秒为正、不超过声明小时数乘 3600。全零仅限无相关日志和副本。
- 新格式为 `recovery-v1 <复核秒> <失效秒> 2592000 <普通小时> <慢查小时> <其他小时> <复制小时> <备份小时> <快照小时>`。仅接受单个 ASCII 空格分隔的无符号十进制整数，无前导零，可有一个末尾 LF。有效期最多 2,592,000 秒。要求 binlog 开启、ROW、自动清理开启且过期参数恰为 2,592,000 秒。其余六项仍限 0–336 小时。

启动迁移和运行巡检读取 `@@global` 的 `log_bin`、`binlog_format`、`binlog_expire_logs_auto_purge`、`binlog_expire_logs_seconds`、`general_log`、`slow_query_log`。普通或慢查声明为 0 时对应开关必须关闭。连接、查询和读结果合计限 3 秒。迁移前重读证明，首次要求文件 OK、数据库 DISABLED 且无标记。已有表要求独立历史、标记和清理成功。`LOG_MIGRATION_BLOCKED` 表示前置条件未通过，业务仍启动。若 DDL 已开始后失败，保持关闭并检查两表与独立历史。

合法换证后暂停索引读写直至复检通过。证明失效、时钟异常、清理失败、配置不符或巡检超期时立即撤销证明并记录失败时间。实例、权限、告知或去向变化时主动撤销。巡检有检测窗口，核查其间副本。恢复配置不能复用原证明。重启前确认已撤销，进程内失败时间不会跨重启保留。重新核实全部条件，用晚于失败秒的复核时间重新签发，等待巡检。日常续期无需清空索引。

### 独立日志运行时

系统默认 Python 过旧时，将核验过来源和摘要的兼容解释器独立安装到 `/srv/fit-app/runtime/python/bin/python3`，保持系统默认解释器不变。运行时目录及上级由 root 管理，不允许其他用户写入。保留解释器版本和来源记录，更新前先在隔离环境复测，确认可切换回上一个合格的运行时。

清理和查询统一通过 `server-logs.sh` 调用。专用目录不存在时才使用系统 `python3`，解释器损坏或版本低于 3.11 时停止。安装调度前在脚本目录执行 `env -i PATH=/usr/bin:/bin ./server-logs.sh --help`，验证 cron 最小环境能加载工具。此命令不查询或删除日志。安装脚本也会在改写计划前检查入口。

### 代理变更核对

1. 另行确认后，先保存本站配置和面板附加配置的可恢复副本。按实际生效的站点和 include 范围调整，关闭本站的文件及 syslog 请求明细，检查嵌套 location、重写与错误输出。禁止直接修改其他站点共用的采集规则。
2. 对照[站点样例](nginx/site.conf.example)在外层覆盖请求编号，在内层透传。先做配置语法检查，再核实完整生效配置和其他站点隔离。验证重载后面板没有重新生成附加日志。
3. 未经授权不重载。获准变更后用合成请求验证正常、拒绝和超时场景。其他站点出现异常时隔离本站流量并恢复已核验的配置，重新检查后再决定是否恢复服务。

## 从备份恢复

任何 binlog 时间点恢复（PITR）、恢复账号库或仅重置自增值前，撤销证明，关闭迁移、索引、查询、状态修改和身份采集，停应用和其他写入者。隔离恢复目标和旧索引，继续清理旧副本，重放期间禁止应用接入。记录恢复点、账号表自增值与旧日志最大内部编号。将 `logs/current` 整个目录在原盘更名为 `logs/isolated-YYYYMMDDhhmmss`（UTC），保持文件名和日期不变。创建权限 0700 的空 `current`，旧目录仍由同一任务清理，禁止复制、提前删除或跨目录关联。恢复后核对账号连续性和编号重用。自增值更高也不能证明主体一致。恢复或重放完成后，在无其他写入者时核实结构，并在恢复目标库执行以下无筛选计数。

```sql
SELECT COUNT(*) FROM log_error_event;
SELECT COUNT(*) FROM log_error_group;
```

两表必须均为 0，保存核验证据，首次放行前再查一次。过期明细、未过期旧明细、仅有组都阻断。巡检无法识别所有旧记录。任一非空、结构不符或无法取证时保持隔离，禁止签发、启用索引或恢复身份关联。两表均缺失须单独核对迁移历史及首次建表前提，不能视为空表。

带回旧数据时另获处置授权并核实备份、范围和恢复方式，禁止自动清表。核实空表、业务数据、范围外账号及目录隔离，复跑 A13、B3 和两项清理，复核[告知和留期](#日志中心)并重新签发后才可放行。

```bash
# 结构化数据：把某一份灌回库（先停后端，避免恢复期间继续写入）
gunzip -c /srv/fit-app/backups/db/fit_app-<时间戳>.sql.gz \
  | docker exec -i -e MYSQL_PWD="$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' /srv/fit-app/.env)" \
      quizzy-mysql mysql -uroot fit_app

# 图片：从某一天的快照整册拷回（快照里那天的样子就是恢复目标）
rsync -a --delete /srv/fit-app/backups/uploads/2026-10-16/ /srv/fit-app/uploads/

# 只丢了一张：从快照里单独捞回来
cp /srv/fit-app/backups/uploads/2026-10-16/1/2026-10-12/lunch.jpg /srv/fit-app/uploads/1/2026-10-12/
```

更坏的情况（整机没了）：从 OSS 拉回 `oss://<桶>/fit-app/db/` 与 `.../uploads/`，再按上面两步灌回。
⚠️ 这条路径**没有演练过**——恢复演练脚本目前只覆盖「库能恢复成可用的库」，整机重建属已知空白。

## 授予或撤销管理员

管理端（`https://<站点>/admin/`，[ADR 0048](../docs/adr/0048-admin-console-and-preset-archive.md)）只认用户表上的管理员标记，界面上没有授予入口，要在服务器上手写一条 SQL：

```bash
docker exec -i -e MYSQL_PWD="$(sed -n 's/^MYSQL_ROOT_PASSWORD=//p' /srv/fit-app/.env)" \
  quizzy-mysql mysql -uroot fit_app -e "UPDATE user SET admin = 1 WHERE username = '<用户名>'"
```

撤销就把 `1` 改成 `0`。每次请求都会查这个标记，改完立即生效，不用重启，也不用重新登录。

## 回滚

使用兼容的完整版本回滚。首次采用新版部署脚本前，先准备独立的兼容回退版本，完成隔离演练和备份核验。原版 `v0.46.0` 会恢复 Web 请求日志，旧后端也可能输出数据库地址。它不能直接作为回退目标。缺少可用回退版本时暂停发布。

### 准备首个兼容回退版本

[导出脚本](../scripts/prepare-log-rollback.sh)需要完整 Git 历史。它从 `v0.46.0` 的固定提交导出业务代码，叠加 PR #13 合入时的受控启动、日志输出、Web 代理和注销告知。保留编译所需依赖，不注册请求采集过滤器。该版本仅供首期兼容回退，不能用于含后续不兼容迁移的版本。

在仓库根目录执行下列命令。输出目录必须尚不存在。镜像使用独立名称，禁止覆盖原版标签。命令只在本地构建，不上传镜像、不触发发布。

```bash
out=$(mktemp -d)/compat
bash scripts/prepare-log-rollback.sh "$out"
tag=0.46.0-compat-58838b2
docker build --build-arg APP_VERSION="$tag" -t "fit-app-server:$tag" "$out/backend"
docker build --build-context admin="$out/admin" --build-arg APP_VERSION=0.46.0-compat \
  --build-arg APP_COMMIT=58838b2 --build-arg VITE_DIAGNOSTICS_ENABLED=false \
  -t "fit-app-web:$tag" "$out/frontend"
```

在隔离环境确认镜像标记、配置失败分类、数据库断开时的控制台输出、更新包校验和注销告知。按先部署回退候选、再部署新版、最后执行回退的顺序核验登录、训练、图片和备份恢复。正式使用前需记录已复测镜像的不可变摘要，经授权后再交付镜像。不得直接推送发布标签。

### 执行回退

1. 隔离流量，停止按账号查询。在宿主配置中关闭追踪和身份采集，保留定时清理。核实目标客户端的构建开关。回滚脚本也会为本次 Compose 重建强制关闭两个后端开关，不修改宿主配置文件。
2. 核对目标镜像来源和内容。使用本项目受控构建的镜像，后端和 Web 的 `io.fit-app.logging` 标签分别为 `server-v1` 和 `web-v1`。提供受控启动与运行摘要的后端、关闭逐次访问和错误明细的 Web 才可声明相应标记。部署脚本在拉取后、重建前检查两端，含单端部署时留用的容器。缺少标记或检查失败时保留现有容器，不能靠补标签绕过。标签只声明构建能力，还需在隔离环境核验实际输出。
3. 通过下列脚本回退。直接用 Compose 换镜像会绕过部署检查。默认选择最近一次不同的整套版本，重复发布同版会跳过。单端部署会清空 `.current-version`，保留整套发布历史。此时或历史不一致时，先核实两端实际版本，再显式指定兼容的整套版本。

```bash
cd /srv/fit-app/compose/scripts
bash server-rollback.sh            # 回到上一个不同的整套版本
bash server-rollback.sh "$TARGET"  # 或先将 TARGET 设为已核验的兼容版本
```

4. 恢复流量前核实两层代理生效配置、清理任务、健康检查、登录、训练读写、原图和历史检索。按 [RFC 0002 第 7 节](../docs/rfc/0002-logging.md) 验证 A3、A5、A6。未通过则保持隔离。流水线失败时不再转发容器原始输出，运维在宿主查看受控摘要。

⚠️ **回滚只换代码，不回滚数据库**——迁移是不可逆的，所以部署前必须先备份
（2026-10-16 起这一步由 `server-deploy.sh` 在 `up -d` 之前**强制**执行，备份失败会中止部署）。
