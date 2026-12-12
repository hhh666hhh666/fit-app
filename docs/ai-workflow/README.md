# AI 协作工作流索引

Claude Code、Antigravity 和 Codex 共用[协作规则](../../AGENTS.md)。本目录收录协作手册和模板，其他文档沿用各自的格式。

## 分工与检查

三端均可开发和审阅。交接时注明执行方、审阅方、分支、完整提交号和待验证内容。通过 PR 评论交接跨端测试结果，按需附上脱敏的截图或日志。

提交方和审阅方分别按[审阅检查表](templates/review.md)验证实际影响。审阅方区分亲自执行的检查与远端结果。所有 PR 都要核对最新提交的完整 [CI 工作流](../../.github/workflows/ci.yml)和未解决意见。改动审阅规则的 PR 沿用合入前的流程。

共用账号按[审阅与合并流程](handbook/pr-comments.md)标识身份。取得维护者确认后，核对受审提交号再合并。

## 技能与本地配置

三端共用 `.agents/skills/` 中的项目技能。新机器或新 worktree 先按[工作流技能清单](../development/工作流skill清单.md)和[设计技能清单](../design/设计skill清单.md)补齐所需的本地技能。Claude Code 的同步命令见 [CLAUDE.md](../../CLAUDE.md)。

需要复用本机 `.env` 时，先在目标 worktree 运行 `git check-ignore -v -- .env`，确认路径受忽略且尚无目标文件，再复制本地配置。

## 目录地图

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

| 对象 | 目标 | 提醒值 | 上限 |
|---|---:|---:|---:|
| 根目录 `AGENTS.md`、`CODEX.md`、`CLAUDE.md`、`GEMINI.md` 及 `.agents/rules/` 各层 Markdown，逐份计算 | 4 KiB | 6 KiB | 8 KiB |
| 仅规则目录内 Markdown 合计 | 16 KiB | 20 KiB | 24 KiB |

其他文件不计入。按对应快照去掉开头的 UTF-8 字节顺序标记（BOM），将 CRLF 和单独的 CR 转为 LF，保留其余空白与末尾换行。按 UTF-8 字节计量，1 KiB 为 1024 字节。单份和总量独立判断，等于提醒值不提示，等于上限只提醒。超过任一上限时须调整。低频细节移至按需文档，保留正常分段。

过渡期人工核对大小。[现行检查器](../../scripts/ai/check-docs.mjs)仅对根目录 `AGENTS.md` 超限提醒。措辞检查限于上述根入口、根 `README.md` 和 `docs/ai-workflow/`，沿用[配置](../../scripts/ai/check-docs.config.json)中的豁免。改为仅提醒须待脚本更新后生效。目前 `stalePhrases` 仍阻止通过，`hypeWords` 仅提醒。文风由编写者和审阅者判断。
