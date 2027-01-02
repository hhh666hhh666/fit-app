---
type: guide
status: active
updated: 2027-01-02
---

# 本地验证与普通 PR

在任务工作树根目录使用 Node.js 22.12 或更高版本、Git 和 Bash。Windows 使用 Git for Windows 自带的 Bash。各工程的工具要求见[测试说明](../../testing/README.md)，发 PR 还需已登录的 GitHub CLI。脚本不安装系统工具。

## 核对范围

```bash
git fetch origin master
node scripts/ai/preflight.mjs --base origin/master
git status --porcelain
git diff
git diff --cached
git diff origin/master...HEAD
```

[预检](../../../scripts/ai/preflight.mjs)输出 JSON，列出分支、完整提交号、共同祖先、已暂存、未暂存、未跟踪文件和建议验证的工程。默认基线是本地 `origin/master`。`baseUpToDate` 表示基线是否已包含在当前分支中。核对完整差异后，按路径暂存本次任务文件。还有未暂存或未跟踪文件时 `tree` 为空，脚本不会代为暂存、清理或覆盖文件。

## 执行检查

```bash
node scripts/ai/verify.mjs
```

[统一验证](../../../scripts/ai/verify.mjs)最多并行四组任务。每次验证覆盖文档检查器与工作流回归测试、增量密钥、链接、归档、模块测试、注解 SQL、硬编码颜色和主导航检查。前端工程各自先按锁文件安装依赖，再按顺序检查类型、执行适用单测和构建。后端运行 Maven 单测。原生 Android 使用 Gradle Wrapper 运行单元测试、Lint 和 Debug 构建，设备测试按[工程说明](../../../android-native/README.md)另行执行。本地与 PR 共用[工程范围规则](../../../scripts/ai/preflight.mjs)。根目录的 `CHANGELOG.md` 触发用户前端，管理端引用的营养字段、诊断代码、样式、站点图标与字体触发两个前端。前端反代配置、跨工程、脚本、CI、可执行技能和未知路径均检查四个工程。

- 对照[审阅检查表](../templates/review.md)核实实际影响。影响超出路径判断时加 `--all` 扩大到四个工程。按需另验文档解析、交互、数据库迁移、部署及日志回归。脚本未覆盖的检查按原命令补齐。
- 独立审阅使用 `--fresh`，指定其他基线可传 `--base <引用>`。在干净的受审提交核对完整差异，按[共用账号流程](pr-comments.md)检查评论和未解决线程。
- 成功返回任务名、退出码、耗时（毫秒）和必要警告。失败返回非零退出码与日志末尾，按失败项单独复跑可看完整日志。失败后不再启动新任务，已在运行的任务会收尾。

### 同一会话复用

Codex 默认读取 `CODEX_THREAD_ID`。其他客户端在同一会话内给验证和发 PR 命令传相同的 `--session <本次会话唯一标识>`，新会话换新标识。缺少标识时完整运行。`--fresh` 禁用读写复用并清除当前会话旧记录。

记录保存在当前工作树的 Git 元数据目录，包含指纹和通过项目的名称、耗时、退出码及警告数量。仅在全部通过后写入。`recorded` 表示已写入，`reused` 表示使用上次结果。复用时各项耗时来自原验证，顶层 `ms` 是本次命令耗时。

- 对比工作树、分支、基线、暂存树、命令、运行环境、工具版本和本地覆盖配置。提交前后文件树相同可复用，基线或受控文件变动后整套重跑。
- 依赖指纹核对安装目录的文件清单、大小和时间等元数据。无法读取、使用非标准依赖目录或有未覆盖的环境变化时用 `--fresh`。不要跨会话共享记录、并发修改同一工作树，或用复用结果替代独立审阅与远端 CI。

## 创建草稿 PR

先取得发 PR 授权。按[贡献指南](../../development/contributing.md)核对差异和验证证据，把原因、改动、验证、执行方、审阅安排及风险写入工作树外的 UTF-8 正文文件。`{{HEAD}}` 会替换成完整提交号。也可以使用 `--body-file -` 从标准输入读取。

```bash
node scripts/ai/create-pr.mjs --tree <已核对的tree> --message "feat: 提交说明" --title "PR 标题" --body-file <正文文件>
```

[创建命令](../../../scripts/ai/create-pr.mjs)默认只预演。`tree` 取自暂存后预检或验证结果。已提交且无暂存改动时可省略 `--message`。沿用验证时的 `--all` 和会话标识。核对预演结果后追加 `--apply`，脚本刷新基线、调用统一验证、提交已暂存内容、按完整提交号推送并创建面向 `master` 的草稿 PR。不会强推、合并或发布。基线落后时先复核差异并按项目流程处理，脚本不自动变基。

提交或推送成功后若后续步骤失败，先检查本地提交和远端分支，再用同一文件树重试。已有同源同目标的开放 PR 时保留其标题、正文和草稿状态，另按[交接流程](pr-comments.md)说明增量。叠加 PR 使用[专门流程](stacked-prs.md)。

## 等待远端结果

创建后先告知 PR 链接。也可以在创建命令追加 `--watch`，脚本会先向标准错误输出链接，再等待。单独[等待 CI](../../../scripts/ai/watch-ci.mjs)时使用以下命令。

```bash
node scripts/ai/watch-ci.mjs --pr <编号> --head <完整提交号>
```

按[当前工作流](../../../.github/workflows/ci.yml)逐项验证同一次运行，结束时再次核对 PR 提交。缺项或仍在运行时继续等待。默认等待 1800 秒，`--timeout` 可指定秒数。工作流始终保留九个任务。仅 PR 可按[范围检查](../../../scripts/ai/ci-scope.mjs)免跑无关工程的构建步骤。等待脚本核对范围记录、工程步骤、文档守卫和原生汇总。`exemptModules` 列出整个免跑的工程，`androidChecks` 按[分流规则](../../testing/README.md#android-pr-分流)列出实际执行的 `android`（客户端）、`android_tools`（两版与 HTTPS）、`android_repair`（三版）。只免跑专项时不把 Android 列入免跑工程。主干推送和发布前检查要求三组全量执行。任务失败、整项跳过、漏跑、取消、超时、提交变化或状态不明确均返回非零退出码。检查失败任务的链接和日志，提交变化后重新核对最新差异、审阅意见和 CI。
