---
name: wrap-up
description: 复杂任务、跨模块变更、提交 PR 前或明确调用 /wrap-up 时，核对改动、文档、待办和验证结果。
---

# 收尾自检

按照 [AGENTS.md](../../../AGENTS.md) 选择适用步骤。问答和只读查询核对依据即可。

## 1. 核对范围

在任务工作树运行 `git status --porcelain`、`git diff` 和 `git diff --cached`。已提交的改动还要对照目标分支查看全部差异。区分任务改动与已有改动，避免提交无关文件。

## 2. 检查记录与引用

- 涉及 RFC 时，按[实施进度规则](../../../docs/ai-workflow/handbook/design-review.md#记录实施进度)核实各阶段的状态、日期、验收和发布证据。标记完成前核实取消项的决定与原因、相关待办的去向。对照阶段记录检查文首摘要中的状态、完成日期和上线版本，确保状态和完成日期与 [RFC 索引](../../../docs/rfc/README.md)一致。勿提前填写合入或发布结果。
- 按[待办规则](../../rules/unresolved-items.md)判断是否需要跟进。核对已有条目、索引、验收与归档状态。
- 按[文档同步表](../../rules/docs-with-code.md)核对行为变化、旧名引用和涉及的索引。涉及决策时按[收录标准](../../../docs/adr/README.md)判断是否新增架构决策记录（ADR），检查相关范围与引用。

## 3. 验证最终差异

- 文档改动核实事实，确保新文件已纳入检查。在仓库根目录运行 `bash scripts/check-doc-links.sh`，涉及待办时运行 `bash scripts/check-todo-archive.sh`。
- 代码改动运行 `bash scripts/check-module-tests.sh` 及受影响模块的测试和构建。部署或数据操作按[部署手册](../../../deploy/README.md)复核结果与恢复条件。
- 提交 PR 前按[贡献指南](../../../docs/development/contributing.md)和[审阅检查表](../../../docs/ai-workflow/templates/review.md)完成全部适用检查。提交变动后重新验证。检查失败时先定位并修复，受阻时说明原因和未验证范围。

## 4. 提交与交接

只在授权范围内提交、推送和合并。按主题组织 Conventional Commits。按[协作手册](../../../docs/ai-workflow/README.md)交接 PR，核实最新提交的完整远端检查。合并前必须取得维护者确认。

回复聚焦实际结果和未解决的风险，按任务需要附上证据、提交或 PR。
