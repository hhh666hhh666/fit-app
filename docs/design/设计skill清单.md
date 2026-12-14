# 设计技能清单

两项技能随 Git 检出。调用场景与设计约束见[设计工具规则](../../.agents/rules/design-tools.md)，同步和升级见[协作手册](../ai-workflow/README.md#技能与本地配置)。

## 来源

| 技能 | 上游目录 | 运行依赖 |
|---|---|---|
| [impeccable](../../.agents/skills/impeccable/SKILL.md) | [pbakaus/impeccable](https://github.com/pbakaus/impeccable) 的 `.claude/skills/impeccable/` | 缺少可用引擎时，启动器按 [VERSION](../../.agents/skills/impeccable/scripts/VERSION) 下载平台二进制 |
| [web-design-guidelines](../../.agents/skills/web-design-guidelines/SKILL.md) | [vercel-labs/agent-skills](https://github.com/vercel-labs/agent-skills/tree/main/skills/web-design-guidelines) | 每次审查联网获取最新规则，规则内容随上游变化 |

## Impeccable 的分发范围

仓库包含技能说明、`reference/`、`scripts/`、[许可证](../../.agents/skills/impeccable/LICENSE)和[第三方声明](../../.agents/skills/impeccable/NOTICE.md)。平台引擎和本地缓存不入库，项目不安装 hooks。

## 本项目的调整记录

<!-- 增删 skill、改安装范围时在这里追加一行：改动 + 理由。别改上面的历史条目。 -->

- 2026-10-22：安装范围从用户级改为项目级 `.claude/skills/`、仍不入库；补「来源」一节。理由：只给本项目用，不污染其他项目；来源此前没记，换机器时只能重新搜，且容易装到同名的第三方转载版。代价：`.claude/skills/` 是 Claude Code 的约定，CodeBuddy 等其他工具读不到（按「没装就跳过」处理）。
- 2026-10-22：删掉三个，只留 `impeccable` 与 `web-design-guidelines`。判据：**补模型能力的通用建议型 skill，模型越强越多余，还占上下文、可能盖过本项目自己的设计决定；带确定性脚本 / 外部会更新的规则 / 成型工作流的才留**。
  - `shadcn-vue`：前端是 uni-app ＋ wot-design-uni，根本没用 shadcn-vue（ADR 0002 已退役那套栈），留着只会在做 UI 时误触发。
  - `ui-ux-pro-max`：触发描述极宽、每次塞入大段内容；给的是按关键词推的行业惯例，不懂本项目口味；`--persist` 还会写出第二份设计真相，要靠规则硬拦；搜索脚本另需 Python。删掉后 `.gitignore` 里为它兜底的 `design-system/` 一并撤掉。
  - `make-interfaces-feel-better`：内容质量不错，但对当前模型新增信息很少，价值只剩一份审查清单，不值得常驻在可触发列表里。
- 2026-11-25：将项目级安装目录主口径切至 `.agents/skills/`（Antigravity 标准项目级发现目录，`.gitignore` 一并忽略、不入库），并把现有 `.claude/skills/` 下的外部 skill 同步安装过去。理由：Antigravity 自动扫描 `.agents/skills/*/SKILL.md` 而非 `.claude/skills/`；如本机同时用 Claude Code 则另保留 `.claude/skills/` 副本。
- 2026-12-14：将两项设计技能的现有版本纳入仓库，保留原有的运行时下载方式。
