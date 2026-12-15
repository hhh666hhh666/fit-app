---
name: wrap-up
description: 复杂任务、跨模块变更、提交 PR 前或明确调用 /wrap-up 时，核对改动、文档、待办和验证结果。
---

# 收尾自检

按 [AGENTS.md](../../../AGENTS.md) 合并同一任务的全部适用检查。多项条件同时触发时只收尾一次。问答和只读查询核对依据即可。

## 1. 核对范围

- 在任务工作树用 `git status --porcelain`、`git diff` 和 `git diff --cached` 区分任务与已有改动，检查未跟踪文件。已提交时对照目标分支核对全部差异。
- 按实际影响只读相关规则和文档段落。同一会话中，已核实且内容、基线、依赖和环境均未变的部分可沿用结论。途中修改后复查变化及其影响，无法确认影响范围时完整复查。

## 2. 检查记录与引用

- 按[文档同步表](../../rules/docs-with-code.md)核实事实、行为变化、旧名、引用和索引。涉及决策时按[收录标准](../../../docs/adr/README.md)判断是否新增 ADR，核对范围与引用。
- 按[待办规则](../../rules/unresolved-items.md)判断是否需要跟进，核对条目、索引、验收和归档。
- 涉及 RFC 时按[进度规则](../../../docs/ai-workflow/handbook/design-review.md#记录实施进度)核实各阶段状态、日期、验收和发布证据。标记完成前核实取消决定、原因和待办去向。对照阶段记录检查文首状态、完成日期和上线版本，确保前两项与 [RFC 索引](../../../docs/rfc/README.md)一致。勿预填合入或发布结果。

## 3. 验证最终差异

- 文档改动先将新文件纳入检查，在仓库根目录运行 `bash scripts/check-doc-links.sh`。涉及待办时运行 `bash scripts/check-todo-archive.sh`。
- 代码改动运行 `bash scripts/check-module-tests.sh` 和受影响模块的测试、构建。部署或数据操作按[部署手册](../../../deploy/README.md)复核结果与恢复条件。
- 发 PR 或追加提交前，按[贡献指南](../../../docs/development/contributing.md)和[审阅检查表](../../../docs/ai-workflow/templates/review.md)对最终差异执行全部适用检查。增量复查不能替代必跑检查、独立审阅或最新提交的完整 CI。
- 保留命令退出码，成功时只取结果摘要和警告。失败或结果不明时按需展开相关日志，定位、修复并复验。受阻时说明原因和未验证范围。

## 4. 提交与交接

只在授权范围内操作，按主题组织 Conventional Commits。按[协作手册](../../../docs/ai-workflow/README.md)交接 PR。提交变化后重新核对差异、适用检查和审阅意见，按最新完整提交号逐项核实远端 CI。合并前必须取得维护者确认。

默认简报结果、异常、剩余风险和未完成项，附提交号或 PR 链接。保留交接要求的证据，省略重复过程。
