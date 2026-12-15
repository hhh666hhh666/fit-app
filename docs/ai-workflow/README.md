# AI 协作工作流索引

Claude Code、Antigravity 和 Codex 共用[协作规则](../../AGENTS.md)。本目录收录协作手册和模板，其他文档沿用各自的格式。

## 分工与检查

三端均可开发和审阅。交接时注明执行方、审阅方、分支、完整提交号和待验证内容。通过 PR 评论交接跨端测试结果，按需附上脱敏的截图或日志。

提交方和审阅方分别按[审阅检查表](templates/review.md)验证实际影响。审阅方区分亲自执行的检查与远端结果。所有 PR 都要核对最新提交的完整 [CI 工作流](../../.github/workflows/ci.yml)和未解决意见。改动审阅规则的 PR 沿用合入前的流程。

共用账号按[审阅与合并流程](handbook/pr-comments.md)标识身份。取得维护者确认后，核对受审提交号再合并。

## 技能与本地配置

项目技能随 Git 检出，版本由当前提交固定。Codex 和 Antigravity 直接读取 [`.agents/skills/`](../../.agents/skills/)。Claude Code 按 [CLAUDE.md](../../CLAUDE.md) 同步到本地，`.claude/skills/` 不入库。

升级时按[工作流技能清单](../development/工作流skill清单.md)或[设计技能清单](../design/设计skill清单.md)核对来源，连同依赖文件和许可声明一起更新。新增项目技能时同步调整 [Git 忽略规则](../../.gitignore)。

需要复用本机 `.env` 时，先在目标 worktree 运行 `git check-ignore -v -- .env`，确认路径受忽略且尚无目标文件，再复制本地配置。

## 目录地图

- [发布命令与中断恢复](handbook/release.md)说明发版预检、版本准备、发布监控、恢复和验收。
- [工作流脚本手册](handbook/local-pr.md)覆盖预检、并行验证、同会话复用、普通 PR 创建和等待 CI。
- 开发前按[设计评审手册](handbook/design-review.md)核实是否启动 RFC。编写方使用[方案模板](templates/rfc.md)，维护者指定的审阅方使用[设计评审模板](templates/design-review.md)。历次方案与讨论见 [RFC 索引](../rfc/README.md)。
- [共用账号的 PR 审阅与合并](handbook/pr-comments.md)
- [叠加 PR](handbook/stacked-prs.md)
- 可复用的模板包括[审阅](templates/review.md)、[回复](templates/review-reply.md)、[合并](templates/merge.md)、[ADR](templates/adr.md)、[测试任务](templates/test-task.md)、[测试结果](templates/test-result.md)

## 原有文档入口

- [项目文档地图](../README.md)
- [领域术语](../../CONTEXT.md) 与 [ADR 收录标准](../adr/README.md)
- [贡献指南](../development/contributing.md) 与 [外部技能来源](../development/工作流skill清单.md)

## 本目录文档约定

- 本目录下除 `README.md` 外的文档开头带 3 字段 YAML 头（`type`、`status`、`updated`），且均需登记在本文件地图中。
- `AGENTS.md`、`CLAUDE.md`、`GEMINI.md`、`CODEX.md` 与 `README.md` 不写 YAML 头。
- 在仓库根目录运行 `node scripts/ai/check-docs.mjs`。文档格式检查覆盖本目录与根入口。密钥扫描默认阻止新增命中，已有命中单独提示。

## 入口与规则的检查范围

根目录 `AGENTS.md`、`CODEX.md`、`CLAUDE.md`、`GEMINI.md` 和 `.agents/rules/` 各层 Markdown 文件逐份计量。仅规则目录另计总量，根入口不计入合计。普通 README、按需技能和业务文档均不受大小限制。

[检查配置](../../scripts/ai/check-docs.config.json)的 `ruleByteLimits` 统一定义单份（`file`）和合计（`rulesTotal`）的字节数。按 UTF-8 计量，1 KiB 为 1024 字节。去掉开头的一个字节顺序标记（BOM），将 CRLF 和单独的 CR 转为 LF，保留其余空白和末尾换行。

- `target` 是编写目标。低频细节移至按需文档，保留正常标题、分段和留白。
- 超过 `warn` 才提醒，等于 `max` 只提醒。单份和总量独立判断，超过任一上限时检查失败。按输出中的文件、实际字节数和限制调整内容。
- [检查器](../../scripts/ai/check-docs.mjs)默认读取工作区内已跟踪和未忽略的新文件。`node scripts/ai/check-docs.mjs --staged` 使用暂存区的文件和项目配置。CI 检查检出的版本。

措辞检查仅覆盖上述根入口、根 `README.md` 和 `docs/ai-workflow/`，沿用配置豁免与历史文档排除。代码和「」内的示例不触发提醒。`stalePhrases` 和 `hypeWords` 只提示审阅，单独命中不阻止通过。断链、文件超限和新增密钥等错误仍会阻止通过。
