# API

**目的**：讲清「真实接口在哪看」与通用约定。

**读者**：对接接口或改 Controller 的人。

**真相源**：**接口清单以运行时为准**（springdoc 与各 Controller）。本文档**刻意不维护 endpoint 表**——那类清单必然与代码漂开。

## 怎么看真实接口

启动后端后打开接口文档页（路径见 `backend/src/main/resources/application.yml` 的 `springdoc` 段），或用 `/v3/api-docs` 拿原始 JSON。

## 请求诊断

启用[日志开关](../operations/configuration.md#请求诊断开关)后，API 可接收单值的 `X-Operation-Id`、`X-Client-Type` 和 `X-Client-Version`。平台取 H5、ANDROID 或 ADMIN。操作编号和请求编号均为 32 位小写十六进制。编号仅用于排查，不提供鉴权、授权或幂等保证。

受控入口替换公网请求编号。应用仅信任配置的直连代理，其他情况自行生成。允许的来源可读 `X-Request-Id`，可写的系统错误响应还可携带 `X-Error-Id`。代理拒绝、断流、外部 Agent 和旧服务端可能没有这些字段。业务信封、直接鉴权拒绝和二进制响应保持原协议。详见 [RFC 0002](../rfc/0002-logging.md)。

## 通用响应信封

所有接口统一返回同一个信封：`{ code, message, data, timestamp }`。

- `code = 0` 表示成功，其余见 `ResultCode` 枚举（后端 `common/ResultCode.java`）。
- 分页接口的 `data` 是 `PageResult`：`{ list, total, page, size }`。
- **字段名与错误码以代码为准**，本文不复制清单。

## 错误约定

- 业务失败抛 `BusinessException`（带业务码），由全局异常处理器转成信封。
- 参数校验失败统一 `400`，message 里带字段名。
- 数据库等基础设施的**瞬时**故障（如共用的 MySQL 容器正在重启）：返回 `503` 与「服务正在重启，请稍后重试」。
  写路径上的这类失败服务端**已自动重试过**（见 `common/TransientRetry.java`），走到这里说明重试也没扛过去——
  客户端重发一次即可，不必换图或改参数。
- 未预期异常统一 `500`，响应里不暴露堆栈。

## 鉴权与数据边界

- 除白名单路径外的 `/api/**` 需要 `Authorization: Bearer <token>`。
- 白名单与跨域策略见后端 `config/WebConfig.java` 的注释。
- **令牌带版本号**（[ADR 0050](../adr/0050-account-page-password-rename-and-deletion.md)）：`security/JwtInterceptor.java` 每次请求都查一次当前用户的令牌版本，对不上（改过密码）或用户不在了（注销）一律按 401 处理。老令牌不带版本，按 0 算。
- **上传大小**：单张图片上限由 `fitapp.storage.photo-max-mb` 一处配置（默认 50MB，[ADR 0051](../adr/0051-photo-limit-50mb-and-avatar.md)），超了返回 400「照片超过 50MB」；比它再大一两 MB 会在容器层被拦，返回 400「文件太大了」。原图读取接口按文件流式返回。
- ⚠️ **路由层只挡「没登录」，不挡「没有数据权限」**：越权（拿别人的 id 来读写）必须由服务端判定，并在接口层测试里断言它会失败。

## 账号接口

`/api/account`（[ADR 0050](../adr/0050-account-page-password-rename-and-deletion.md)）走登录态 JWT，字段以接口文档运行时为准。有三处要注意：

- **改用户名**（`PUT /api/account/username`）和**注销**（`POST /api/account/delete`）都要带当前密码；注销还要带一遍用户名，对不上就拒绝。
- **改密码**（`PUT /api/account/password`）返回新的 `LoginVO`：客户端要换上新令牌，旧令牌（包括本机的）随即失效。
- **注销**立刻删除这个用户在所有表里的数据和 `{photo-dir}/{userId}/` 下的全部文件，不进回收站。要删哪些表由 `AccountService.USER_TABLES` 和 `AccountDeletionMapper` 决定，新建表忘了登记会让 `AccountTablesCoverageTest` 失败。

## 头像接口

`/api/account/avatars`（[ADR 0051](../adr/0051-photo-limit-50mb-and-avatar.md)）走登录态 JWT，字段以接口文档运行时为准。有四处要注意：

- **坐标口径**：宽高与裁剪框（`x`、`y`、`size`，正方形）一律按**摆正后**的原图像素算——服务端读 JPEG 的 EXIF 方向，和浏览器显示的方向一致。出界的框会被收进图内，不报错。
- **上传**（`POST`，multipart：`file` ＋ `x`、`y`、`size`）只收 JPEG/PNG（JDK 读不了 WebP），直接设为当前头像。服务端存原图，另生成缩略图（历史列表）、预览图（裁剪框用，长边 1280）和 512×512 的裁剪结果。
- **重裁**（`PUT /{id}/crop`）覆盖这一项的裁剪结果并刷新使用时刻，于是它排到最前面并成为当前头像，不另起一条。
- **取图**（`GET /{id}/image?kind=crop|thumb|view|original`）直出二进制；删除（`DELETE /{id}`）进回收站，回收站类型是 `avatar`；`DELETE /current` 是「不用头像」。

## 照片上传与详情

餐照列表、指定餐次照片和日记相册条目新增布尔值 `motion`，仅作实况标识提示。旧服务端缺失该值时仍按实际文件播放。`info.action` 新增 `motionFallback` 表示为保护实况而回退到原件。成功压缩封面仍记 `jpeg`。现有详情和二进制接口不变。见 [ADR 0080](../adr/0080-motion-photo.md)。

[ADR 0071](../adr/0071-photo-upload-details.md)。账号设置的新增字段见 `SettingDTO`。旧客户端省略时保留已有偏好。餐照和日记的上传表单可附带 JSON 部件 `info`（`common.PhotoUploadInfo`），上传结果仍返回图片 ID。缺失、无法解析、超长或与实际文件冲突的 `info` 按未提供处理。文件类型、大小、配额和权限仍按原规则校验。详情分别通过 `GET /api/diet/photos/{id}/details` 和 `GET /api/diary/photos/{id}/details` 读取，仅限本人。`common.PhotoDetailVO` 的文件类型和大小取存储记录。没有可用的展示信息时省略 `uploadInfo`。

## 日记接口

`/api/diary`（[ADR 0044](../adr/0044-diary-markdown-photos-and-record-refs.md)）走登录态 JWT，外部 agent 令牌访问不了。有两处要注意：

- **图片读取**（`/api/diary/photos/{id}` 与 `/thumb`）直出二进制，图已删返回真实的 HTTP 404，前端据此显示「图片已删除」。
- **记录引用**（`/api/diary/refs`）解析不到的键给 `exists=false`，不报错：一篇日记里有一条引用失效很正常。

## 回收站接口

`/api/trash`（[ADR 0047](../adr/0047-trash-snapshot-table.md)）走登录态 JWT，字段以接口文档运行时为准。有三处要注意：

- **删除接口语义变了**：一次训练、日记、餐照、日记图片、身体档案、排便记录、计划、自定义动作、自建食物的删除接口都是移到回收站，不再物理删除。餐次条目、饮水和食物组合仍是物理删除。
- **恢复**（`POST /api/trash/restore`）任一条不归属则整批不动；有话要告诉主人时带 `note`；丢掉的训练带 `session`，由前端写回本机。
- **丢掉的训练**（`POST /api/trash/sessions`）按用户和开始时刻去重，重复补传算成功。

## 排便记录接口

`/api/bowel`（[ADR 0061](../adr/0061-bowel-record.md)）走登录态 JWT：`GET`（`limit`、`offset`，最近的在前）、`POST`（`kind` 为 `stool`／`urine`，`occurredAt` 不给就是现在，`bristol` 1–7 只对大便有效，`color` 1–7 只对小便有效，`note` 最多 200 字）、`PUT /{id}`（时刻、形态、备注整体覆盖，`kind` 不给就不改）、`DELETE /{id}`（进回收站，类型 `bowel`）、`GET /stats?days=`（最近几天，含今天；`0` 从第一条记录起）：每天次数、两种各自的次数／平均每天／相邻两次的平均间隔（小时）／24 个钟点分布，以及大便形态 1–7 型、小便颜色 1–7 档的分布（`bristol`、`color`）。外部 agent 的历史里多一组 `bowel`。

## 食物库接口

`/api/foods`（[ADR 0056](../adr/0056-food-search-ranking-and-aliases.md)、[ADR 0057](../adr/0057-food-image.md)）走登录态 JWT，字段以接口文档运行时为准。有三处要注意：

- **搜索与排序**：`q` 里的字按顺序出现在名字或别名里就算命中；`q` 全是字母时，名字或别名的拼音首字母连着包含它也算命中（`zr` → 猪肉，[ADR 0058](../adr/0058-food-search-two-tiers-and-pinyin-initials.md)）。排序由服务端决定（两档：完全一样／其余命中 → 收藏 → 本人最后一次记进餐里的时间 → 自定义优先 → 名称、id；[ADR 0064](../adr/0064-food-order-by-last-used.md)）。食物多一个 `cookState`（`raw`／`cooked`／null，[ADR 0063](../adr/0063-food-per100-truth-cook-state-and-list-row.md)），JSON 导入导出里叫 `cook_state`；标签识别（`POST /api/foods/recognize`）读到按份印的标签时，草稿顺带给 `portionGrams` 和 `portionLabel: "1份"`。`GET /api/foods/count` 用同一个筛选条件。管理端列表的 `q` 同样认首字母。
- **别名**：新建和编辑都带 `aliases`（字符串数组，也收一个分隔好的串），服务端负责拆分、去重和校验（最多 10 个，每个不超过 16 字），编辑是整体覆盖，不给就清空。新建时可以带 `copyImageFrom`，把那条食物的图片复制过来（「复制为自定义」用）。
- **图片**：`POST /api/foods/{id}/image`（multipart：`file` ＋ 可选 `x`、`y`、`size`，口径同头像）只收 JPEG/PNG，只限自建食物；`DELETE` 同路径去掉图片（不进回收站）；`GET /api/foods/{id}/image?kind=thumb|full` 直出二进制，没有图时返回 404。列表里的 `imageKey` 是图片版本号，换图就变。

餐照接口按 id：`/api/diet/photos/{id}` 与 `/thumb`，某一餐的列表是 `/api/diet/photos/of-meal`（[ADR 0045](../adr/0045-meal-photos-multiple-per-meal.md)）。

记一餐的 AI 识别（[ADR 0052](../adr/0052-meal-ai-recognition-temporary-entry.md)）：`POST /api/food-recognition/meal` 照片进、临时食物草稿出，不落库，营养是每 100、`grams` 是这一份的量（照片没估出重量时服务端兜底 100，并带 `gramsGuessed: true`——这时营养其实是整份总量）；`POST /api/diet/meals/custom` 记一条临时条目（营养按每 100 传，钠可空），条目的 `foodId` 为空。条目返回都多带 `sodium`，老条目为 `null`。

临时条目的改名与复用（scope #48，2026-11-21）：条目多带 `temporary`（＝`foodId` 为空，含来源食物已删的条目）。`PUT /api/diet/meals/{id}` 改成「给了哪项改哪项」：`grams`、`name` 都可选，`name` 只有临时条目能改，否则 400。`GET /api/diet/picks?q=&limit=` 是记一餐弹层的列表：每行是 `{type: food, food}` 或 `{type: temp, temp}`，`temp` 是近 30 天吃过的一种临时条目（名字和每 100 营养一样的合成一种，带上次份量 `grams`、次数 `count`、最近日期 `lastDate`），和食物按同一套规则排好（两档 → 收藏 → 最后一次记进餐里的时间 → 自定义，临时条目算自定义、不能收藏；[ADR 0064](../adr/0064-food-order-by-last-used.md)）。再记一条走 `POST /api/diet/meals/custom`。

时刻与饮水明细（[ADR 0059](../adr/0059-water-per-drink-and-entry-time.md)，2026-11-21）：加条目的三个接口（`/meals`、`/meals/custom`、`/meals/batch`）和 `PUT /meals/{id}` 都收可选的 `time`（`HH:mm`）；不给时服务端兜底——记今天用北京时间的当前钟点，补记按餐次（早 8、午 12、晚 18，加餐用当前钟点）。前端一律自己带上本机时刻。条目返回带 `time`，当日总览的每餐带 `firstTime`，`items` 按时刻排。饮水改成一笔一笔：`POST /api/diet/water/drinks`（`date`、`ml`、可选 `time`）、`PUT`／`DELETE /api/diet/water/drinks/{id}`；当日总览的 `water.drinks` 是当天每一笔。老接口 `POST /api/diet/water {date, delta}` 仍在（首页卡用）：正数＝记一笔，负数＝撤掉当天最后记的那一笔，返回当天合计。

三餐一餐一个时刻、时刻可清除（[ADR 0062](../adr/0062-main-meal-single-time-and-clearable-time.md)，2026-11-23）：往早午晚三餐加条目时，这一餐已有条目就跟着这一餐的时刻（传来的 `time` 不用），空的一餐才按 `time` 或默认规则。`PUT /api/diet/meals/time {meal, date?, ids?, time}` 改时刻：三餐给 `date`＋`meal` 整餐一起改，加餐给 `ids`（只能全是加餐条目，否则 400）；`time` 为 null＝清除；返回改过的条目。`PUT /meals/{id}` 与 `PUT /water/drinks/{id}` 多一个 `clearTime: true`；三餐条目改 `time` 或清除＝整餐一起。

常用份单位与边吃边数（[ADR 0066](../adr/0066-portion-unit-and-entry-row.md)、[ADR 0067](../adr/0067-eat-and-count.md)，2026-11-23）：食物的 `portionLabel` 只存单位（「个」）。`POST /api/diet/meals` 与 `PUT /api/diet/meals/{id}` 多收一对可选的 `portionUnit`／`portionGrams`——按份记时成对给，条目冻结单位与一份多少 g；`PUT` 只给 `grams` 不给这对＝按克改，条目上的份数快照清掉。条目返回多带 `portionUnit`、`portionGrams`（按克记为空），当日总览的条目还带来源食物现在的 `imageKey`、`cookState`。`POST /api/diet/meals/counted` 是边吃边数吃完了：`date`、`meal`、`time`（开始那一刻）＋ `items[]`，每项给 `foodId`，或给临时条目的 `name` 与每 100 的 `kcal/protein/fat/carb/sodium`，再加 `grams`、`portionUnit`、`portionGrams`；一次事务落成几条普通条目。`POST /api/diet/picks/hide`（`name` ＋ 每 100 营养）把一种吃过的临时条目从记一餐列表里移除，已经记下的不动，之后又记了一样的会重新出现。`GET /api/account` 多带 `admin`，App 只拿它决定更新日志显示不显示开发细节（[ADR 0068](../adr/0068-in-app-changelog.md)）。

> 加餐建议：`GET /api/diet/snack-suggestion` 随加餐弹层打开查询，返回候选食物及最近一次份量，或空值。批次和份量口径见 [ADR 0070](../adr/0070-repeat-snack-suggestion.md)。三餐写入省略时刻时的默认值见 [ADR 0069](../adr/0069-main-meal-time-prefill-window.md)。

识别前的提示词与多轮纠正（[ADR 0060](../adr/0060-meal-recognition-hint-and-follow-up.md)，2026-11-21）：`POST /api/food-recognition` 与 `/meal` 都多收一个可选的 `hint`（拍照前的提示词，最多 500 字，接在 prompt 后面）。`/meal` 还收 `history`（JSON 串：前面的对话 `[{role, content}]`，`assistant` 是模型上一轮的原样输出、`user` 是主人的回复，交替、由 `assistant` 开头）和 `reply`（这一轮的回复）；有 `history` 就必须有 `reply`。照片每轮都重新上传，服务端不存照片也不存对话。草稿多带 `questions`（AI 拿不准的大白话问题，最多 5 条）、`output`（这一轮的原样输出，前端下一轮放进 `history`）与 `round`。每一轮单独记一条用量流水，带 `round` 与 `note`。

识别明细（[ADR 0053](../adr/0053-recognition-log-detail.md)）：`GET /api/food-recognition/logs` 分页列表不带 `rawOutput`、`requestJson`、`responseJson`；`GET /api/food-recognition/logs/{id}` 给一条的全部字段，外加 `price`（价格估算，只算 DeepSeek，按北京时间峰谷，[ADR 0054](../adr/0054-recognition-price-deepseek.md)），不是自己的返回 404。`GET /api/food-recognition/stats?range=all|month|week`（缺省或不认识的值按 `all`）给用量统计：合计（次数／成败、token 分项、估算金额及高峰／空闲拆分、未计价次数与 token）、平均每次、缓存命中率、`byModel`／`byKind` 分组、`daily` 逐日序列（没记录的天为 0）、放假表没覆盖的年份；金额按记录逐条估算后合计，时间按请求发出的时刻、北京时间划分。

## 数据空间

`/api/admin/space` 下每次请求均校验当前管理员，响应禁止缓存。原有查询接口的单次跨度与数据保留时间独立。请求体无法解析或截止日期无效时返回业务码 400。

| 接口 | 约定 |
|---|---|
| GET 根路径 | 返回采样时间、本站 MySQL 基表的数据与索引分配字节及估计行数、图片和当前日志目录的文件数、字节数及所在卷可用字节和总字节 `total`。`history` 为日志卷近 30 天按北京时间每日首次采样的日期 `day` 和已用字节 `used`，缺失天跳过。`limiting` 标明访问统计是否处于低空间保护。不可读目录为空，不返回路径。 |
| POST `/preview` | 提交 `category` 和北京时间 `before`（YYYY-MM-DD，不含当天，最晚明天）。返回一次性 `ticket`、本批 `count`、是否还有更多 `more`、归档字节 `fileBytes`。每批最多 5000 项，每位管理员仅最近一次预览有效，5 分钟过期。 |
| POST `/clean` | 提交 `ticket` 和 `confirmation`（必须为“永久删除”）。仅删除预览选中的仍符合条件的记录或归档，返回 `removed` 与 `skipped`。确认无效返回业务码 409，需重新预览。 |

`TRAFFIC` 按访问时间，`ERRORS` 和 `AUDIT` 按写入时间，`EMPTY_GROUPS` 按最后发生时间且须无明细。数据库按时间与主键排序。`ARCHIVES` 仅选截止时刻前已完整结束的 UTC 日压缩归档，先按归档日期、再按文件名升序取一批。类别以外的表、文件路径和主键不能作为清理目标。

## 日志中心接口

`/api/admin/logs` 下所有接口先查令牌和当前管理员权限，响应禁止缓存。请求使用 JSON，时间范围为 Unix 毫秒，含起点不含终点。查询终点最多容许客户端时钟快 30 秒，实际查询截至服务端当前时刻，仍按原区间校验跨度。仅在请求体传诊断编号。业务码 409 要求刷新后重新决定，503 表示功能关闭或降级。

| 方法和路径 | 请求和结果 |
|---|---|
| GET `/overview` | 北京时间当天已覆盖区间的请求、异常、慢请求和逐小时异常次数。停采返回缺测 |
| GET `/status` | 采集、磁盘、客户端上报开关 `receive`、两类巡检与本进程索引丢弃摘要。巡检时间用 Unix 秒。取消留期字段，索引暂停时仍可读取健康摘要。 |
| POST `/errors` | `start,end` 最多 14 天。可选 `source,server,client,type,route,state` 等值筛选。`page` 从 1 开始，`size` 默认 50、最大 100。返回匹配次数、累计次数、最近匹配及当前版本。加 `group` 返回该组白名单明细，复制前重新请求。兼容字段 `evicted` 恒为 0 |
| POST `/state` | 仅收 `group,state,revision`，目标状态为 `PENDING`、`RESOLVED` 或 `IGNORED`。必须带 Bearer、唯一可信 Origin，存在 Sec-Fetch-Site 时必须为 same-origin |
| POST `/requests` | `kind` 取 TRACE、ERROR 或 OPERATION，`id` 为完整编号，`start,end` 按写入时间，最多 24 小时。返回访问终态，操作编号主体不明或扫描不全返回 UNVERIFIED。另有 OK、PARTIAL、BUSY、TIMEOUT |

## 管理端接口

`/api/admin/**`（[ADR 0048](../adr/0048-admin-console-and-preset-archive.md)）给 `admin/` 管理端用，走登录态 JWT，字段以接口文档运行时为准。有四处要注意：

- **鉴权多一道**：JWT 之后由 `security/AdminInterceptor.java` 查当前用户的管理员标记，不是管理员返回业务码 403「没有权限」（HTTP 仍是 200）。每次请求都查库，改了标记立即生效。
- **预置项下架**：预置的删除就是下架，`POST .../archive` 和 `.../unarchive` 都收 `{ ids }`，批量里混进非预置的 id 就整批拒绝。重新上架会清掉所有用户对它的隐藏。
- **导入分两步**：`POST /api/admin/foods/import/preview` 只预检不写库，`POST /api/admin/foods/import` 重新预检一遍再在一个事务里写入；两者返回同一种结构（新增数、更新数、无效清单）。格式与 `GET /api/admin/foods/export` 一致，和 App 自建食物的 JSON 只多了 `id`、`category` 两个键（读取逻辑共用 `FoodJsonReader`）。
- **动作资料与动图**（2026-11-11，[ADR 0055](../adr/0055-exercise-dataset-and-media.md)）：`GET /api/exercises/{id}` 给动作详情（含资料，自定义动作资料为空）；`GET /api/exercises/{id}/media?kind=gif|thumb` 直出动图或缩略图二进制（不走 Result 信封，要登录，没有文件按 404 语义返回）；`GET /api/exercises/count` 给动作库可见数。管理端多了 `GET /api/admin/exercises/export`、`POST /api/admin/exercises/import/preview`、`POST /api/admin/exercises/import`，请求体同预置食物导入（`{text}`）。
- **食物别名与图片**（2026-11-15，[ADR 0056](../adr/0056-food-search-ranking-and-aliases.md)、[ADR 0057](../adr/0057-food-image.md)）：管理端食物的增改、导入导出都带 `aliases`（字符串数组，也收一个用顿号分隔的串）；列表的 `q` 同时搜名字和别名。`POST`／`DELETE /api/admin/foods/{id}/image` 设或去掉预置食物的图片（multipart 的 `file`，不给裁剪框就居中截取），`GET` 同路径直出图片供预览。
- **App 这边的变化**：食物和动作列表多了 `archived` 字段，只会出现在用过它的人看到的已下架预置上；对这类预置调 `DELETE /api/foods/{id}` 或 `DELETE /api/exercises/{id}` 是对自己隐藏，回收站类型是 `preset_food`／`preset_exercise`。

## 外部 agent 取数接口

面向外部调用方的只读接口（[ADR 0043](../adr/0043-external-agent-read-api.md)），有几处与上面的约定不同：

- **文档**：外部调用方拿不到本仓库，所以这组接口有一份随后端发布的说明，真相源在 `backend/src/main/resources/agent/agent-api.md`，运行时由 `GET /api/agent/docs` 提供。**改这组接口要同改它。**
- **鉴权**：只认 agent 令牌，不认登录态 JWT；反过来 agent 令牌也访问不了 App 的接口。令牌的生成与吊销（`/api/agent/token`）走 JWT。
- **失败响应**：令牌校验失败返回真实的 HTTP 401（App 的接口是 HTTP 200 ＋ 业务码）；其余错误与全局约定一致。
- **空值**：null 字段明确写出，不像全局配置那样省略。
- **`history` 是流式写出的**：中途失败时状态码已发出，响应是残缺的 JSON，所以写出时关掉了 Jackson 的自动补全括号（见 `AgentDataService`）。

### 客户端异常与必要审计

登录后向 `POST /api/diagnostics/client` 发送不超过 32 KiB 的 JSON，前后端分别启用。`id` 为单次事件随机生成的 32 位小写十六进制编号。`type` 仅取 RENDER、SCRIPT、UNHANDLED_REJECTION，`version` 为构建版本，`route` 与 `actions` 只收[固定标识](../../backend/src/main/java/com/example/fitapp/diagnostics/ClientReports.java)，最多 20 步。`frames` 最多三项，每项只收 module、asset、line、column。版本清单外的产物拒收，未登记时只接受空数组。每账号每自然分钟 5 次，实例总计 100 次。成功仅表示入队，超限返回业务码 429，暂停或队列满返回 503。失败不重试。

异常查询来源支持 SERVER 与 CLIENT，客户端详情附脱敏操作摘要，敏感操作无栈。启用审计后，日志中心各查询须在返回前记录类别，状态变更与审计同事务。审计失败拒绝返回摘要或回滚变更。

## 访问分析与安全中心

- 用户端 POST `/api/traffic/public` 上报匿名访问，POST `/api/traffic/view` 要求有效 JWT。字段为 32 位小写十六进制 `visitor`、固定路由 `page`、来源主机名 `source`、设备时区 `zone` 和心跳标记 `pulse`。心跳只更新最近出现时间。用户端只发送不超过 80 字符且仅含英文字母、数字、连字符和点的外部来源主机名，其他来源传空串，计为直接访问。每实例每分钟最多接纳 4096 个来源 IP，已接纳的 IP 各有 120 次额度。超限返回业务码 429。上报失败不重试。
- GET `/api/admin/analytics?days=30` 返回浏览、活跃、注册、趋势和分布。所有时段含北京时间今天，仅支持 7 或 30 天。在线按最近 5 分钟的访客去重。活跃新用户是时段内注册且有登录态浏览的账号。次日和 7 日留存分别统计注册后第 1 和第 7 个自然日回访的账号，仅纳入采集期内注册且观察日已结束的样本。没有访问事件时，两组留存的可观察账号数和回访数均为零，页面显示暂无样本。各分布最多 50 项。功能排行按成功新建请求计次，按计划训练单列现存记录。
- GET `/api/admin/analytics/performance?days=7` 按接口模板统计次数、非零结果、平均与最大毫秒数、至少 1 秒的请求数。排除统计上报、诊断、分析、安全中心、日志中心及数据空间接口。
- POST `/api/admin/security/query` 接受 `tab`（logins、audit、alerts、access、blocks）、可选精确 `ip`、`days` 和上页返回的 `next` 作为 `before`。每页最多 50 条，返回当前来源 `current`。黑名单不限时段，可省略 `days`，其他查询须传 7 或 30。异常按同一来源每 10 分钟固定窗口归组，满足登录失败至少 5 次、记录至少 120 条、命中黑名单任一条件即展示。操作审计覆盖管理请求与非登录的业务写入尝试。
- POST `/api/admin/security/block` 接受 `ip` 和布尔 `blocked`。查询与封禁会去掉地址两端的空白，仅支持完整 IPv4 或 IPv6。IPv4 各段取 0 至 255，拒绝前导零，IPv6 中的点分尾段同样校验。封禁与解封同时写入审计。拒绝封禁当前来源。命中后 API 返回 HTTP 403，静态文件不受影响。

管理接口逐次检查管理员权限，响应禁止缓存。数据范围见[访问事件](./数据模型.md#访问事件与黑名单)。

## Android 原生更新

[只读控制器](../../backend/src/main/java/com/example/fitapp/module/nativeupdate/UpdateController.java)默认不提供下载，配置见[运行配置](../operations/configuration.md)。两个请求均要求当前用户 JWT、密码登录时取得的本代 `updateEpoch`、有效邀请映射和当前受众资格。注册和改密换发的令牌不补发此声明。无资格不改变业务登录状态。拒绝时沿用业务 401，缺少邀请为 403，暂停或证据损坏为 503。

- `GET /api/native-updates/stable` 返回 `Result`。成功的 `data` 是含 `keyId`、`payload`、`signature` 的信封。无现行包时缺失或为空值表示暂无可用版本。空对象和残缺签名均无效。字段、编码、时钟和限长规则见 [RFC 0005 第 6 节](../rfc/0005-native-updates.md)。
- `GET /api/native-updates/stable/{sequence}/apk` 只返回当前单 APK，固定媒体类型 `application/vnd.android.package-archive` 和字节长度。无效序号返回 400，已撤下或被替换的版本返回 404。拒绝范围请求，超出并发限额返回 429。传输中断后重新验证，禁止拼接错误体或接续旧版本。
- 禁止重定向、自动重试、共享缓存、响应体日志和 URL 凭据。用户拒绝安装可继续使用原版。已开始传输的内容无法远程收回，提交系统安装器前还须重新获取现行清单。
