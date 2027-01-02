# 测试与验证

按[审阅检查表](../ai-workflow/templates/review.md)确定本地验证范围。下列命令从对应工程目录执行。远端任务见[持续集成工作流](../../.github/workflows/ci.yml)，分层和新增测试的要求见[系统说明](./系统说明.md)。

## 持续集成范围

所有 PR 都运行文档、静态检查和仓库守卫。[范围检查](../../scripts/ai/ci-scope.mjs)核实 PR 合并提交的两个父提交，比较目标提交与合并结果。重命名同时计入旧路径与新路径。仅修改 `docs/` 下的 Markdown 或[根文档清单](../../scripts/ai/preflight.mjs)中的文件时，工程任务仍运行并报告免构建原因。构建输入、测试样本和脚本中的 Markdown 按所属路径判断。

单工程及共享文件按[本地验证规则](../ai-workflow/handbook/local-pr.md#执行检查)检查。合并差异不明或主干推送时运行全部工程。等待脚本会核对任务和步骤，独立审阅、合并及正式发布的授权条件不变。

### Android PR 分流

[文件清单与判定规则](../../scripts/ai/android-scope.mjs)只对已有普通文件的内容修改减免专项。范围检查读取目标提交和合并结果中的 Git 对象。一个 PR 含多处改动时，按需要最多检查的文件执行。

| 改动 | 常规客户端 | 两版升级与 HTTPS | 三版同签与包名切换 |
|---|---|---|---|
| 清单内的主题、动效、展示组件、部分业务代码和对应测试，或只改既有主题的背景色、强调色字面量 | 执行 | 免跑 | 免跑 |
| 清单内的登录、账号、业务协议及网络测试 | 执行 | 执行 | 免跑 |
| 更新、安装保护、共享传输层、构建、签名、变体、新增、删除、改名、未识别文件或主干推送 | 执行 | 执行 | 执行 |

即使文件位于界面目录，涉及安装前状态的 `Common.kt`、`Settings.kt` 仍执行三组。两版与三版都用到 `Transport.kt` 中的连接构造器，因此也保留三组。对清单内 Kotlin 文件额外检查两端内容，直接调用登录或业务请求时至少加跑两版与 HTTPS。使用业务与更新共用的 `FitApplication.https()` 或出现更新引用时执行三组。移除这些调用也按相同范围验证。人工审阅仍要核实实际依赖。新增减免路径时同步补充分流测试。遇到不明差异按全量处理。

## Android 原生客户端

[原生工程说明](../../android-native/README.md)列出 SDK、Wrapper、隔离服务和设备测试命令。CI 并行检查客户端、两版升级与 HTTPS 互通、三版同签与包名切换。各组单独准备 Gradle 依赖，演练不共享临时文件。三版演练先构建隔离 HTTPS 包，再在同一目录切回原标识，验证没有残留。原有 Android 任务汇总三组结果。模拟器联调和小米真机验收按 [RFC 0004](../rfc/0004-android-native.md) 第 8 节分别记录。

Debug 单测由客户端任务执行。两版任务先校验发布工具，再构建两版演练包。首包的构建和单测会解析 `updateTest` 依赖，供后续离线 HTTPS 检查使用。三版任务从首包起离线，仍先执行 Release 单测和打包准备依赖。

GitHub 托管运行器上的 [HTTPS 配置检查](../../scripts/native-release/https/gradle.mjs)和[三版演练](../../scripts/native-release/repair/drill.mjs)各自在任务内[复用 Gradle 进程](../../scripts/native-release/ci-gradle.mjs)。每次调用仍独立配置、离线运行并禁用构建缓存和配置缓存。进程登记目录位于各自任务的临时目录，空闲两分钟后退出。本地运行这两份脚本仍使用 `--no-daemon`。

三版任务复用的进程需要依次加载 Android、Kotlin 和 Lint 的类。仅这个进程提高 JVM 元空间上限，避免构建之间因空间不足重启。堆上限不变。排查时在任务日志中核对 `Starting a Gradle Daemon` 和 `JVM Metaspace`，并确认六次组包和两次客户端验证都已执行。

## 后端

在 [backend](../../backend/) 使用 JDK 21 和 Maven。运行单元测试无需启动数据库或 Docker。

```bash
mvn -B -ntp test
```

[测试源码](../../backend/src/test/java/)包含业务服务、存储策略和鉴权逻辑等测试。单元测试类以 `Test` 结尾。确认 Maven 输出构建成功，同时检查失败、错误与跳过项。

[构建配置](../../backend/pom.xml)另有 Failsafe 与 Testcontainers 支持。接口和服务集成测试按约定以 `IT` 结尾，使用容器时需要 Docker。

```bash
mvn -B -ntp verify
```

例如 [LogCenterIT](../../backend/src/test/java/com/example/fitapp/diagnostics/LogCenterIT.java)、[TrafficIT](../../backend/src/test/java/com/example/fitapp/insights/TrafficIT.java) 和 [NativeUpdateIT](../../backend/src/test/java/com/example/fitapp/diagnostics/NativeUpdateIT.java)。查看 Failsafe 报告中的实际执行数和跳过项，按用例范围判断数据库、迁移与 HTTP 契约覆盖情况。

## 用户前端

在 [frontend](../../frontend/) 使用与 CI 一致的 Node.js 22 环境。命令定义见[工程脚本](../../frontend/package.json)。

```bash
npm ci
npm run typecheck
npm run test:photo
npm run build:h5
```

[照片上传用例](../../frontend/photo-upload.test.mjs)使用 Node 内置测试运行器，覆盖餐照和日记上传策略的部分纯逻辑。检查测试结果、类型检查和 H5 构建各自的退出状态。通用计算逻辑与组件覆盖见[前端测试待办](../todo/2026-10-16-TODO-前端测试体系.md)。

## 管理端

[TrafficTest](../../backend/src/test/java/com/example/fitapp/insights/TrafficTest.java) 覆盖对端信任、地址规范化、离线地区、时间边界和来源限额。在 backend 用 `mvn verify -Dit.test=TrafficIT` 启动一次性 MySQL 测试浏览、心跳、空表首查与回访留存、权限和封禁，黑名单查询覆盖省略时段的情况。[备份恢复回归](../../scripts/test-log-mysql.sh) 核对事件表为空且黑名单保留。

手动验收时同一浏览器从登录页进入首页，核对两次浏览、一个访客，心跳不增加浏览量。管理端切换 7 天与 30 天，核对新增、活跃、功能保存和接口性能。以不同测试出口执行查询、封禁、解封并检查审计记录。注销后复查关联事件清除且其他账号不变。

在 [admin](../../admin/) 按[管理端脚本](../../admin/package.json)安装依赖、验证类型并构建。[趋势图测试](../../admin/analytics.test.mjs)区分采集前、采集首日与真实零值，并检查纵轴覆盖峰值且刻度为整数。

```bash
npm ci
npm run typecheck
npm test
npm run build
```

在电脑浏览器打开登录页，确认花朵、草叶和芒穗随风摆动。鼠标划过草甸时，附近花草弯曲后回弹，光点跟随，表单位置不动。开启「减少动态效果」后背景保持静止。用键盘输入账号、密码，按回车登录。

核对概览趋势与同一天的明细，用方向键逐日移动。勾选预置项后核对数量、取消选择和换页清空，打开上下架确认框后取消。窄窗口检查导航抽屉、表格横向滚动和日志日期选择。清理预览与删除只在隔离环境验证。

## 技术日志

第二阶段在 `backend` 执行 `mvn verify`，使用 Docker 启动一次性 MySQL，运行 [LogCenterIT](../../backend/src/test/java/com/example/fitapp/diagnostics/LogCenterIT.java) 和 [LogCenterTest](../../backend/src/test/java/com/example/fitapp/diagnostics/LogCenterTest.java)。另在仓库根执行 `bash scripts/test-log-mysql.sh`，验证巡检保留跨 UTC 日界和旧到期数据、转储失败、恢复结构和业务关联。生产启用前须独立核验实际副本。见[第二阶段验收归档](../todo/archive/2026-12-14-TODO-日志中心验收.md)。

[数据空间单测](../../backend/src/test/java/com/example/fitapp/insights/TrafficTest.java)验证目录占用、文件替换、归档边界和按日期分批的顺序。[隔离库测试](../../backend/src/test/java/com/example/fitapp/insights/TrafficIT.java)在业务迁移后另外加载日志迁移，覆盖权限、凭证重放、跨管理员、截止日期、无效日期和 JSON、预览后新增项、空组约束及性能排行排除数据空间接口。只在专用测试库运行。

[索引测试](../../backend/src/test/java/com/example/fitapp/diagnostics/LogIndexTest.java)覆盖人工暂停、过期队列与迟到巡检。[容量测试](../../backend/src/test/java/com/example/fitapp/insights/VolumeTest.java)覆盖跨日与重启、30 天窗口及低空间保护。用模拟数据检查 10、5、2、1 GiB 边界和告警恢复，禁止填满实际磁盘。

专用账号切换前跑 `bash scripts/test-log-deploy.sh` 和 `bash scripts/test-log-mysql.sh`。后者先用示例环境渲染生产编排，再在无外网的一次性 MySQL 中验证缺库、首次创建、拒绝覆盖、错密、同名账号、额外授权和相似库名隔离。测试凭据不接触生产。`LogCenterIT` 收回测试镜像的默认授权，按[库级清单](../../backend/src/test/resources/fit-service.sql)运行两套 Flyway 和索引读写。修改授权时同步核对[宿主脚本](../../scripts/server-app-db.sh)与该清单。

时间点恢复仅在隔离实例使用合成数据。记录空表、插入组、写入过期明细和改为未过期明细后的四个位置，分别重放到结构相同的空库。按[恢复手册](../../deploy/README.md#从备份恢复)核对事件数与组数，预期依次为 (0,0)、(0,1)、(1,1)、(1,1)。仅首种满足空表条件。转储测试在恢复库用事务模拟同样的行状态，回滚后不留样本。

在仓库根目录执行 `node --experimental-strip-types --test frontend/diagnostics.test.mjs` 和 `python3 -B scripts/test-server-logs.py`。句柄测试需要 Linux 的 /proc。CI 使用无网络的 Python 容器运行，避免依赖宿主进程权限。另运行 `bash scripts/test-log-deploy.sh`，用模拟 Docker、cron 和真实文件锁核对独立 Python 的选择、无效运行时阻止调度安装、镜像标记、单端留用、回退开关、版本记录、代理匹配、锁释放及超时分类。部署回归还通过真实的 `gzip` 和模拟的 `mysqldump` 检查备份脚本缺失、权限异常、未交付文件、部分导出失败及空导出。失败时断言没有拉取和重建，版本及历史记录不变。成功时核对备份、拉取、重建的顺序。模拟 SSH 退出码 0、3、1 和 255，核对恢复演练摘要、警告和退出码。

后端 `StreamTrackingTest` 通过 Spring MVC 的资源响应验证图片传输中断。覆盖完整传输、直接及包装后的服务端读取错误、已确认的客户端断开和无法确认原因的异步中断，核对已提交的响应内容、状态和唯一终态。可在 `backend` 下运行 `mvn -Dtest=StreamTrackingTest test`。

[清理和查询测试](../../scripts/test-server-logs.py)还模拟恢复后账号编号和操作编号同时复用，核对隔离目录不可查询、两天的文件按各自写入日到期。[部署测试](../../scripts/test-log-deploy.sh)用模拟的 rsync 和 ossutil 检查默认备份来源，避免纳入技术日志。

[CI 的双层代理检查](../../scripts/ci-log-proxy.sh)在现有文档检查任务中执行。PR 比较目标提交与检出的合并结果，主干推送比较推送前后的提交。宿主站点样例、前端 Nginx 配置、探针、检查脚本或 [CI 工作流](../../.github/workflows/ci.yml)任一发生变化时，先拉取 Python 和 Nginx 镜像，再运行探针。无法判断差异时也运行。镜像拉取或探针失败会使任务失败。

要单独复测双层代理，在已缓存 `python:3.12-slim` 和 `nginx:1.30-alpine` 的本机 Docker 环境运行 [`python3 -B scripts/test-log-proxy.py`](../../scripts/test-log-proxy.py)。脚本使用三个共享回环的断网容器，不发布端口。测试会缩小两层请求体限额及超时，用模拟后端产生 502 和 504，并用对照站点验证容器输出和 syslog 接收正常。该测试不读取宿主站点配置。

其中 12 次请求专测原生更新。清单和 APK 下载都要检查两层各自产生的 502、504，核对 JSON、禁止缓存和禁止嗅探响应头。另查上游 429 的 `Retry-After`、上游 502 和 504 的原始正文，以及 APK 断流后收到的字节。对照站点以外的请求标记不得进入日志。

后端 `StartupDiagnosticsTest` 在独立 JVM 中触发两种启动故障，检查安全原因码、失败退出和合成标记排除。部署前按 [RFC 0002 第 7 节](../rfc/0002-logging.md) 分别记录容器、双层代理、真实浏览器、Android WebView 和资源对照测试的结果。

本次日志首期发布采用 MuMu 模拟器中独立 APK 的 Android WebView 测试结果，实体手机差异留待日常使用观察。A7 采用 Docker 限额下的三轮开关对照，保留原性能预算。同规格整机未实测，启用后继续观察内存和磁盘竞争。详见[验收记录](../todo/archive/2026-12-13-TODO-日志首期验收.md)。

在隔离 MySQL 演练备份后增表和改列，恢复仍须通过。缺表、同表改列、混入访问明细和重复摘要均须失败。发布模式还须拒绝缺少摘要或无法确定本次备份的情况。

## 文档检查脚本

在仓库根目录使用与 CI 一致的 Node.js 22 环境运行以下命令。完整的文档与静态检查见[持续集成工作流](../../.github/workflows/ci.yml)。

```bash
node --test scripts/ai/check-docs.test.mjs
node --test scripts/ai/workflow.test.mjs scripts/ai/release.test.mjs
node scripts/ai/check-docs.mjs
bash scripts/check-todo-archive.sh
```

[回归测试](../../scripts/ai/check-docs.test.mjs)使用临时 Git 仓库，覆盖[文件大小与措辞边界](../ai-workflow/README.md#入口与规则的检查范围)、断链、新增密钥及[待办登记](../todo/README.md#提交前检查)。成功与失败用例均核对文件和 Git 状态。工作区与暂存区内容不同时，可额外运行 `node scripts/ai/check-docs.mjs --staged` 检查暂存版本。待办检查始终读取工作区。

[工作流脚本测试](../../scripts/ai/workflow.test.mjs)使用临时 Git 仓库和模拟的 GitHub 返回值，检查影响范围、验证顺序、复用失效、提交限制和远端任务判定。实际运行方法见[工作流脚本手册](../ai-workflow/handbook/local-pr.md)。

[发布回归](../../scripts/ai/release.test.mjs)在临时 Git 仓库和本机裸仓库间推送测试提交和标签，模拟主线推送中断、恢复和重复执行。远端任务和生产探测使用模拟结果。日志用例覆盖具名步骤和 `UNKNOWN STEP`，验证部署与演练属于同一任务，拒绝错版本、跨步骤拼接、重复和缺失的证据。Linux 下运行 `bash scripts/test-log-deploy.sh`，验证宽松的默认权限下临时备份和正式文件均为 `0600`。上线前另按[发布手册](../ai-workflow/handbook/release.md)核实真实环境。

## 已知盲区

- 构建成功不能证明类型检查通过。两个前端工程均未接入组件测试和 lint，关键交互、布局与真机表现需要单独验收。
- 单元测试和模拟对象无法验证真实 SQL、数据库事务或完整请求链路。[注解 SQL 检查](../../scripts/check-mapper-sql.sh)只核对 HTML 实体与脚本标签的特定组合。
- 当前工作流未提供覆盖所有业务流程的浏览器端到端验证。环境依赖、偶发时序问题及部署恢复需按实际风险另行确认。
- [文档检查器](../../scripts/ai/check-docs.mjs)扫描新增密钥。仓库工作流未声明自动扫描新增依赖漏洞，外部服务配置需另行核实。

### 客户端上报、审计与邮件

后端 `mvn verify` 覆盖受控输入、密钥轮换、授权标记、迁移、去重、审计回滚和注销清理。`frontend` 的 `npm run test:photo` 验证退出、换号、敏感操作和静默失败。Linux 上运行 `python3 -B scripts/test-alerts.py`，模拟宿主采样、冷却、恢复、证书校验配置和撤销授权。`bash scripts/test-log-deploy.sh` 验证调度和备份失败，`bash scripts/test-log-mysql.sh` 验证三表清理及恢复。启用前按 [B2–B5、B10、B11](../rfc/0002-logging.md) 补做跨端、双层代理、故障与隔离邮件实测，禁止向真实邮箱发送测试数据。

## 原生更新专项

安装控制器的 24 项回归随原生单测运行。只复验这一组时，在 `android-native/` 执行以下命令。

```bash
./gradlew :app:testDebugUnitTest --tests 'com.fitapp.nativeapp.update.InstallGuard*Test'
```

- [迟到结果与在途回执](../../android-native/app/src/test/java/com/fitapp/nativeapp/update/InstallGuardTimeoutTest.kt)共 5 项。按虚拟时钟在 3 秒时取消查询，3.25 秒时返回实装包信息，核对迟到冲突、记录替换、失败和补传去重。
- [查询故障与会话消失](../../android-native/app/src/test/java/com/fitapp/nativeapp/update/InstallGuardEvidenceTest.kt)共 19 项。首次空闲、可靠收尾、准备中有号和无号、正在提交、已展示确认、记录冲突、空记录和截断记录各测一次查询抛错和一次超时。核对写入保护、超时后不重叠查询、恢复采样遇错重计和训练补传次数。另测成功放弃后，列表仍有会话而按号读取时已消失，必须等待可靠清空才写回空闲。

[共用测试装置](../../android-native/app/src/test/java/com/fitapp/nativeapp/update/InstallGuardFixture.kt)使用实际控制器、记录编解码器和放弃训练补传逻辑。设备接口、网络回执和时钟由测试控制。真实系统调用、原子写入、进程中断和厂商行为仍须单独验收。

### 系统确认后的首次启动

在 API 29 演练模拟器上，先记录升级前的应用 UID 和本次系统确认页对应的会话号。确认后按[只读核对步骤](../../scripts/native-release/device/README.md#等待应用内更新完成api-29)等同一会话明确成功，核实实装包后才打开应用。记录前台进程、安装记录和冷启动后的草稿。

按 [R51-01](https://github.com/hhh666hhh666/fit-app/pull/51#issuecomment-8279064877) 保留[两次独立对照](https://github.com/hhh666hhh666/fit-app/pull/51)。使用相同的两版演练包，每组使用全新模拟器。在活动会话期间一读到新版和摘要就打开，系统随后以 `pkg removed` 结束进程。等原会话明确成功后再打开，约 10 秒后进程号未变，仍在前台。两组各测一次。过早启动只用于单独复现，不能据此判断厂商真机会有相同表现。

### 三版同签修复演练

在仓库根目录执行 `node scripts/native-release/repair/drill.mjs --build`。CI 用同一命令检查本轮签后 APK 与 Kotlin 客户端的互通，核对正常组和异常组的迁移、重启回读与后继版接受结果。前提、成功提示和设备验收边界见[三版演练说明](../../scripts/native-release/repair/README.md#kotlin-客户端互通)。

[隔离 HTTPS 测试](../../scripts/native-release/https/README.md)将证书和实际 APK 的核对与独立回环服务测试分开记录。前者在新三版入口追加 `--https`，后者通过 `node scripts/native-release/https/network.mjs` 运行两套客户端并核对服务端计数。均不改系统信任。

[R9 共存回归](../rfc/0009-repair-application-id.md)在同一工作树先构建普通两版，再构建带 `--https` 的三版，最后不带该参数重建三版。核对每个签后包的实际标识、展示名、权限和资产。旧标识可使用同一回环源，仍须双向拒绝错误标识的清单和计划。R9 在策略资产、轮次和摘要全部缺失时也须在联网前停止。实装共存单独验收。

后端 CI 在断网容器中另跑[合成终端与双层代理](../../scripts/native-release/host/README.md)。使用独立数据库和回环入口，核对训练保存、补传去重、在途连接关闭、岗位错接、逐实例与负载路径、非空文件摘要和重启撤权。该测试使用合成包，不能签收设备实装。

### 其他验收

使用[隔离演练入口](../../scripts/native-release/README.md)，同时验证客户端和后端对同一组签名向量的判定。用 `mvn -B -ntp -Dit.test=NativeUpdateIT verify` 在后端运行一次性数据库集成测试，另跑[迁移、权限和备份演练](../../scripts/native-release/db/README.md)。后端 CI 还执行[回执与同步故障注入](../../scripts/test-backup-receipts.sh)，覆盖查询报错、路径别名、回执撤回和归还失败、批量暂存后撤销、传输中断及原件隔离。在目录初检后插入同库和跨库复验，检查未决时不删旧件、不启动下一份上传，核清后可恢复轮换。另测网络等待时撤权，以及新回执发布失败后下一轮仍能保留并同步两份有效备份。原生工程分别执行 Debug、QA、Release 和 updateTest 单测，构建 Debug 设备测试、未签 Release 和两版演练包。用[可控安装器替身](../../android-native/app/src/test/java/com/fitapp/nativeapp/update/InstallSubmissionTest.kt)验证取消与提交的先后。记录 Lint 时区分构建类型、运行环境、报告时间、PR 提交与实际检出提交，保留分类计数，提交前的本地报告单独注明。先测[模拟器异签与同签覆盖](../../scripts/native-release/device/README.md)，再单独验证应用内安装来源授权、取消、回调中断、会话保护与业务数据。命令行覆盖不能替代系统确认流程。验收按 [RFC 0005 第 8、9 节](../rfc/0005-native-updates.md)逐项登记，缺少真机、独立生产控制或恢复证据时保持正式分发关闭。
