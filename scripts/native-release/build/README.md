# 三版隔离构建与验包

仅用于 [RFC 0007 §5.1](../../../docs/rfc/0007-repair-drill.md) 的 `updateTest` 演练。沿用[独立构建步骤](../README.md#独立构建配方)的受信 Linux 宿主、审核过的主线快照、断网容器和一次性任务目录。普通两版演练沿用原命令和配方，省略 `repair`、`repairPlan` 及两个修复相关 Gradle 参数。

## 普通配方范围

普通来源回执的 `recipeSha256` 仅允许[固定隔离命令](./recipe.mjs)的摘要，或同一受信工具目录内[原两版脚本](../drill.mjs)原始文件的 SHA-256。未安装该脚本时仅允许固定隔离命令。独立构建器仍只执行固定命令，不执行本地脚本。

收集、普通签包申请、签包、账本重读、续期、暂存和归档复验都会核对配方。来源和候选签名有效也不能混用三版配方。复核本地两版演练时需保留受信脚本原件，文件版本或换行变化都会改变摘要。遇到不符先封存，再核对工具安装和原始记录，禁止从候选目录补装脚本或自行添加允许值。

受控任务均须完整验包。若旧普通任务没有登记 `tools`，仅使用受信宿主进程启动时的 `JAVA_HOME` 和 `ANDROID_HOME/build-tools/34.0.0`，核对 JDK 21 的 `release` 及构建工具的 `source.properties`。工具目录须为无链接的绝对路径，独立于源码、依赖与任务目录。应由宿主保管人核对安装与启动环境，不允许候选方选择。仅原两版本地脚本的精确摘要可省略 `trust` 与 `tools`，仍用宿主 JDK 检查 DEX 和专用资产，签名端再按独立登记完整复核。

## 审核任务

先核实独立登记的轮次、角色、同一源提交、APK 证书与两代清单公钥。B 另按[计划校验器](../repair/plan.mjs)独立核实 A、X 和冻结计划。把以下字段加入[任务计划](./isolate.test.mjs)。

| 字段 | 要求 |
|---|---|
| `repair.roundId` | 本轮唯一编号，32 位小写十六进制 |
| `repair.role` | A 为版本码 2、代次 1。B 为版本码 3、代次 2。C 为版本码 4、代次 2 |
| `repair.planSha256` | B 填计划原始字节的 SHA-256 小写十六进制。A、C 显式填 `null` |
| `repairPlan` | 仅 B 提供独立的绝对文件路径，禁止链接。计划为 1 至 16384 字节的 UTF-8 原件 |
| `tools.javaHome`、`tools.buildTools` | 宿主机受控 JDK 21 和 Android Build Tools 34.0.0 绝对目录，与源码、依赖、任务目录分离 |

原三版 `repair` 对象只接受表中的三个子字段，保留普通演练标识。隔离 HTTPS 三版的两代信任均须使用 R9 标识。只有[新隔离 HTTPS 模式](../https/README.md)必须同时增加 `repair.httpsSha256` 和顶层 `isolatedHttps`。前者为独立登记的 64 位小写十六进制摘要，后者为受控描述的绝对文件路径。禁止在任务顶层、`trust` 或 `tools` 填入原始 `httpsPolicy`、摘要或 `updateTestHttps` 系列 Gradle 参数。受审源码快照必须包含 `scripts/native-release/https/Certificates.java`，受信构建器与验包器也须独立安装同版验证工具。程序以独立登记为准，禁止从候选包或请求自报信息推断角色、计划摘要或工具路径。签名端和控制端的受信安装须同时包含[配方](./recipe.mjs)、[验包器与探针](../sign/apk.mjs)及其依赖。

1. 在受控安装目录运行 `node build/isolate.mjs <任务文件>`。复核输出的 `recipeSha256`，填回任务文件，再次运行并独立核对整个任务的 `sha256`。预览不会启动构建，不能代替岗位审批。专用配方按固定字段顺序绑定命令原文、角色、轮次、计划摘要或空值、来源任务、受审源码与构建环境、版本、说明、目标及岗位公钥。输出 APK 的摘要、大小和收集时间由收集器补录，保持 v1 回执字段集。
2. 按独立构建步骤执行已批准任务。专用任务只运行 `testUpdateTestUnitTest` 和 `assembleUpdateTest`，另由完整 CI 复核普通变体。容器只读挂载 B 的计划副本到 `/repair-plan.json`。构建器传 `-PupdateTestRepairRole=B` 和 `-PupdateTestRepairPlan=/repair-plan.json`。A、C 的修复参数只传各自角色。新隔离 HTTPS 模式下，三版另将描述只读挂载到 `/isolated-https.json`，传入 `-PupdateTestHttps=/isolated-https.json`、`-PupdateTestHttpsSha256` 和 `-PupdateTestHttpsRound`。直接运行 Gradle 只能验证构建行为，缺少冻结输入、授权和收集证明。
3. 容器退出后，收集器先冻结单一 APK，再核对身份、说明、信任配置和 DEX 中的 `UPDATE_REPAIR_ROLE`、`UPDATE_REPAIR_SHA256`，检查唯一的 `assets/repair-plan.json` 与登记摘要及 A 的源码提交相符。A、C 和普通包禁止携带该资产，摘要常量为空。普通旧包允许两项修复常量同时缺失。
4. 签名端和控制端分别以本地登记的 `repair`、对应代次的 `trust` 与已验签来源回执重算 `repairRecipeDigest(receipt, trust, repair)`。向 `verifyUnsigned` 或 `verifyApk` 传入相同的第五个参数 `repair`。任一阶段失败即封存任务，禁止移交、重签或复用原任务号。

## 本地验证

按[签名测试说明](../sign/README.md#验证)设置两项工具路径，在仓库根目录运行 `node --test scripts/native-release/build/*.test.mjs`。检查汇总中跳过项为零。测试使用一次性公钥和不可运行的合成 APK，覆盖只读挂载参数、来源和配方交换、重复资产、摘要与 DEX 不一致及旧模式回归。真实 Linux 容器隔离、调用链审阅和设备启动仍需单独验收。
