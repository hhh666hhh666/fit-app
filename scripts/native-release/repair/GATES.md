# 隔离读服务与手工交付门禁

[门禁实现](./gates.mjs)供 [RFC 0007 §4.4、§6](../../../docs/rfc/0007-repair-drill.md) 的独立隔离轮次调用。只接受第二代 `updateTest` 和[演练 HTTPS 源](../sign/protocol.mjs)，按[模式](../https/README.md)核对固定应用标识，不启动服务、配置防火墙、改变应用协议或操作设备。**未能证明隔离、状态一致和操作授权时保持关闭。**

在仓库根目录运行无设备测试。

```sh
node --test scripts/native-release/repair/gates.test.mjs
```

[本地适配器](./simulated-gates.mjs)从实际发布目录重读清单与 APK，调用控制端即时核对和调用方提供的验包器。两个读实例、负载路径、B 预检副本、网络隔离、岗位、资格、用户同意、业务基准和迁移结果均由夹具模拟。所有路径共用同一份本地文件。只计功能测试，真实两层代理、证书链、账户、设备和独立保管需另行验收。

## 连接策略

[隔离 HTTPS](../https/README.md) 使用新的交付目录。为 `initDeliveries` 第三个参数传入含 `httpsSha256` 的登记。调用 `createGates` 时，登记还须含 `httpsPolicy` 的原始字节。核验工具需要 JDK 21 和 `JAVA_HOME`。普通三版不传这两项。

读实例配置摘要在 `manifestKeys` 后加入 `httpsSha256`。清点、取件请求、回读结果、预检、一次性交付范围、在线交付请求与回执、手交原件信息、两组迁移签收和 C 放行结果都要绑定同一摘要。批准时间窗必须落在连接授权窗口内。过期、登记不一致或切换到旧模式时停止，保留未决记录。

## 接入顺序

