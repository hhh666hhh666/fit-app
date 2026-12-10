## Antigravity (Gemini) 专属

本文件仅记录 Antigravity 本机环境与专属差异；通用协作规则由 `AGENTS.md` 自动读入。

- 技能：Antigravity 通过 `.agents/skills.json` 直接读取 `.agents/skills/`，无需复制副本。
- 复用本地未跟踪配置文件（如 `.env`）前，先对目标路径运行 `git check-ignore` 确认仍被忽略，且不覆盖目标目录已有文件。
