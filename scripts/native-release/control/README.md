# 隔离通道管理

这里的命令只用于 [RFC 0005 第 6 节](../../../docs/rfc/0005-native-updates.md#6-私有分发与数据契约) 的隔离演练。仅接收 `com.fitapp.nativeapp.updateTest` 和[隔离源](../sign/protocol.mjs)。不得接入生产、真实邀请或个人设备。执行环境须使用受信的独立工具副本、可信 UTC 时钟、Node.js 24 和支持文件锁、同卷原子替换、目录同步的本地文件系统。Windows 可测逻辑，无法用 Node.js 验证目录同步与断电持久性。

## 受控配置

在仓库外受限目录准备 UTF-8 JSON。以下占位符须替换为本轮测试值。所有目录和输入文件用绝对路径。初始化时 `root` 不得存在。只挂载 `root/public` 到业务容器，设为只读。Linux 下使用校验器的专用组授予读取文件和穿越目录的权限，业务进程不能列目录，也不能访问父目录。校验器执行时不加载候选文件中的工具和密钥。

```json
{
  "root": "<通道目录>",
  "environment": "isolated",
  "trust": {
    "applicationId": "com.fitapp.nativeapp.updateTest",
    "apiOrigin": "https://updates.test.invalid",
    "trustEpoch": 1,
    "signerSha256": "<测试证书的 64 位小写十六进制摘要>",
    "manifestKeys": ["<主钥编号>:<SPKI 的 Base64>", "<备用钥编号>:<SPKI 的 Base64>"],
    "receiptKey": "<来源钥编号>:<SPKI 的 Base64>",
    "signingApprovalKey": "<签包批准钥编号>:<SPKI 的 Base64>",
    "approvalKey": "<放行钥编号>:<SPKI 的 Base64>"
  },
  "resumeKey": "<恢复钥编号>:<SPKI 的 Base64>",
  "audienceKey": "<受众钥编号>:<SPKI 的 Base64>",
  "tools": { "javaHome": "<受信 JDK>", "buildTools": "<受信 Android Build Tools 目录>" }
}
```

用[签名工具](../sign/keys.mjs)的 `approval` 角色分别生成放行、恢复、受众三把独立测试钥，私钥分开保管，不与签包授权钥混用。校验器只接收公钥。来源与清单公钥、证书、应用标识、编译源和包内配置须一致。

启用前用[准入工具](../db/admission.mjs)验证专用迁移、零行、权限与备份，在 `public/migration.ready` 写入本次认证代次的 32 个小写十六进制字符，不加换行。校验器使用独立只读身份查询邀请。按[数据库角色配置](../db/roles.mjs)核实一次性 MySQL 8.4 实例，设置 `FIT_TEST_DISPOSABLE_NATIVE_DB=true`、`FIT_TEST_DATADIR`、`FIT_AUDIENCE_PASSWORD_FILE` 和 `FIT_MYSQL_PORT`。

此处是本地管理命令。交接方只向独立控制端交付固定文件。不得把 CLI、主机路径、配置选择权或任意命令执行权交给暂存或激活身份。固定主机公钥、强制命令、传输隔离和真实角色边界仍需单独验收。

## 预演和切换

在仓库根目录运行。示例用受限 shell 变量表示外部文件。批准、挑战和收据应留在受控目录，避免写到工作区、流水线或普通日志。命令返回非零时先核对 `inspect`、收据与外部账本，不能自动重签。

```bash
umask 077
control=scripts/native-release/control
node "$control/channel.mjs" init "$config"
node "$control/channel.mjs" inspect "$config"
```

首次为暂停、无包和空受众。独立留存 `instanceId`、`authEpoch`、`generation`、`ledgerSha256`，每次变更后复核。先建立本轮已批准的邀请映射。把有效邀请号写成 JSON 字符串数组，放在 `$grants` 指向的受控文件。准入写操作和通道调整在受控端串行执行，遇到未完成挑战或代次变化须停止并重新核对。

```bash
node "$control/channel.mjs" challenge "$config" audience "$grants" > "$challenge"
```

以下两步用于**每一次**挑战。先在独立审批端核对目标、实例、动作、前任、账本上限、禁用记录摘要、范围与实际候选的验收结果。受众摘要按邀请号原始字节排序并拼接后取 SHA-256。独立批准仅限此次挑战原始文件的 SHA-256，包含实际换行。审批端由受限管道在标准输入提供一行口令，不在命令行、文件示例或日志中写入口令。每次使用新的交接文件。

```bash
node "$control/approve.mjs" "$challenge" "$approvalKeyDir" "$reviewedSha256" > "$approval"
node "$control/channel.mjs" submit "$config" "$approval"
```

挑战从生成起最多有效 600 秒，同时只能有一个。挑战或批准丢失用 `cancel` 作废后重办。表中每个 `challenge` 都要先独立审批再提交，后续步骤以回读为准。

| 命令与动作 | 审批钥 | 前置与效果 |
|---|---|---|
| `challenge "$config" audience "$grants"` | 受众 | 传完整目标集合。扩员验证映射。收窄可在映射已失效时执行，清空后自动暂停。先缩小范围再删映射 |
| `challenge "$config" resume-empty` | 恢复 | 暂停且无指针，有已核实的范围。开放空通道，不恢复归档 |
| `stage "$config" "$bundle"` | 无 | 已开放。移交冻结目录中的 `app.apk`、`manifest.json`、`receipt.json`、`candidate.json` 四个普通文件。签名和摘要验证通过后占用版本及序号 |
| `challenge "$config" activate "$sequence"` | 放行 | 仅最高已占用序号的合格候选。独立验收通过后提交。仅续期或换清单钥允许更高序号引用同一现行成品 |
| `challenge "$config" reject "$sequence"` | 放行 | 拒发未放行候选，摘要永久禁用。涉及当前同一成品须暂停后撤下 |
| `pause "$config"` | 限定停用权限 | 作废挑战并持久暂停。保留指针，移出可读文件，不授予重开能力 |
| `challenge "$config" resume` | 恢复 | 暂停有包。重新验证有效原件与受众后开放相同指针 |
| `challenge "$config" withdraw` | 放行 | 暂停有包。禁用摘要并清空指针。另批 `resume-empty` 后按撤下时最高占用值之上的版本码和序号前向修复 |

正常激活后用获邀和未获邀账号回读两个接口。相同批准文件的重试仅在该次激活仍现行、代次未变且批准与清单都有效时返回原收据。历史结果用 `receipt "$config" "$approvalId"` 查询。出错先暂停，撤下原因和验收证据在独立审批记录中按批准编号保留。

交付人另行核实收件人和授权后，可用 `check-delivery "$config" "$delivery"` 复核现行包。输入仅含 `grantId`、`authEpoch`、外部账本的 `ledgerSha256`、原件的 `sequence`、`manifestSha256`、`apkSha256`。受控端复核当前文件、范围和单个有效映射。返回结果只表示检查时匹配，交付前须重查。此命令不外发文件，也不授权应急交付。

## 故障与恢复

- 通道锁使用本地 SQLite 写事务，进程退出后由系统释放。SQLite 不存通道数据。私有账本快照和不可变文件先落盘，`public/state.json` 原子替换是唯一提交点。公开状态最多 8 MiB，私有快照最多 8 MiB，开放时预留 64 KiB 用于暂停。接近上限要先暂停并核对容量。私有账本保留版本与序号映射、禁用记录、批准编号和范围摘要，历史名单不进入账本。
- 启动开放入口前、切换后和巡检时执行 `inspect`，复核状态、受众摘要、外部账本和现行原件全量摘要。关注 `renewal` 的 `30d`、`7d` 和 `expired`，禁止自动解锁。切换后旧目录移出挂载，未提交目录不能通过指针读取。在途连接可读完。暂停后确认没有读者，再由受控端按归档计划处置私有目录中的退役副本。
- 恢复业务库前必须先确认 `pause` 成功、入口关闭且旧进程已停。另存并核对最近外部账本。恢复完成后执行 `restore "$config" "$ledgerSha256"`，生成新实例和认证代次，清空受众。按准入工具清理旧映射、核对零行和存续证据，再写新迁移标记，逐人重邀，独立审批范围和开放，重新登录。不准用覆盖本地账本代替对账。
- 更换验证公钥先暂停，按独立批准更新受控配置，再用 `rotate "$config" "$ledgerSha256"` 作废旧挑战和实例。应用标识、源和 APK 证书不能改变。失去信任、账本或提交状态损坏时停止，校验器会隔离无法核对的指针，禁止用 `init` 覆盖重建。
- 执行 `node --test scripts/native-release/control/channel.test.mjs` 验证独立批准、并发互斥、中断重试、撤下重开、前向修复和灾备换代。复制新版后复核资格失败时，旧版和账本应保持不变，重试成功只增加一份收据。有现行包的通道恢复后，旧批准、旧邀请和旧交付请求应失效，重邀并重新批准后才能交付原件。
- 测试生成临时密钥，数据库查询和 APK 工具使用替身。真实隔离数据库、两版成品、服务器权限和设备验收需另列证据。
