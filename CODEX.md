# Codex 专属

本文件记录 Codex 客户端的本地环境与技能加载约定；通用协作规则见 `AGENTS.md`。

- 使用 worktree 创建任务分支，对 worktree 的 Git 操作、文件编辑与测试均显式使用对应路径。
- 需要项目技能时，直接读取 `.agents/skills/<技能名>/SKILL.md`。读取上游组合技能 `grill-with-docs` 时，连带读取它依赖的 `.agents/skills/grilling/SKILL.md` 与 `.agents/skills/domain-modeling/SKILL.md`，并在新会话验证加载正常。
- 复用本地未跟踪配置文件（如 `.env`）前，先对目标路径运行 `git check-ignore` 确认仍被忽略，且不覆盖目标目录已有文件。
