@AGENTS.md

## Claude Code 专属

- 主仓库目录保留在 `master`；任务分支在独立的 git worktree 中开发。
- 新建 worktree 时，先按[工作流技能清单](./docs/development/工作流skill清单.md)补齐所需技能。安装或更新 `.agents/skills/` 后，运行 `node scripts/ai/sync-skills.mjs --skills-dir .agents/skills` 同步，再新开会话。
- 复用本地未跟踪配置文件（如 `.env`）前，先对目标路径运行 `git check-ignore` 确认仍被忽略，且不覆盖目标目录已有文件。
