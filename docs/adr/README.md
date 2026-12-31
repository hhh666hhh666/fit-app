# ADR 目录

架构决策记录（ADR）保留决策时的约束、备选方案和后果。每份记录说明一项决策。现行产品边界见[产品范围](../requirements/scope.md)。

## 收录标准

新增记录必须同时满足以下三项。

1. **难以反转**。改变决定需要跨模块调整、迁移数据或承担兼容成本。
2. **约束难以从代码看出**。缺少背景时，维护者可能作出相反判断。
3. **有真实取舍**。存在可行的替代方案，需要说明选择理由与后果。

优先评估数据生命周期、架构、基础设施、安全、隐私和一致性决策。文案、按钮位置、排序和易调整的默认参数通常只需同步相关说明。涉及上述三项条件时仍应记录。

## 格式

```md
# <中文标题>

Status: accepted

<决策与原因>

## Considered Options

- <可行的备选方案及未采用原因>
- <选定方案及理由>

## Consequences

- <影响、代价和限制>
```

## 编号与修改

- 文件名使用 `NNNN-<kebab-case 标题>.md`，编号递增。新增时按[文档维护规则](../../.agents/rules/docs-with-code.md)同步索引和范围。
- 保留历史编号与原文。更正或补充时追加带日期的说明。改变结论时新建记录并链接原记录，说明整体取代或局部修订的范围。
- 引用现行决策前核对后续记录。局部修订只影响明确列出的部分。

## 决策索引

按编号保留历史与现行记录。右栏从旧记录指向后续调整，也从新记录指回原条款。除明确标为整体取代外，调整仅涉及所列内容。现行边界见[产品范围](../requirements/scope.md)，验收进度见[待办索引](../todo/README.md)。

