# 项目文档

## 文档地图

从任务选择入口。业务范围、设计原因和实施进度分别维护，普通文件可从 Git 或编辑器查找。

| 任务 | 入口与用途 | 主要读者 | 核实依据 |
|---|---|---|---|
| 启动项目 | [项目首页](../README.md)介绍环境、启动与验证 | 开发者 | [开发数据库](../docker-compose.dev.yml)、[配置说明](./operations/configuration.md)、[示例变量](../.env.example) |
| 确认产品边界 | [产品定位](../PRODUCT.md)、[现行范围](./requirements/scope.md)、[领域术语](../CONTEXT.md) | 维护者、开发者 | 范围按编号维护。[原始设计稿](./requirements/产品设计稿.md)仅供追溯 |
| 开发前评审 | [RFC 索引](./rfc/README.md)查方案与讨论，[设计评审手册](./ai-workflow/handbook/design-review.md)说明何时询问和开工 | 维护者、开发者、审阅者 | 对应方案 PR、受审提交与评审评论 |
| 追溯取舍 | [架构决策索引](./adr/README.md)列出原记录及后续修订 | 维护者、审阅者 | 各条决策原文和补记 |
| 查看进度 | [待办与归档](./todo/README.md)记录问题、验收和结案结果 | 维护者 | 事项正文及[登记规则](../.agents/rules/unresolved-items.md) |
| 查版本变化 | [更新日志](../CHANGELOG.md)记录用户可见变化 | 用户、维护者 | 版本条目与应用构建时的解析规则 |
| 核对业务实现 | [接口](./design/API.md)、[数据模型](./design/数据模型.md)、[前端行为](./design/前端.md) | 开发者 | [后端](../backend/src/main/)、[前端](../frontend/src/)、[管理端](../admin/src/) |
| 维护预置数据 | [食物营养字段](./design/食物营养字段参考.md)、[动作数据导入与媒体同步](../scripts/exercise-dataset/README.md) | 管理员、开发者 | 管理端导入检查与实际数据 |
| 修改界面 | [设计说明](../DESIGN.md)、[设计技能清单](./design/设计skill清单.md) | 设计者、开发者 | [样式变量](../frontend/src/uni.scss)、[设计工具规则](../.agents/rules/design-tools.md) |
| 构建移动客户端 | [Android 原生客户端](../android-native/README.md)说明构建、安装与设备测试。[Android 壳](../android-shell/README.md)说明离线产物、加载与更新 | 开发者 | [原生构建配置](../android-native/app/build.gradle.kts)、[内置网页构建脚本](../scripts/build-apk-web.sh)及壳实现 |
| 开发与审阅 | [贡献指南](./development/contributing.md)、[协作入口](../AGENTS.md)、[三端手册](./ai-workflow/README.md)、[技能来源](./development/工作流skill清单.md) | 开发者、审阅者 | [文档维护规则](../.agents/rules/docs-with-code.md)、[收尾清单](../.agents/skills/wrap-up/SKILL.md)、[换行约定](../.gitattributes) |
| 验证改动 | [测试入口](./testing/README.md)列出命令和盲区，[分层说明](./testing/系统说明.md)解释测试选择 | 开发者、审阅者 | [持续集成工作流](../.github/workflows/ci.yml)、[审阅检查表](./ai-workflow/templates/review.md) |
| 发布与恢复 | [部署手册](../deploy/README.md)说明上线、备份、恢复与回滚，[内存策略](./operations/内存策略.md)说明资源限制 | 维护者 | [生产编排](../docker-compose.prod.yml)、[发布流水线](../.github/workflows/release.yml)、[服务器访问规则](../.agents/rules/server-ssh.md) |

## 检查入口

- 文档与密钥检查见[检查器](../scripts/ai/check-docs.mjs)。[链接检查](../scripts/check-doc-links.sh)核对相对链接和脚本路径，[待办检查](../scripts/check-todo-archive.sh)核对索引与归档。
- [模块测试检查](../scripts/check-module-tests.sh)核对测试类是否存在。[SQL 检查](../scripts/check-mapper-sql.sh)只检查注解中的特定写法。
- [主标签配置](../scripts/check-tab-config.sh)和[颜色检查](../scripts/check-hardcoded-colors.sh)核对前端约束。
- 发布前核对[版本与标签](../scripts/check-version.sh)。线上操作按部署手册确认环境、备份与恢复条件，恢复演练见[验证脚本](../scripts/restore-verify.sh)。
