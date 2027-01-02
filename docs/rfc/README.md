# RFC 技术方案索引

从这里查已收录的技术方案及其评审记录。提案保留设计时的取舍，当前协作流程见[设计评审手册](../ai-workflow/handbook/design-review.md)。设计结论、历次回应及合并情况以对应 PR 为准。

下表汇总整体实施状态和完成日期。方案合入不代表功能已经实施。各阶段的实施、验收和上线情况见对应 RFC 的「实施进度」，按[进度记录规则](../ai-workflow/handbook/design-review.md#记录实施进度)维护。

| 编号 | 方案 | 实施状态 | 完成日期 | 评审记录 |
|---|---|---|---|---|
| 0001 | [开发前的技术方案与独立评审](0001-design-review.md) | 已完成 | 2026-12-13 | [PR #9](https://github.com/hhh666hhh666/fit-app/pull/9) |
| 0002 | [日志系统与请求追踪](0002-logging.md) | 已完成 | 2026-12-15 | [v3 · PR #11](https://github.com/hhh666hhh666/fit-app/pull/11) · [v4–v5 · PR #19](https://github.com/hhh666hhh666/fit-app/pull/19) · [0003](./0003-recovery-binlog.md) 修订第二阶段本地恢复日志的留期判据 |
| 0003 | [日志中心的恢复用二进制日志例外](./0003-recovery-binlog.md) | 已完成 | 2026-12-14 | 部分替代 [0002](./0002-logging.md) 的第二阶段留期判据 · [v1–v2 · PR #23](https://github.com/hhh666hhh666/fit-app/pull/23) |
| 0004 | [独立 Android 原生客户端](./0004-android-native.md) | 待验收 | — | [v1–v2 · PR #40](https://github.com/hhh666hhh666/fit-app/pull/40) · [实施 PR #42](https://github.com/hhh666hhh666/fit-app/pull/42) |
| 0005 | [Android 原生端长期签名与自动更新分发](./0005-native-updates.md) | 实施中 | — | [v1–v3 · PR #44](https://github.com/hhh666hhh666/fit-app/pull/44) · [A–D · PR #46](https://github.com/hhh666hhh666/fit-app/pull/46) · [签名和代理 · PR #47](https://github.com/hhh666hhh666/fit-app/pull/47) · [安装恢复 · PR #48](https://github.com/hhh666hhh666/fit-app/pull/48) · [控制器回归 · PR #49](https://github.com/hhh666hhh666/fit-app/pull/49) · [代理回归 · PR #50](https://github.com/hhh666hhh666/fit-app/pull/50) · [验收进度 · PR #51](https://github.com/hhh666hhh666/fit-app/pull/51) · [验收记录](../todo/2026-12-30-TODO-原生端发布前验证与下版优化.md#更新记录) |
| 0006 | [整站生产控制与数据库权限迁移](./0006-production-control.md) | 实施中 | — | [v1–v3 · PR #45](https://github.com/hhh666hhh666/fit-app/pull/45) |
| 0007 | [同签修复包三版隔离演练与签名账本换代](./0007-repair-drill.md) | 实施中 | — | [v1–v2 · PR #55](https://github.com/hhh666hhh666/fit-app/pull/55) · [0009](0009-repair-application-id.md) 调整隔离 HTTPS 三版包名和实物复用条件 |
| 0008 | [三版隔离包的 HTTPS 连接与设备预检](./0008-isolated-https.md) | 实施中 | — | [v1–v3 · PR #58](https://github.com/hhh666hhh666/fit-app/pull/58) · [0009](0009-repair-application-id.md) 调整三版包名 |
| 0009 | [三版隔离 HTTPS 演练使用独立应用标识](0009-repair-application-id.md) | 实施中 | — | [v1 · PR #62](https://github.com/hhh666hhh666/fit-app/pull/62) · [构建与跨端核验 · PR #63](https://github.com/hhh666hhh666/fit-app/pull/63) · 部分替代 [0007](0007-repair-drill.md) 的包名和实物限制、[0008](0008-isolated-https.md) 的包名限制 |
| 0010 | [小米单机正常升级功能复验](0010-single-device-drill.md) | 实施中 | — | [v1 · PR #65](https://github.com/hhh666hhh666/fit-app/pull/65) · 沿用 [0009](0009-repair-application-id.md) 的 R9 身份，单独记录功能结果 |

## 查找与登记

1. 在[开放的 PR](https://github.com/hhh666hhh666/fit-app/pulls) 和[已关闭的 PR](https://github.com/hhh666hhh666/fit-app/pulls?q=is%3Apr+is%3Aclosed) 中按 RFC 编号、主题或分支查询尚未合并、撤回或否决的方案，核对变更文件与原讨论。
2. 维护者同意启动后，检查目标分支和开放 PR，选未占用的四位编号。按[方案模板](../ai-workflow/templates/rfc.md)在 `docs/rfc/NNNN-主题.md` 建档。修订设计沿用原路径，提案版本递增，历史由 Git 保留。
3. 方案 PR 中同步添加索引行，发出 PR 得到号码后补齐链接，再交付最新提交。并行撞号时协调改号并更新路径与引用，重新核对最新提交。替代已合入方案时在新旧索引行双向链接并说明替代范围。
4. 进度变化时先核对阶段记录，再同步文首摘要和索引。完成后保留原编号、文件名和路径，继续在本表查阅。
