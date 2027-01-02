# 隔离演练的密钥保管与离线签名

**仅用于隔离演练。** 普通 CLI 和无描述三版使用 `com.fitapp.nativeapp.updateTest`。带[隔离 HTTPS 描述](../https/README.md)的三版只允许独立登记的 R9 标识。签包前按实际清单核对目标和展示名，R9 还须排除启动组件覆盖。 工具拒绝正式包名、正式源、任意公网源和未核准公钥。签包后仍须在隔离分发端暂存、验收并另获放行批准。正式制钥、生产凭据与设备安装均不在这些命令的范围内。边界见 [RFC 0005 第 4–6 节](../../../docs/rfc/0005-native-updates.md)。

## 准备

1. 独立核对签名工具版本及摘要，把下列清单中的文件按相对路径安装到离线端受控只读位置。普通和专用签包使用同一套文件。仅使用核准的 Node 24、JDK 21、Android Build Tools 34.0.0。禁止从候选源码、构建缓存或待签目录执行程序。
2. 通过操作系统隔离网络、专用账号和加密卷。密钥、签包配置、私有账本、交接目录均使用仓库外的绝对路径，父目录须已存在，禁用软链接和共享写权限。命令不会自动断网或加密文件系统。Windows 须另外核对目录访问控制和持久化能力，Node 在 Windows 无法同步父目录。
3. 下列命令写出参数顺序，`<…>` 是占位符，命令前加 `node /受控安装目录/sign/cli.mjs`。需解锁时，由独立密码管理器经受限匿名管道给标准输入写入口令，每行以 LF 或 CRLF 结尾。每把钥单独随机生成 32 字节并转成十六进制，工具接受 20–128 个不含空格的可打印 ASCII 字符。禁止将口令写入命令参数、环境、脚本、文件、日志或终端。所有输出文件和新目录均禁止覆盖。

离线安装清单以 `scripts/native-release/` 为根目录。即使只运行普通命令，也要安装[演练登记校验器](../repair/registration.mjs)和[连接策略校验器](../https/policy.mjs)。

```text
sign/apk.mjs
sign/cli.mjs
sign/io.mjs
sign/json.mjs
sign/keys.mjs
sign/offline.mjs
sign/Probe.java
sign/protocol.mjs
sign/repair-ledger.mjs
build/recipe.mjs
repair/plan.mjs
repair/registration.mjs
https/policy.mjs
https/Certificates.java
```

