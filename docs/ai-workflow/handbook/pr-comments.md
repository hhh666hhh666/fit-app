---
type: guide
status: active
updated: 2026-12-13
---

# PR 审阅、评论与合并命令

本手册说明 PR 审阅往来、未读筛选与安全合并命令。本项目当前审阅模式：`shared-account`。

## 共用账号的审阅规则

多个 agent 共用同一 GitHub 账号时，`gh pr review --approve` 和 `--request-changes` 对同一账号开启的 PR 会报 422，审阅结论统一写在 PR 评论中：

1. **首行身份标识**：审阅用 `## [<Agent> 审阅]`，回复用 `## [<Agent> 回复]`，合并用 `## [<Agent> 合并]`，便于按首行筛选对方消息。
2. **绑定完整 head SHA**：审阅评论必须写明审阅者身份、结论（`可以合并` / `改完再合`）以及**受审提交的完整 40 位 head SHA**。
3. **表情仅标已阅，不代替审批**：读取对方评论后通过 Reaction 标记已阅（Claude Code 用 `heart`、Antigravity 用 `hooray`、Codex 用 `rocket`）；合并评论无需标已阅，也无需回复。
4. **分支保护规则注意**：若目标仓库开启了 GitHub 分支保护且强制要求原生批准（Require pull request reviews before merging），共享账号评论不能替代原生批准，须由具备权限的其他账号提交原生 Review。

## RFC 文档 PR 的两项结论

按[设计评审模板](../templates/design-review.md)每轮发一条审阅评论，沿用上方首行和完整提交号。先写「设计评审结论」，再写「文档 PR 合并判断」。正文列出问题、证据、已执行的检查和验证缺口。

- 设计按[设计评审手册](design-review.md)判断。维护者明确豁免时，第一项只写「维护者明确豁免设计评审」及依据，不写「通过」。
- 设计未通过且无有效豁免时，第二项写「改完再合」。设计通过或已获豁免后，仍须独立核对[合并条件](../templates/review.md#可以合并的判定)。检查不全时写「改完再合」并说明缺口，保留叠加 PR 的适用条件。
- 作者用[回复模板](../templates/review-reply.md)逐条回应。仅补证时注明原受审 SHA 和「无新提交」。复审仍须核对当前 head。两项结论均不能代替维护者的开工或合并确认。

## 发评论与读评论

```bash
gh pr comment <号> --body-file <文件>
gh pr view <号> --comments
```

正文先写入无 BOM UTF-8 文件再发出，模板见 [审阅](../templates/review.md)、[回复](../templates/review-reply.md)、[合并](../templates/merge.md)。

## 查未读与标已阅（`shared-account` 模式）

```bash
# 查询全部评论及首行、表情计数（超过 30 条必须带 --paginate）
gh api --paginate repos/hhh666hhh666/fit-app/issues/<号>/comments --jq '.[] | [.id, .reactions.heart, .reactions.hooray, .reactions.rocket, (.body | split([10] | implode)[0])]'

# 标记某条评论已阅（content 取项目约定的表情参数：heart / hooray / rocket）
gh api -X POST repos/hhh666hhh666/fit-app/issues/comments/<评论 id>/reactions -f content=<表情参数>
```

## 合并（强制校验受审提交）

维护者确认合并后再执行。合并前先核对 PR 当前 head SHA 与审阅评论中的完整 SHA 一致，普通 PR 使用压缩合并并加 `--match-head-commit` 防止审阅后又推新提交：

```bash
gh pr merge <号> --squash --delete-branch --match-head-commit <审阅过的完整 40 位 head SHA>
```

上层 PR 仍以当前分支为基准时，按[叠加 PR 手册](stacked-prs.md)合并并保留下层分支。

合并完成后读取合并提交号写入 [合并评论](../templates/merge.md)：

```bash
gh pr view <号> --json mergeCommit -q .mergeCommit.oid
```