| 记录 | 决策摘要 | 修订与补充 |
|---|---|---|
| [ADR 0001](./0001-self-use-tool.md) | 自用工具，公网部署，用户数据隔离 | — |
| [ADR 0002](./0002-android-app-uni-app-shell.md) | Android 使用 uni-app 网页与 WebView 壳 | 网页加载策略 → [ADR 0034](./0034-shell-dual-track-local-and-auto-update.md)<br>组件库选择 → [ADR 0041](./0041-design-language-qingchuang.md) |
| [ADR 0003](./0003-register-login-auth.md) | 用户名和密码注册、登录，不提供找回或验证码风控 | 改密限制 → [ADR 0050](./0050-account-page-password-rename-and-deletion.md) |
| [ADR 0004](./0004-week-schedule-driven-start.md) | 周安排保留自定义计划名与固定的「休息」语义 | 周安排的作用 → [ADR 0016](./0016-start-training-with-plan-picker.md) |
| [ADR 0005](./0005-deploy-with-quizzy-infra.md) | 独立子域，复用 quizzy 的 MySQL 与发布链路。镜像仓库变更见原文补记 | 通用服务名 → [ADR 0006](./0006-dedicated-service-name.md)<br>生产账号与建库 → [ADR 0075](./0075-application-database-account.md) |
| [ADR 0006](./0006-dedicated-service-name.md) | 专属服务名，通用别名仅限项目内部网络 | 修订 [ADR 0005](./0005-deploy-with-quizzy-infra.md)（通用服务名） |
| [ADR 0007](./0007-session-set-flow-and-target-weight.md) | 会话按计划预填，勾选仅标记完成 | 动作切换 → [ADR 0010](./0010-session-free-switch-and-early-finish.md)<br>组内顺序 → [ADR 0021](./0021-session-set-order-and-undo.md)<br>动作级共用目标 → [ADR 0027](./0027-plan-per-set-targets.md) |
| [ADR 0008](./0008-diet-logging-module.md) | 逐条记录饮食，手动设置目标 | 食物库来源 → [ADR 0009](./0009-food-preset-data.md)<br>标签识别 → [ADR 0018](./0018-food-label-photo-recognition.md)<br>照片存储位置 → [ADR 0026](./0026-photo-storage-and-backup.md)<br>消耗估算与手动目标的区别 → [ADR 0029](./0029-daily-energy-and-calorie-gap.md)<br>饭菜识别 → [ADR 0052](./0052-meal-ai-recognition-temporary-entry.md) |
| [ADR 0009](./0009-food-preset-data.md) | 引入预置食物，普通用户只读 | 修订 [ADR 0008](./0008-diet-logging-module.md)（食物库来源）<br>管理员编辑权限 → [ADR 0048](./0048-admin-console-and-preset-archive.md)<br>预置维护方式 → [ADR 0049](./0049-preset-data-source-of-truth-is-database.md) |
| [ADR 0010](./0010-session-free-switch-and-early-finish.md) | 会话中自由切换动作，完成后转到下一未完成动作 | 修订 [ADR 0007](./0007-session-set-flow-and-target-weight.md)（动作切换）<br>提前结束条件 → [ADR 0011](./0011-session-early-finish-and-leave-guard.md)<br>循环组顺序 → [ADR 0028](./0028-plan-circuit-groups.md) |
| [ADR 0011](./0011-session-early-finish-and-leave-guard.md) | 允许提前结束，零组确认后不提交 | 修订 [ADR 0010](./0010-session-free-switch-and-early-finish.md)（提前结束条件）<br>离页确认 → [ADR 0020](./0020-session-local-persistence-and-wall-clock-timer.md)<br>放弃会话的恢复 → [ADR 0047](./0047-trash-snapshot-table.md) |
| [ADR 0012](./0012-food-combo.md) | 食物组合保存固定克数，加入时读取当前营养并展开为普通条目 | — |
| [ADR 0013](./0013-photo-storage-and-quota.md) | 上传生成缩略图，账号配额由配置控制，超限提供清理入口 | 图片存储位置 → [ADR 0026](./0026-photo-storage-and-backup.md)<br>每餐单图 → [ADR 0045](./0045-meal-photos-multiple-per-meal.md)<br>删除与恢复 → [ADR 0047](./0047-trash-snapshot-table.md)<br>单图上限 → [ADR 0051](./0051-photo-limit-50mb-and-avatar.md) |
| [ADR 0014](./0014-photo-viewer-and-album.md) | 全屏缩放、翻页和按日期分组的相册 | 单图更换 → [ADR 0045](./0045-meal-photos-multiple-per-meal.md)<br>删除与恢复 → [ADR 0047](./0047-trash-snapshot-table.md)<br>相册详情 → [ADR 0071](./0071-photo-upload-details.md)<br>实况与保存 → [ADR 0080](./0080-motion-photo.md) |
| [ADR 0015](./0015-diet-trend-zoomable-timeline.md) | 饮食趋势按日期缩放与平移，绘图组件与身体趋势共用 | — |
| [ADR 0016](./0016-start-training-with-plan-picker.md) | 开始前选择计划或自由训练 | 修订 [ADR 0004](./0004-week-schedule-driven-start.md)（周安排的作用） |
| [ADR 0017](./0017-body-record-model-and-crud.md) | 体重与四围合并记录，支持编辑和删除，图表按日取最小值 | 体脂率与个人档案 → [ADR 0030](./0030-body-profile-fields-and-body-fat.md) |
| [ADR 0018](./0018-food-label-photo-recognition.md) | 营养标签由后端代理识别，缺项可补，确认后入库，照片不留存 | 修订 [ADR 0008](./0008-diet-logging-module.md)（标签识别）<br>饭菜估算限制 → [ADR 0052](./0052-meal-ai-recognition-temporary-entry.md)<br>用量明细 → [ADR 0053](./0053-recognition-log-detail.md)<br>费用显示范围 → [ADR 0054](./0054-recognition-price-deepseek.md)<br>可选提示词 → [ADR 0060](./0060-meal-recognition-hint-and-follow-up.md) |
| [ADR 0019](./0019-body-weight-unit-and-exercise-batch-delete.md) | 设备可选斤或千克，自定义动作可批量下架 | — |
| [ADR 0020](./0020-session-local-persistence-and-wall-clock-timer.md) | 会话本机保存，返回时最小化，按实际经过时间扣除暂停 | 修订 [ADR 0011](./0011-session-early-finish-and-leave-guard.md)（离页确认）<br>暂停计时 → [ADR 0022](./0022-session-pause-and-set-duration.md)<br>继续训练的入口 → [ADR 0041](./0041-design-language-qingchuang.md)<br>放弃会话的恢复 → [ADR 0047](./0047-trash-snapshot-table.md) |
| [ADR 0021](./0021-session-set-order-and-undo.md) | 组内按序完成，长按可删组或确认后级联撤回，每个动作至少一行 | 补充 [ADR 0007](./0007-session-set-flow-and-target-weight.md)（组内顺序）<br>跨动作推进顺序 → [ADR 0028](./0028-plan-circuit-groups.md) |
| [ADR 0022](./0022-session-pause-and-set-duration.md) | 暂停冻结计时和录入，组次净用时排除暂停，详情中可编辑 | 补充 [ADR 0020](./0020-session-local-persistence-and-wall-clock-timer.md)（暂停计时） |
| [ADR 0023](./0023-volume-metric-scope-and-display.md) | 仅累计力量容量，比较时说明基准，有氧除外 | 首页上次训练卡的指标 → [ADR 0033](./0033-home-last-workout-metric.md) |
| [ADR 0024](./0024-pr-definition-heaviest-set.md) | 力量动作的个人纪录按重量优先、同重比次数判定，有氧除外 | — |
| [ADR 0025](./0025-cardio-metric-and-floors.md) | 有氧按动作定义成绩，爬楼按层数记录 | 计划层数 → [ADR 0031](./0031-plan-set-floors.md) |
| [ADR 0026](./0026-photo-storage-and-backup.md) | 图片存文件系统，数据库保留元数据。每日备份数据库、快照图片，保留异地副本与恢复演练 | 修订 [ADR 0008](./0008-diet-logging-module.md)（照片存储位置）<br>修订 [ADR 0013](./0013-photo-storage-and-quota.md)（图片存储位置） <br>[ADR 0079](./0079-log-health.md) 修订恢复校验基准 |
| [ADR 0027](./0027-plan-per-set-targets.md) | 每组各设次数与重量，组数取目标行数 | 修订 [ADR 0007](./0007-session-set-flow-and-target-weight.md)（动作级共用目标）<br>逐组目标类型 → [ADR 0031](./0031-plan-set-floors.md) |
| [ADR 0028](./0028-plan-circuit-groups.md) | 循环组轮流执行，轮数取最大组数，严格按序推进。修订统一 A–I 组号，见[范围第 63 条](../requirements/scope.md#已定范围与约束) | 补充 [ADR 0010](./0010-session-free-switch-and-early-finish.md)（循环组顺序）<br>修订 [ADR 0021](./0021-session-set-order-and-undo.md)（跨动作推进顺序） |
| [ADR 0029](./0029-daily-energy-and-calorie-gap.md) | 基础代谢乘生活活动系数，加手填训练消耗。缺口与盈余不带正负号 | 补充 [ADR 0008](./0008-diet-logging-module.md)（消耗估算与手动目标的区别）<br>最新体重的取值日期 → [ADR 0042](./0042-daily-energy-weight-as-of-date.md) |
| [ADR 0030](./0030-body-profile-fields-and-body-fat.md) | 体脂率仅记录。身高、出生日期、性别和生活活动档另存个人档案 | 补充 [ADR 0017](./0017-body-record-model-and-crud.md)（体脂率与个人档案） |
| [ADR 0031](./0031-plan-set-floors.md) | 爬楼支持逐组设层数，按动作类型保留目标 | 补充 [ADR 0025](./0025-cardio-metric-and-floors.md)（计划层数）<br>补充 [ADR 0027](./0027-plan-per-set-targets.md)（逐组目标类型） |
| [ADR 0032](./0032-plan-card-preview-before-start.md) | 点击计划卡先预览再开练，编辑入口保留在右上角 | — |
| [ADR 0033](./0033-home-last-workout-metric.md) | 首页上次训练卡显示爬楼总层数，底部显示手填消耗与时长 | 修订 [ADR 0023](./0023-volume-metric-scope-and-display.md)（首页上次训练卡的指标） |
| [ADR 0034](./0034-shell-dual-track-local-and-auto-update.md) | 本地产物优先，后台获取更新，下次启动生效 | 修订 [ADR 0002](./0002-android-app-uni-app-shell.md)（网页加载策略） |
| [ADR 0035](./0035-client-cache-and-invalidation.md) | 按域缓存，写后失效，无定时过期。主页面下拉刷新，图片按字节淘汰 | 缓存持久化 → [ADR 0036](./0036-cold-start-cache-persistence.md)<br>主页面生命周期 → [ADR 0038](./0038-tabbar-switchtab-keepalive.md) |
| [ADR 0036](./0036-cold-start-cache-persistence.md) | 小接口快照与照片可跨启动复用，启动不静默校验，构建版本变化时失效 | 修订 [ADR 0035](./0035-client-cache-and-invalidation.md)（缓存持久化） |
| [ADR 0037](./0037-tab-switch-transition.md) | 切页传递方向信号，底栏固定 | 导航方式 → [ADR 0038](./0038-tabbar-switchtab-keepalive.md)<br>单页入场 → [ADR 0039](./0039-view-transition-tab-slide.md)<br>入场与离场方式 → [ADR 0040](./0040-tab-slide-clone-layer.md)<br>底栏样式 → [ADR 0041](./0041-design-language-qingchuang.md) |
| [ADR 0038](./0038-tabbar-switchtab-keepalive.md) | 主标签页保活，保留滚动位置与月份 | 修订 [ADR 0035](./0035-client-cache-and-invalidation.md)（主页面生命周期）<br>修订 [ADR 0037](./0037-tab-switch-transition.md)（导航方式） |
| [ADR 0039](./0039-view-transition-tab-slide.md) | 整页快照转场（历史方案） | 修订 [ADR 0037](./0037-tab-switch-transition.md)（单页入场）<br>**已由 [ADR 0040](./0040-tab-slide-clone-layer.md) 整体取代** |
| [ADR 0040](./0040-tab-slide-clone-layer.md) | 旧页克隆层滑出，新页滑入 | 修订 [ADR 0037](./0037-tab-switch-transition.md)（入场与离场方式）<br>整体取代 [ADR 0039](./0039-view-transition-tab-slide.md) |
| [ADR 0041](./0041-design-language-qingchuang.md) | 「晴窗」浅色设计，橙色用于动作，营养素用条形。训练入口位于悬浮底栏中央 | 修订 [ADR 0002](./0002-android-app-uni-app-shell.md)（组件库选择）<br>修订 [ADR 0020](./0020-session-local-persistence-and-wall-clock-timer.md)（继续训练的入口）<br>修订 [ADR 0037](./0037-tab-switch-transition.md)（底栏样式） |
| [ADR 0042](./0042-daily-energy-weight-as-of-date.md) | 按当日结束前最后一次测量的体重计算消耗，无历史值时不计算 | 修订 [ADR 0029](./0029-daily-energy-and-calorie-gap.md)（最新体重的取值日期） |
| [ADR 0043](./0043-external-agent-read-api.md) | 专用只读令牌查询当前状态和历史，流式输出，不做增量，不限时间跨度 | 取图地址 → [ADR 0045](./0045-meal-photos-multiple-per-meal.md)<br>删除后不可见 → [ADR 0047](./0047-trash-snapshot-table.md)<br>排便记录的可见性 → [ADR 0061](./0061-bowel-record.md) |
| [ADR 0044](./0044-diary-markdown-photos-and-record-refs.md) | 日记明文保存 Markdown，可插图，实时引用记录，不进外部接口 | 无引用清理与随文删除 → [ADR 0046](./0046-diary-photos-stay-in-album.md) |
| [ADR 0045](./0045-meal-photos-multiple-per-meal.md) | 每餐多图，按图片 ID 读取和删除 | 修订 [ADR 0013](./0013-photo-storage-and-quota.md)（每餐单图）<br>修订 [ADR 0014](./0014-photo-viewer-and-album.md)（单图更换）<br>修订 [ADR 0043](./0043-external-agent-read-api.md)（取图地址） |
| [ADR 0046](./0046-diary-photos-stay-in-album.md) | 日记图片常驻相册。删除日记可选是否删除专属图片，写日记可从相册选图 | 修订 [ADR 0044](./0044-diary-markdown-photos-and-record-refs.md)（无引用清理与随文删除）<br>主动删除后的保留期 → [ADR 0047](./0047-trash-snapshot-table.md) |
| [ADR 0047](./0047-trash-snapshot-table.md) | 独立表保存删除快照，保留 30 天，恢复按原 ID 写回 | 补充 [ADR 0011](./0011-session-early-finish-and-leave-guard.md)（放弃会话的恢复）<br>修订 [ADR 0013](./0013-photo-storage-and-quota.md)（删除与恢复）<br>修订 [ADR 0014](./0014-photo-viewer-and-album.md)（删除与恢复）<br>补充 [ADR 0020](./0020-session-local-persistence-and-wall-clock-timer.md)（放弃会话的恢复）<br>修订 [ADR 0043](./0043-external-agent-read-api.md)（删除后不可见）<br>补充 [ADR 0046](./0046-diary-photos-stay-in-album.md)（主动删除后的保留期）<br>隐藏预置项 → [ADR 0048](./0048-admin-console-and-preset-archive.md)<br>头像恢复 → [ADR 0051](./0051-photo-limit-50mb-and-avatar.md)<br>食物图片恢复 → [ADR 0057](./0057-food-image.md)<br>排便记录恢复 → [ADR 0061](./0061-bowel-record.md) |
| [ADR 0048](./0048-admin-console-and-preset-archive.md) | 管理员在独立网页维护预置数据。下架后用过的人仍可查看和隐藏 | 修订 [ADR 0009](./0009-food-preset-data.md)（管理员编辑权限）<br>批量维护方式 → [ADR 0049](./0049-preset-data-source-of-truth-is-database.md)<br>预置动作导入 → [ADR 0055](./0055-exercise-dataset-and-media.md)<br>补充 [ADR 0047](./0047-trash-snapshot-table.md)（隐藏预置项）<br>补充 [ADR 0077](./0077-traffic-and-security.md) 的访问事件与安全中心 |
| [ADR 0049](./0049-preset-data-source-of-truth-is-database.md) | 预置数据以数据库为准，迁移脚本不再修改预置行，批量变更走管理端 | 修订 [ADR 0009](./0009-food-preset-data.md)（预置维护方式）<br>修订 [ADR 0048](./0048-admin-console-and-preset-archive.md)（批量维护方式） |
| [ADR 0050](./0050-account-page-password-rename-and-deletion.md) | 昵称、改用户名、修改密码后其他设备下线，注销立即删除 | 修订 [ADR 0003](./0003-register-login-auth.md)（改密限制）<br>头像历史 → [ADR 0051](./0051-photo-limit-50mb-and-avatar.md)<br>技术日志留期 → [ADR 0072](./0072-technical-log-retention.md)<br>补充 [ADR 0077](./0077-traffic-and-security.md) 的访问事件与安全中心 |
| [ADR 0051](./0051-photo-limit-50mb-and-avatar.md) | 流式写盘和降采样控制内存。头像保留原图与裁剪结果，切回历史头像需重新裁剪 | 修订 [ADR 0013](./0013-photo-storage-and-quota.md)（单图上限）<br>补充 [ADR 0050](./0050-account-page-password-rename-and-deletion.md)（头像历史）<br>补充 [ADR 0047](./0047-trash-snapshot-table.md)（头像恢复） |
| [ADR 0052](./0052-meal-ai-recognition-temporary-entry.md) | 饭菜估算或标签换算生成临时条目，不进食物库，保留钠快照 | 修订 [ADR 0008](./0008-diet-logging-module.md)（饭菜识别）<br>修订 [ADR 0018](./0018-food-label-photo-recognition.md)（饭菜估算限制）<br>多轮纠正 → [ADR 0060](./0060-meal-recognition-hint-and-follow-up.md) |
| [ADR 0053](./0053-recognition-log-detail.md) | 识别详情保留服务商、思考参数、请求信息、失败原因与模型原文，仍不保留照片 | 补充 [ADR 0018](./0018-food-label-photo-recognition.md)（用量明细） |
| [ADR 0054](./0054-recognition-price-deepseek.md) | 仅估算 DeepSeek 峰谷费用。详情单次显示，用量统计按范围逐条合计，以 ¥ 表示。小卡和列表不显示金额 | 修订 [ADR 0018](./0018-food-label-photo-recognition.md)（费用显示范围） |
| [ADR 0055](./0055-exercise-dataset-and-media.md) | 管理员导入开源预置动作，同名旧预置只补资料。动图放上传目录，登录后可读，不进仓库，保留署名 | 修订 [ADR 0048](./0048-admin-console-and-preset-archive.md)（预置动作导入） |
| [ADR 0056](./0056-food-search-ranking-and-aliases.md) | 食物名称与别名支持按字序匹配 | 四档及拼音限制 → [ADR 0058](./0058-food-search-two-tiers-and-pinyin-initials.md)<br>常用排序 → [ADR 0064](./0064-food-order-by-last-used.md) |
| [ADR 0057](./0057-food-image.md) | 方形封面保留方图与缩略图，自建图片占用配额、不进相册，随食物进回收站 | 条目行图片 → [ADR 0066](./0066-portion-unit-and-entry-row.md)<br>补充 [ADR 0047](./0047-trash-snapshot-table.md)（食物图片恢复） |
| [ADR 0058](./0058-food-search-two-tiers-and-pinyin-initials.md) | 名称或别名完全相同优先，其余命中排第二档。支持多音字拼音首字母 | 修订 [ADR 0056](./0056-food-search-ranking-and-aliases.md)（四档及拼音限制）<br>档内次数排序 → [ADR 0064](./0064-food-order-by-last-used.md) |
| [ADR 0059](./0059-water-per-drink-and-entry-time.md) | 餐次与饮水记录时刻，饮水逐笔保存，删除不进回收站 | 整餐时刻与清除 → [ADR 0062](./0062-main-meal-single-time-and-clearable-time.md)<br>今日三餐首次预填 → [ADR 0069](./0069-main-meal-time-prefill-window.md) |
| [ADR 0060](./0060-meal-recognition-hint-and-follow-up.md) | 提示词按需选用，饭菜识别可多轮纠正，照片留在设备上逐轮重发，保留手工修改 | 补充 [ADR 0018](./0018-food-label-photo-recognition.md)（可选提示词）<br>补充 [ADR 0052](./0052-meal-ai-recognition-temporary-entry.md)（多轮纠正） |
| [ADR 0061](./0061-bowel-record.md) | 排便记录可恢复，外部工具可读。原文修订将入口从身体页移至首页第二页，增加小便颜色与形态说明 | 补充 [ADR 0043](./0043-external-agent-read-api.md)（排便记录的可见性）<br>补充 [ADR 0047](./0047-trash-snapshot-table.md)（排便记录恢复） |
| [ADR 0062](./0062-main-meal-single-time-and-clearable-time.md) | 三餐各自共用一个时刻，加餐可按条或批量调整，饮水和进食时刻可清除 | 修订 [ADR 0059](./0059-water-per-drink-and-entry-time.md)（整餐时刻与清除）<br>今日三餐首次预填 → [ADR 0069](./0069-main-meal-time-prefill-window.md) |
| [ADR 0063](./0063-food-per100-truth-cook-state-and-list-row.md) | 食物按每 100 g 或 100 ml 录入，每份只读。支持生熟标记，点加号记录、点行查看详情 | 常用份与条目展示 → [ADR 0066](./0066-portion-unit-and-entry-row.md) |
| [ADR 0064](./0064-food-order-by-last-used.md) | 按最近一次保存时间排序，近 30 天限制只用于临时条目候选 | 修订 [ADR 0056](./0056-food-search-ranking-and-aliases.md)（常用排序）<br>修订 [ADR 0058](./0058-food-search-two-tiers-and-pinyin-initials.md)（档内次数排序） |
| [ADR 0065](./0065-transparent-status-bar.md) | 透明状态栏由 Android 壳向网页提供高度，统一安全区留白和深色背景图标 | — |
| [ADR 0066](./0066-portion-unit-and-entry-row.md) | 常用份分开保存单位和克数，旧标签移除数量前缀。按份记录冻结两者，餐内行显示图片 | 修订 [ADR 0057](./0057-food-image.md)（条目行图片）<br>补充 [ADR 0063](./0063-food-per100-truth-cook-state-and-list-row.md)（常用份与条目展示） |
| [ADR 0067](./0067-eat-and-count.md) | 按餐次在本机计数，一次一场，可计多种食物，吃完后批量记录，沿用开始时刻 | — |
| [ADR 0068](./0068-in-app-changelog.md) | 应用内更新日志读取 CHANGELOG.md，升级后弹一次，开发细节仅管理员可见 | — |
| [ADR 0069](./0069-main-meal-time-prefill-window.md) | 首次记录今天的三餐时按时差预填，保留已有时刻、手选和边吃边数的开始时刻 | 修订 [ADR 0059](./0059-water-per-drink-and-entry-time.md)（今日三餐首次预填）<br>补充 [ADR 0062](./0062-main-meal-single-time-and-clearable-time.md)（今日三餐首次预填） |
| [ADR 0070](./0070-repeat-snack-suggestion.md) | 加餐建议取最近两次可识别的保存批次，删除或撤销后按仍存在的条目重算 | — |
| [ADR 0071](./0071-photo-upload-details.md) | 餐照与日记图片按画质处理，符合条件的小图可直传，历史上传字段允许缺失 | 补充 [ADR 0014](./0014-photo-viewer-and-album.md)（相册详情）<br>实况封面压缩 → [ADR 0080](./0080-motion-photo.md) |
| [ADR 0072](./0072-technical-log-retention.md) | 技术日志与注销告知（原期限已修订） | 补充 [ADR 0050](./0050-account-page-password-rename-and-deletion.md)（注销）<br>由 [ADR 0073](./0073-log-error-index.md) 补充关联副本约束<br>[ADR 0074](./0074-local-recovery-binlog.md) 修订恢复日志期限与告知<br>补充 [ADR 0077](./0077-traffic-and-security.md) 的访问事件与安全中心 <br>[ADR 0078](./0078-log-space.md) 修订在线日志留存与清理 |
| [ADR 0073](./0073-log-error-index.md) | 低频异常异步入库，按留期核验结果启用，备份仅留结构 | 补充 [ADR 0072](./0072-technical-log-retention.md)（关联副本）<br>[ADR 0074](./0074-local-recovery-binlog.md) 修订本地恢复日志留期 <br>[ADR 0078](./0078-log-space.md) 修订在线日志留存与清理 <br>[ADR 0079](./0079-log-health.md) 修订索引启用与容量保护 |
| [ADR 0074](./0074-local-recovery-binlog.md) | 仅原实例本地恢复日志可按 30 天配置过期，实际清除无确定上限 | 局部修订 [ADR 0072](./0072-technical-log-retention.md) 的注销告知和 [ADR 0073](./0073-log-error-index.md) 的副本留期 <br>[ADR 0079](./0079-log-health.md) 修订索引启用与容量保护 |
| [ADR 0075](./0075-application-database-account.md) | 生产应用与 Flyway 共用本站库级账号，管理员凭据仅留宿主 | 局部修订 [ADR 0005](./0005-deploy-with-quizzy-infra.md) 的应用连接与首次建库 |
| [ADR 0076](./0076-client-audit-retention.md) | 本地恢复日志例外覆盖客户端事件及审计，注销清除在线审计行 | 修订 [ADR 0074](./0074-local-recovery-binlog.md) 的范围与告知 <br>[ADR 0078](./0078-log-space.md) 修订在线日志留存与清理 <br>[ADR 0079](./0079-log-health.md) 修订索引启用与容量保护 |
| [ADR 0077](./0077-traffic-and-security.md) | 管理端按浏览器统计、按账号分析、按 IP 管理访问 | 补充 [ADR 0048](./0048-admin-console-and-preset-archive.md)、[ADR 0050](./0050-account-page-password-rename-and-deletion.md) 与 [ADR 0072](./0072-technical-log-retention.md) <br>[ADR 0078](./0078-log-space.md) 修订在线日志留存与清理<br>[ADR 0079](./0079-log-health.md) 补充低空间时的访问统计限制 |
| [ADR 0078](./0078-log-space.md) | 在线日志与访问记录默认永久保存，管理员在数据空间手动清理 | 修订 [ADR 0072](./0072-technical-log-retention.md)、[ADR 0073](./0073-log-error-index.md)、[ADR 0076](./0076-client-audit-retention.md)、[ADR 0077](./0077-traffic-and-security.md) 的留存、淘汰和告知 <br>[ADR 0079](./0079-log-health.md) 修订索引启用与容量保护 |
| [ADR 0079](./0079-log-health.md) | 索引依据运行巡检启用，按备份时的结构演练恢复 | 修订 [ADR 0026](./0026-photo-storage-and-backup.md)、[ADR 0073](./0073-log-error-index.md)、[ADR 0074](./0074-local-recovery-binlog.md)、[ADR 0076](./0076-client-audit-retention.md)、[ADR 0078](./0078-log-space.md)<br>补充 [ADR 0077](./0077-traffic-and-security.md) 的低空间采集限制 |
| [ADR 0080](./0080-motion-photo.md) | 实况只压缩封面，整张保存到设备 | 补充 [ADR 0014](./0014-photo-viewer-and-album.md) 的播放和保存，局部修订 [ADR 0071](./0071-photo-upload-details.md) 的实况压缩与回退 |
| [ADR 0081](./0081-native-android-client.md) | Android 原生客户端独立安装和维护 | 补充 [ADR 0002](./0002-android-app-uni-app-shell.md)，保留网页壳与既有服务 |
| [ADR 0082](./0082-native-update-trust.md) | 原生签名身份、私有分发与安装恢复独立于整站发布 | 补充 [ADR 0081](./0081-native-android-client.md) |