普通签包及续期须符合[普通配方范围](../build/README.md#普通配方范围)。本地两版脚本 `drill.mjs` 为可选文件，重读相关演练账本时须能独立核对原脚本摘要。

## 制钥和恢复

`<tools.json>` 仅含 `javaHome` 与 `buildTools` 两个受信工具的绝对目录。每个保管岗位只持有本岗位的私钥。每条命令输入该钥的一行口令。

```text
init apk <新目录> <tools.json>
init manifest <新目录>
init reserve <新目录>
init receipt <新目录>
init approval <新目录>
```

| 用途 | 保管与公开核对项 |
|---|---|
| `apk` | 离线签名端。`android.p12` 为 RSA 3072 位 PKCS#12，别名 `fit-native-update-test`。登记证书 DER 的 SHA-256、实际起止日期及提前一年的预警日 |
| `manifest`、`reserve` | 主、备清单钥分别生成。备用私钥平时离线。APK 内须同时固定两把验证公钥 |
| `receipt` | 外部来源收集端独占。禁止交给构建器 |
| `approval` | 签包批准、放行、受众调整和恢复分别在独立审批端创建不同目录与密钥，公钥分别登记 |

除 APK 外私钥均为加密 PKCS#8 P-256。独立核对每个 `public.json` 的 `pin`。APK 使用 64 位小写十六进制指纹，其余为 `keyId:标准Base64编码的SPKI`。备份时带上该目录的公开记录。恢复必须另取独立登记的 `pin`，禁止仅凭备份自己的记录确认身份。

```text
backup <用途> <工作目录> <离线新目录> <异地新目录> <pin> [<tools.json>]
restore <用途> <离线目录> <第一恢复新目录> <pin> [<tools.json>]
restore <用途> <异地目录> <第二恢复新目录> <pin> [<tools.json>]
challenge <用途> <恢复目录> <pin> [<tools.json>]
```

`tools.json` 仅 `apk` 必填。备份与恢复逐份执行源端和目标端的固定挑战签验。保管人须分别断开工作介质、模拟口令库不可用，确认两套恢复路径独立。记录日期、角色、工具版本、指纹、各次结果、账本位置和临时副本处置。任一失败即停签，保留现场核查，禁止用新钥替换。每半年、换机或换保管人后重做。私钥无法恢复或泄露时按 RFC 第 4.3 节停发处置。

## 一次签发

签名端的受信 `config.json` 含以下字段。配置由维护者在签名端固定，禁止随候选传入。签名端只接收已冻结的普通文件。

| 字段 | 内容 |
|---|---|
| `tools` | 与上文 `tools.json` 相同的对象 |
| `ledger`、`apkDir`、`manifestDir`、`reserveDir` | 账本和相应密钥绝对目录，续期可不挂载 APK 私钥 |
| `trust.applicationId`、`trust.apiOrigin` | 仅演练标识。源为 `https://updates.test.invalid` 或使用 1024–65535 端口的 HTTPS 回环地址 `127.0.0.1`、模拟器隔离地址 `10.0.2.2` |
| `trust.trustEpoch`、`trust.signerSha256` | 当前信任代次正整数、核对过的 APK 证书指纹 |
| `trust.manifestKeys` | 已登记的主、备清单公钥两个字符串组成的数组，顺序与包内相同 |
| `trust.receiptKey`、`trust.signingApprovalKey` | 收集器、独立签包批准公钥。可另填 `trust.approvalKey` 交叉检查放行钥未复用 |

1. 初次演练运行 `init-ledger <config.json>`。该命令只创建新账本。已有账本损坏、丢失、指纹变动或发现 `.signing` 锁时停止，先独立核查归档、远端收据与最高已占用版本，禁止自动重建或清锁。
2. 运行 `request <config.json> <receipt.json> <新序号> manifest <request.json>`。签名端复核来源，给出签包申请和文件摘要，不解锁。确认主线、完整提交、版本、环境、任务号和审批范围，结合独立留存的收集记录核对原件。
3. 在独立审批端核对原始申请、回执和实际授权后执行 `approve <签包审批钥目录> <request.json> <复核过的申请摘要> <approval.json>`，输入审批钥口令。有效期从申请签发起最多十分钟。批准仅适用于该次任务和回执。
4. 回到签名端，执行 `sign <config.json> <receipt.json> <approval.json> manifest <未签APK>`。按顺序输入清单钥和 APK 钥两行口令。工具核验 Android 清单、签名状态、DEX 构建常量、信任配置与包内说明，对齐后签名，再核对 v2、唯一证书和成品。此检查不能取代源码与依赖审阅。
5. 只在成功返回后，向校验器交接该次输出目录中 `app.apk`、`manifest.json`、`receipt.json`、`candidate.json` 四件原件。绑定记录将来源任务和清单的原始字节摘要关联。独立加密归档成品、账本和批准原件，锁定签名端。签后未通过验收的成品须在控制端登记拒发。

`inspect <config.json>` 只读查看序号、摘要、状态和 30 天、7 天续期提醒。`reserved` 表示已占用但结果不确定，禁止重签。单写锁在签名前持久预留任务和版本，异常中断先向分发端核对。网络超时只能先查收据。

更新有效期或换用备用清单钥时，先独立核实最近一次签发的成品仍为线上现行且未被拒发或撤下。使用 `renew-request <config.json> <原receipt.json> <更高序号> reserve <request.json>`，经相同独立审批后运行 `renew <config.json> <原receipt.json> <approval.json> reserve`。只输入备用钥口令。原钥续期将两处 `reserve` 换成 `manifest`。工具从账本复验已签原件，沿用同一 APK、版本、说明和来源。分发端另核对现行指针。

## 三版修复演练

[RFC 0007 第 4 节](../../../docs/rfc/0007-repair-drill.md)的专用模式仅供新一轮隔离演练。由[协调端](../repair/coordinator.mjs)核实本轮外部登记和两端前态，调用[专用账本](repair-ledger.mjs)和 [`signRepairBuild`](offline.mjs)。独立安装、核对协调端及其依赖。普通 `cli.mjs` 沿用 `schema=1`，不能操作专用目录。禁止导入旧记录、更换账本目录、续期或使用备用钥签发这三版。

1. 从 A 开始在新目录建立账本。普通三版使用 `ledger.json`（`schema=2`），[隔离 HTTPS 三版](../https/README.md)使用 `ledger-https.json`（`schema=3`）。两种账本禁止混用。按本轮独立配置核对来源提交、配方、两把清单公钥及各岗位公钥。A、B、C 依次占用版本码 2、3、4 和发布序号 20、21、22。三版共用一个 APK 证书，只能用当代第一把清单钥。第二把旧钥生成的故障清单不进入账本。
2. 撤下 A 后，协调端在两端分别冻结。签名端在 `.signing` 锁内复验 A，写入冻结状态。换代前和替换账本前各核对一次交接批准。承接后保存第二代配置、交接与计划摘要及冻结账本摘要，旧记录保持原样。两端各自登记对账完成后，仍须满足协调端各项放行条件。
3. 只有 B 使用登记的计划。签包前验未签包，先持久化 `reserved` 再签名。签后复验成品、清单和候选绑定，回读落盘结果后才可交接四件原件。签包批准原文保留在私有账本内。每次重读按各代固定配置、当时的操作时点逐条核验归档、批准及版本顺序。历史通过不延长当前有效期。
4. 发现残留锁、未知文件、未核清预留、缺少独立登记或回执不符时停止。由独立保管方按 RFC 第 4.3 节核对外部意图、两侧实际原文和原件索引。保留所有已占号码，禁止按本地摘要重设外部检查点、重签或自动清锁。

## 验证

在仓库根目录运行 `node --test scripts/native-release/sign/*.test.mjs`。同时设置 `NATIVE_TEST_JAVA_HOME` 和 `NATIVE_TEST_BUILD_TOOLS` 为 JDK 与 Android 构建工具目录可启用完整测试，需要同 SDK 中的 Android 34 平台。测试仅在临时目录创建一次性密钥和不可运行的合成 APK，覆盖两份备份恢复、证书不符、来源替换、预签包、重放和换钥续期。

[三版账本测试](repair-ledger.test.mjs)用临时外部记录和批准回调模拟交接，启用构建工具后验证同证书跨代签验、原件替换、签名端失去独占和占号中断。测试不证明岗位独立、物理断电持久性或设备迁移成功。

恢复测试先验证第一份副本，再将其中的密钥文件截断为零字节。登记值不符或密钥文件为空时，恢复必须失败且不创建目标目录。第二份完整副本仍须通过挑战。

目标目录已存在时，分别用原副本和同用途的另一份有效材料尝试恢复。每次都应返回 `EEXIST`，目录中的文件清单、公开记录和密钥文件均须保持不变。最后用原口令和原登记值重新验证挑战。测试覆盖主备清单、来源回执、批准和 APK 签名。真实介质独立性、机器隔离及设备覆盖升级仍需另验。
