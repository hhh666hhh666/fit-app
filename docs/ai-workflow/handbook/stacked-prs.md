---
type: guide
status: active
updated: 2026-12-10
---

# 叠加 PR 手册

叠加 PR 是一串按依赖层叠的 PR，每层 PR 的基准（base）设为紧邻的下一层分支，页面仅展示本层增量改动。整串可一起审阅，合并时必须**从最下层往上逐个合入**。

## 什么时候叠

- 新工作依赖某个尚未合并分支中的改动时，从该分支拉新分支叠加。
- 不依赖未合并分支时，一律从最新 `master` 拉取独立分支，随时可审可合。

## 开 PR

1. 从下一层分支拉出新分支并在 worktree 中开发。
2. 开 PR 时显式指定下一层分支为基准：
   ```bash
   gh pr create --base <下一层分支> --head <本层分支>
   ```
   完成标准：`gh pr view <号> --json changedFiles,commits` 仅包含本层改动。
3. PR 说明开头写明「叠加说明」：基准分支、整串合并顺序与「合并下层时保留分支」。

## 从下往上逐层合并

从最下层开始，每层执行以下 4 步：

1. **用合并提交合入最下层且保留分支**（不要勾选或传递 `--delete-branch`），并校验受审完整 head SHA：
   ```bash
   gh api -X PUT repos/hhh666hhh666/fit-app/pulls/<号>/merge -f merge_method=merge -f sha=<审阅过的完整 head SHA>
   ```
2. **把上一层 PR 的基准改为 `master`，并复核比较基线**：
   ```bash
   gh api -X PATCH repos/hhh666hhh666/fit-app/pulls/<上一层号> -f base=master
   ```
   完成标准：检查上一层 PR 的比较基线（base）、`changedFiles` 与 `commits` 只剩本层改动，且 GitHub 显示无冲突可合并；若改 base 后 diff 范围发生变化，先重新复核再合并。
3. **再删除已合并下层的远端与本地分支及 worktree**。
4. 上一层成为新的最下层，重复第 1 步；最顶层上方无其他 PR，按常规压缩合并即可。

## 常见坑

- **先删分支会导致上层 PR 被自动关闭**：基准分支被删除后 GitHub 会关闭以它为 base 的上层 PR 且无法重开。仓库不要开启「Automatically delete head branches（合并后自动删分支）」，严格先改 base 再删分支。
- **不改 base 直接合会合错分支**：上层改动会合进旧分支而不是 `master`。
- **下层用 squash / rebase 合并会导致上层冲突**：会生成新提交哈希，破坏共同祖先；所以下层一律用 `merge_method=merge`（创建合并提交）。
- **`gh pr edit` 偶发 GraphQL 报错**：改 base 或正文时可直接用 REST API（`gh api -X PATCH repos/hhh666hhh666/fit-app/pulls/<号>`）。
- **下层审阅返工需向上传递**：下层有新提交后，依次合入上层分支、跑通检查并推送，再发回复评论。
