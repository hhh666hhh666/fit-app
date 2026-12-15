# 贡献指南

项目由维护者确认需求与合并，Claude Code、Antigravity 和 Codex 按任务分工。开发环境和启动步骤见[项目首页](../../README.md)。跨端交接、审阅和合并见[协作手册](../ai-workflow/README.md)。

## 开发前

按[协作入口](../../AGENTS.md)判断是否需要建议 RFC。普通开发直接进入下节。涉及 RFC 时按[设计评审手册](../ai-workflow/handbook/design-review.md)核实启动选择，获准后先发独立方案 PR。由维护者安排审阅。实施前核对当前方案的设计结论或明确豁免、意见处理、开工授权和基线变化。仅合入方案不授予开工权限。

实施另发 PR，按[交接模板](../ai-workflow/templates/design-review.md#实施-pr-说明)关联受审版本、授权范围、差异与验收证据。维护者选择跳过流程时按手册记录，保留下列检查和合并要求。

## 从开发到合并

预检、并行验证、同会话复用及普通 PR 交接命令见[工作流脚本手册](../ai-workflow/handbook/local-pr.md)。需要逐项执行时按下面的检查范围核对。

1. 主工作目录保留在 `master`。从最新目标分支创建独立工作树和短期任务分支。常规改动通过 PR 交付。
2. 核对 `git status --porcelain`、工作区及暂存区差异。同步行为变化涉及的文档和测试。按主题使用 Conventional Commits，如 `feat:`、`fix:`、`docs:` 或 `chore:`。文档内容使用 `docs:`，工具和依赖维护使用 `chore:`。
3. 提交前将新文件纳入版本控制，运行 `bash scripts/check-doc-links.sh`。发 PR 前核对目标分支、来源分支、完整提交号与全部差异，按[审阅检查表](../ai-workflow/templates/review.md)完成适用的本地验证，在 PR 中说明原因、范围、验证和剩余风险。
4. 审阅方在受审提交上独立执行适用检查。所有 PR 的最新提交均须通过完整[远端 CI](../../.github/workflows/ci.yml)。提交变化后重新验证。修改审阅规则的 PR 按合入前的流程执行。
5. 根据[审阅与合并手册](../ai-workflow/handbook/pr-comments.md)核对意见、审阅结论与维护者确认，限定受审提交号合并。普通 PR 压缩合并后清理任务分支。[叠加 PR](../ai-workflow/handbook/stacked-prs.md) 的下层使用合并提交，保留分支至上层完成基准切换。

发布需要单独授权。推送 `v*` 标签会触发[发布流水线](../../.github/workflows/release.yml)，合并到主线不会自动部署。

## 文档维护

- 按[文档维护与写作规则](../../.agents/rules/docs-with-code.md)核对相关页面、引用和索引。各类资料见[文档地图](../README.md)。
- 先查[架构决策记录收录标准](../adr/README.md)。普通参数调整通常只需同步实现、测试和相关说明。
- 按[待办登记规则](../../.agents/rules/unresolved-items.md)确认跟进范围。发 PR 前使用[收尾清单](../../.agents/skills/wrap-up/SKILL.md)。

## 环境与配置

- Shell 脚本使用 LF 换行。若出现 `bad interpreter`，核对 `.gitattributes` 和实际换行格式。
- `.env` 禁止入库，示例见 `.env.example`。JWT 签名密钥必须使用随机值。
- 使用 `npm ci` 按锁文件安装依赖。跨平台安装失败时先检查运行环境和报错。确需更新锁文件时用 npm 生成并核对差异，避免手工编辑。
