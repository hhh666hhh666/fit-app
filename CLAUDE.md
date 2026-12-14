@AGENTS.md

## Claude Code 专属

- 主仓库目录保留在 `master`；任务分支在独立的 git worktree 中开发。
- 首次检出或项目技能更新后，运行 `node scripts/ai/sync-skills.mjs --skills-dir .agents/skills`，再加 `--check` 核对本地副本。同步成功后新开会话。
- 复用本地未跟踪配置文件（如 `.env`）前，先对目标路径运行 `git check-ignore` 确认仍被忽略，且不覆盖目标目录已有文件。
