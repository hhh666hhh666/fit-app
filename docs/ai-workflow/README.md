# AI 协作工作流索引

本目录存放本项目的 AI 协作手册与模板，与项目原有历史文档保持隔离；历史文档沿用原有结构与规范。总协作规则见 [AGENTS.md](../../AGENTS.md)。

## 分工与检查

Claude Code、Antigravity 和 Codex 均可开发和审阅，按任务确定执行方和审阅方。交接时写明分支、完整提交号和需要验证的内容。

提交前与审阅时按 [CI 工作流](../../.github/workflows/ci.yml) 中各模块的工作目录执行检查。文档与密钥检查可在仓库根运行 `node scripts/ai/check-docs.mjs`。PR 上的跨端测试通过评论交接，按需附截图或日志。

## 技能与本地配置

三端共用 `.agents/skills/` 中的项目技能。新机器或新 worktree 先按[工作流技能清单](../development/工作流skill清单.md)和[设计技能清单](../design/设计skill清单.md)补齐所需的本地技能。`writing-for-agents` 从 `setup-ai-workflow/resources/base-skills/` 安装，保留其 LICENSE。Claude Code 的同步命令见 [CLAUDE.md](../../CLAUDE.md)。

需要复用本机 `.env` 时，先在目标 worktree 运行 `git check-ignore -v -- .env`，确认路径受忽略且尚无目标文件，再复制本地配置。

## 目录地图

- [共用账号的 PR 审阅与合并](handbook/pr-comments.md)
- [叠加 PR](handbook/stacked-prs.md)
- 模板：[审阅](templates/review.md)、[回复](templates/review-reply.md)、[合并](templates/merge.md)、[ADR](templates/adr.md)、[测试任务](templates/test-task.md)、[测试结果](templates/test-result.md)

## 原有文档入口

- [项目文档地图](../README.md)
- [领域术语](../../CONTEXT.md) 与 [ADR 收录标准](../adr/README.md)
- [贡献指南](../development/contributing.md) 与 [外部技能来源](../development/工作流skill清单.md)

## 本目录文档约定

- 本目录下除 `README.md` 外的文档开头带 3 字段 YAML 头（`type`、`status`、`updated`），且均需登记在本文件地图中。
- `AGENTS.md`、`CLAUDE.md`、`GEMINI.md`、`CODEX.md` 与 `README.md` 不写 YAML 头。
- 校验命令：`node scripts/ai/check-docs.mjs`（仅检查本目录与根入口，老项目历史文档不受影响；密钥扫描默认阻断本次新增命中、历史存量单列提示）。