1. 保管人独立登记读服务进程和路由，隔断设备侧入口。核实旧进程、旧连接和缓存均已排空并隔离。只在全新、受控、仓库外的私有目录调用一次 `initDeliveries(directory, roundId)`。隔离 HTTPS 三版须按[连接策略](#连接策略)另传第三个参数。该目录必须独立于签名、控制、公开挂载与恢复副本。重启沿用原登记。
2. 两端换代完成且暂停、空指针时调用 `createGates(registration, adapters)`。先 `await gate.probe('paused')`。另批空通道恢复后 `await gate.probe('empty')`。暂停时两条路径均须 503，空通道须返回成功空清单和旧序号 404。这两项都不能放行手交。
3. B 激活后 `await gate.probe('B', rawB)`。传入独立保管的批准清单原字节。每次交付由独立岗位按 `gate.deliveryScope()` 另批应急范围及收件人，调用 `await gate.deliver(approvalId, grantId)`。消费凭证只含批准号和结果。
4. 在 B 现行、两组设备仍离线时，完成迁移、核清所有交付、隔离临时副本。用 `await gate.migrationClearance()` 复查并封存窗口。至少有一份与当前 B 核对结果匹配的成功消费才可封存。取消或未决不能作为成功。封存后拒绝新交付。
5. 将暂停、空通道、迁移三次返回的 `{stage, readers, snapshotSha256}`（隔离 HTTPS 三版还包含 `httpsSha256`）分别用于[协调器](./coordinator.mjs)的 `paused`、`empty`、`migrated` 核对。保管人须确认仍是原实例、原路由、原配置及原快照。失联、进程重启、资格或状态变化时立即隔断入口并作废旧结果。
6. C 激活后 `await gate.probe('C', rawC)`，再 `await gate.openC()`。后者复核封存的 B、两组迁移和 C 的独立预检，返回一次当前状态核对结果。实际放通仍须由隔离入口的独立执行者比对最新登记并按现有受众操作。任何变化立即关闭并重验。

## 登记与实际观测

`registration` 由受控端提供。编号使用 32 位小写十六进制，摘要使用 64 位小写十六进制。禁止采用被测服务、候选包或请求自身声称的登记。

| 字段 | 内容 |
|---|---|
| `roundId, instanceId, authEpoch, planSha256, trust` | 本轮编号、换代后控制实例、保留的认证代次、冻结计划摘要及第二代公开配置 |
| `directory` | 上述独立交付登记目录的绝对路径 |
| `readers, routesSha256, preflightBootId` | 全量有序的 `[{id, bootId}]`、受控路由配置摘要和独立 B 预检进程编号。每次启动必须换用新 `bootId` |

`adapters` 的方法可同步或异步返回，测试时钟 `now()` 必须同步返回 Unix 秒。正式核对使用可信时间。网络或观测异常应抛出脱敏错误，禁止把异常转换成预期拒绝。

- `inspect()` 调用本轮协调器的 `inspect`，返回含私有快照摘要、禁用摘要和历史的即时结果。
- `inventory()` 在每次提取前从独立监控和岗位授权读取实际值。返回 `{roundId,routesSha256,readers}`，另须包含 `oldIsolated, drained, cacheDisabled, privateNetwork, noBypass, deviceBlocked, terminalAuthorized, rolesSeparated` 八项明确为真。每个 `reader` 附 `configSha256`。按[实现中的固定顺序](./gates.mjs)对实际生效的 `{applicationId,apiOrigin,signerSha256,trustEpoch,manifestKeys,authEpoch,migrationReady,readOnly,flyway,logsMigrate}` 用[协议 JSON](../sign/json.mjs)编码再取 SHA-256。迁移标记应等于原认证代次，公开挂载只读，启动迁移关闭。
- `get({route,actor,origin,path,method,redirect,headers})` 由独立核验终端执行同源 HTTPS GET。保留证书链、主机名和时间校验，拒绝重定向和缓存。定向由受控网络完成。依次经两层代理到各 `reader.id`，再走 `balance` 负载路径。只使用正常登录的合成获邀账号 `invited` 和未获邀账号 `uninvited`。返回 `{response,bootId}`，其中 `response` 是原始 Fetch Response，`bootId` 来自可信的逐请求路由观测，禁止从客户端请求头或请求目标推断。设置有限超时。未获邀应为 403，旧文件应为 404，B 和 C 分别验签并核对完整原件。
- `device` 用同一获邀账号从另一台设备所在网络核验常规入口，`direct` 核验到各后端的直连隔离。只有确证网络阻断才返回 `null`。登出、403、证书校验失败、超时和连接异常均不能证明该隔断。
- `route='preflight'` 指向与主通道网络分离的 B 预检副本。使用同一编译源及受控只读原件，独立合成账号和数据。仅验收账号可取清单，文件路径必须确证网络隔断并返回 `null`。禁止转发给收件人。
- `verifyApk(bytes, manifest)` 须独立验实际回读的 APK、唯一证书、包名、版本、内置受审计划和信任配置。成功显式返回 `true`。
- `preflight(stage)` 提供同档预检设备对同一签后原件的验收结果。按[实现](./gates.mjs)返回轮次、阶段、指针三字段、编译源与隔离和两条 HTTPS 路径的证据。B 还须有独立预检进程、同轮 A 实装摘要、非空基准确认及客户端拒绝 B 等下限的结果。C 在其独立环境确认同版检查。A 在换代前单独预检。

## 一次性交付和故障处理

| 适配器 | 须独立核对的事实 |
|---|---|
| `approval(approvalId)` | 只从受控批准登记在线查找，同时验明应急范围、收件人批准及撤销状态。有效时返回 `{...scope, approvalId, emergencyId, grantId, issuedAt, expiresAt}`。两项批准编号不同，单次窗口最长 600 秒。撤销、过期或无法确认返回空值或抛错 |
| `conditions(grantId, afterCancel)` | 独立验人、邀请、用户同意、设备离线、实装 A 与登录。核对非空草稿字节数、未提交状态、已保存训练数、待传逐笔对账，以及无未保存项、在途写入或安装会话。取消后重新核对原数据与 A |
| `checkDelivery(request)` | 在受控区临时保存请求，调用本轮控制端 `check-delivery` 并返回完整回执，及时清理请求文件。占用前后均核对原件和资格 |
| `handoff(approvalId, original)` | 仅在持久占用后被调用。交出前另验原件和收件人，发现撤权立即停止尚可阻止的操作。只返回 `delivered` 或 `cancelled`，不能确认时抛错。不得提供下载链接 |
| `clearance()` | 逐一核清所有交付、临时副本和两组迁移后返回 `{deliveriesClosed:true,copiesIsolated:true,normalMigrated:true,anomalyMigrated:true}`。一份消费记录本身无法证明两组迁移 |

交付和封存共用排他创建的 `pending`。交出前持久登记批准号与范围摘要，确认后另记结果，取消仍占号。只有重新批准才可再次交付。若存在未决记录、断电、同步失败或交付结果不明，先隔断、保全现场并独立对账。禁止自动解锁、重建登记或回放批准。最后核验至系统接管仍有撤权时间差，已经发出的副本无法召回。

目录独占只能防止共用同一受控目录的并发及重放。保管人另须保证独立最新状态、防回退和恢复后的重新核验。Windows 上沿用[既有目录同步限制](../sign/io.mjs)，仅计逻辑验证。长期记录限批准号、范围摘要、脱敏结果和证据引用。禁止记录令牌、私钥、设备标识、名单及业务正文。短期关系按 [RFC 0005 §6.1](../../../docs/rfc/0005-native-updates.md) 管理。
