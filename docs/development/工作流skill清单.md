# 工作流 skill 清单（外部工具，装在项目级、不入库）

**目的**：记下非设计类的外部 skill **从哪来、为什么装、和本项目约定怎么对齐**——换机器重装时照着做，也防止以后误判成「漏了」或「装错版本」。设计类的见 [《设计 skill 清单》](../design/设计skill清单.md)，安装口径（项目级 `.agents/skills/`、不入库；Claude Code 对应 `.claude/skills/`）与那边一致。

**读者**：要重装 skill 的人 / 未来的自己 / AI。

**真相源**：本文件。与本项目文件约定的映射是**规则**，在 `.agents/rules/docs-with-code.md` 的「外部 skill 与本项目口径的映射」一节，以那里为准。

## 一览

| Skill | 做什么 | 怎么触发 |
|---|---|---|
| **grill-with-docs** | 入口：依次调用下面两个，边追问边落术语表与 ADR | 只能手动调用（`disable-model-invocation: true`），AI 不会自己触发 |
| **grilling** | 把方案拆成决策树，按轮追问；每题附推荐答案（答 yes 即采纳）；事实由 AI 自己查，决定留给人 | 说「grill 我」或直接调用 |
| **domain-modeling** | 讨论中挑战术语、补边界场景、随时更新术语表，按需提议 ADR | 改术语表 / 写 ADR 时 |
| **writing-for-agents** | 编写技能、客户端入口和面向 AI 的上下文指引 | 改技能或 `AGENTS.md`、`CLAUDE.md` 等入口时 |

**为什么装**：这几个约束的是**工作流程**（先把方案问透再动手），不是在补模型知识，不会随模型变强而失效。本项目的 `CONTEXT.md` 与 ADR 收录三条标准，本来就和 `domain-modeling` 同源。

## 来源

这些技能来自 Matt Pocock 的 [mattpocock/skills](https://github.com/mattpocock/skills)（MIT）。使用 `grill-with-docs` 时同时安装 `grilling` 和 `domain-modeling`。

| Skill | 仓库内目录 |
|---|---|
| grill-with-docs | `skills/engineering/grill-with-docs/` |
| grilling | `skills/productivity/grilling/` |
| domain-modeling | `skills/engineering/domain-modeling/` |
| writing-for-agents | [skills/productivity/writing-for-agents/](https://github.com/mattpocock/skills/tree/6f7f7831a625f040a8e06a0e7954826b87ce775a/skills/productivity/writing-for-agents) |

- **安装前三个技能**。按[设计技能清单的取法](../design/设计skill清单.md)稀疏克隆相应目录并复制到 `.agents/skills/`。
- **安装 writing-for-agents**。将 `setup-ai-workflow` 工具包的 `resources/base-skills/writing-for-agents/` 整目录复制到 `.agents/skills/writing-for-agents/`，保留随附的 `LICENSE`。没有工具包时，可从上表锁定的上游提交取得整个技能目录，并将该提交根目录的 [MIT LICENSE](https://github.com/mattpocock/skills/blob/6f7f7831a625f040a8e06a0e7954826b87ce775a/LICENSE) 一并复制到技能目录。该技能由各工作目录本地安装。
- **同步 Claude Code**。安装后按 [Claude Code 入口](../../CLAUDE.md)同步，并用相同命令加 `--check` 核对。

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
