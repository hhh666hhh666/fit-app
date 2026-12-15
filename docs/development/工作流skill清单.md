# 工作流技能清单

[项目技能](../../.agents/skills/)随 Git 检出。同步和升级见[协作手册](../ai-workflow/README.md#技能与本地配置)，设计类见[设计技能清单](../design/设计skill清单.md)。

## 一览

| Skill | 做什么 | 怎么触发 |
|---|---|---|
| **grill-with-docs** | 入口：依次调用下面两个，边追问边落术语表与 ADR | 只能手动调用（`disable-model-invocation: true`），AI 不会自己触发 |
| **grilling** | 把方案拆成决策树，按轮追问；每题附推荐答案（答 yes 即采纳）；事实由 AI 自己查，决定留给人 | 说「grill 我」或直接调用 |
| **domain-modeling** | 讨论中挑战术语、补边界场景、随时更新术语表，按需提议 ADR | 改术语表 / 写 ADR 时 |
| **writing-for-agents** | 编写技能、客户端入口和面向 AI 的上下文指引 | 改技能或 `AGENTS.md`、`CLAUDE.md` 等入口时 |
| **wrap-up** | 核对差异、验证、待办和 PR 交接 | 复杂任务、跨模块变更、发 PR 前或明确调用时 |
| **release** | 发布预检、发版、监控、恢复和验收 | 维护者要求发版、查询发布计划、继续或复验发布时 |

## 来源

[`wrap-up`](../../.agents/skills/wrap-up/SKILL.md) 和 [`release`](../../.agents/skills/release/SKILL.md) 由项目维护。其余四项来自 [mattpocock/skills](https://github.com/mattpocock/skills)（MIT）。更新 `grill-with-docs` 时同时核对 `grilling` 和 `domain-modeling`。

| Skill | 仓库内目录 |
|---|---|
| grill-with-docs | `skills/engineering/grill-with-docs/` |
| grilling | `skills/productivity/grilling/` |
| domain-modeling | `skills/engineering/domain-modeling/` |
| writing-for-agents | [skills/productivity/writing-for-agents/](https://github.com/mattpocock/skills/tree/6f7f7831a625f040a8e06a0e7954826b87ce775a/skills/productivity/writing-for-agents) |

业务术语和架构决策按[文档维护规则](../../.agents/rules/docs-with-code.md)处理。

## 与本项目约定的差异（为什么不直接照它来）

| 它的约定 | 本项目 | 处理 |
|---|---|---|
| 术语表叫 `GLOSSARY.md`，粗体词＋`_Avoid_` 列表格式 | 根 `CONTEXT.md`，表格格式（词 / 含义 / 不要叫） | **不改名**：V6 迁移脚本的列注释与 4 张 ADR 引用了 `CONTEXT.md`，迁移已上线、ADR 不改，改名会留下永久断引用。规则里做映射 |
| ADR 一段话即可，其余小节可选 | `docs/adr/README.md` 要求三节必备 | 按本项目写——更严格的写法同样满足它 |
| ADR 收录三条标准 | 同样三条 | 无冲突 |

## 本项目的调整记录

<!-- 增删 skill、改约定映射时在这里追加一行：改动 + 理由。别改上面的历史条目。 -->

- 2026-10-22：新装 `grill-with-docs`、`grilling`、`domain-modeling`；不改名 `CONTEXT.md`，改在规则里映射。
- 2026-11-25：同步安装到 `.agents/skills/`，使 Antigravity 可在项目级自动发现（`.gitignore` 已忽略、不入库）。
- 2026-12-10：补充 `writing-for-agents`，用于维护技能及客户端入口。沿用外部技能的本地安装方式。
- 2026-12-14：四项外部工作流技能及其附属文件纳入版本管理，免去逐个工作树安装。
- 2026-12-15：`wrap-up` 接入[工作流脚本](../ai-workflow/handbook/local-pr.md)，减少重复检查和轮询。
- 2026-12-15：新增 `release`，统一[发布命令与中断恢复](../ai-workflow/handbook/release.md)。
