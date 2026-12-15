# fit-app 的 AI 协作入口

Codex 开始新会话时先读 [CODEX.md](./CODEX.md)。Claude Code、Antigravity 和 Codex 共用以下规则。交接、审阅和合并见 [AI 协作手册](./docs/ai-workflow/README.md)。

项目使用 Spring Boot 和 Vue。业务用语见[领域术语](./CONTEXT.md)，资料位置见[文档地图](./docs/README.md)。

## 常驻规则

以 `.agents/rules/` 中的规则为准。增删或更名时同步本节。

- [待办登记](./.agents/rules/unresolved-items.md)规定哪些事项需要跟进、怎样更新和归档。
- [文档维护与写作](./.agents/rules/docs-with-code.md)列出改动涉及的文档与写作规范。入口和常驻规则按[文件大小](./docs/ai-workflow/README.md#入口与规则的检查范围)控制篇幅。
- [设计工具](./.agents/rules/design-tools.md)规定前端设计技能和使用范围。颜色、间距、圆角只改 `frontend/src/uni.scss`。
- [服务器访问](./.agents/rules/server-ssh.md)规定服务器别名、档案来源、部署凭据保护及流水线依赖。

## 开发环境

以本机实测结果为准。使用 `java -version`、`where.exe` 或 `Test-Path` 核实环境，避免根据旧路径安装工具。仓库只记录项目要求，省略个人安装路径、盘符、代理和本机版本。

## 按任务检查

开发前只读判断风险。维护者已明确要求或跳过 RFC（技术方案征求意见稿）时按指示执行，不重复询问。未指定时，普通可逆改动沿用原流程。涉及历史数据改写或删除、权限或隐私边界、破坏兼容、多写入源同步、难回退的一致性约束、跨模块持久化状态流转或审阅与授权规则变更时，先说明风险并询问。建议、编写、审阅或实施 RFC 时读[设计评审手册](./docs/ai-workflow/handbook/design-review.md)。获准才启动 RFC，由维护者安排独立审阅，禁止自行调用子代理代审。启动、开工和合并分别确认。

任务涉及多类改动时合并适用检查。复杂任务、跨模块变更、发 PR 前或明确调用时使用 [`/wrap-up`](./.agents/skills/wrap-up/SKILL.md)。

| 任务 | 检查与回复 |
|---|---|
| 问答、方案讨论 | 直接回答并说明重要假设。无需改文件、运行无关检查或建议提交 |
| 只读查询 | 核实来源、时间和单位，区分实测、配置和推断 |
| 代码审查 | 按影响列出问题、证据和验证缺口。PR 审阅遵循[审阅模板](./docs/ai-workflow/templates/review.md) |
| 文档修改 | 核对差异、事实、引用、链接和索引 |
| 代码修改 | 同步行为变化涉及的文档，运行受影响模块的测试和构建 |
| 提交 PR | 按[贡献指南](./docs/development/contributing.md)核对分支、提交范围、本地验证和远端检查 |
| 发布部署 | 使用 [`/release`](./.agents/skills/release/SKILL.md)，按[部署手册](./deploy/README.md)核实版本、备份、迁移、健康状态及恢复条件 |
| 线上数据维护 | 核实授权范围、备份与恢复方式，验证目标数据和范围外数据，报告异常 |

回复说明实际结果、验证范围、剩余风险和需要维护者决定的事项。已提交时给出提交号或 PR 链接。仅在未提交且适合拆分时建议如何拆分。
