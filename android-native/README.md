# Fit App Native

[独立 Android 工程](../docs/adr/0081-native-android-client.md)使用 Kotlin、Jetpack Compose 与现有 REST 接口。包名为 `com.fitapp.nativeapp`，支持 Android 8.0（API 26）及以上。可与 [Android 网页壳](../android-shell/README.md)并存。两者独立登录，不迁移本机草稿、计数、未结束训练或缓存。

## 构建

使用 JDK 17 或 21，安装 Android SDK Platform 34 和 Build Tools 34.0.0。配置 `ANDROID_HOME` 或在本目录的 `local.properties` 指定 `sdk.dir`。Gradle 使用仓库 Wrapper，插件版本见[版本目录](./gradle/libs.versions.toml)。所有命令在本目录执行，Windows 使用 `.\gradlew.bat`。

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest
./gradlew :app:installDebug
```

默认 Debug 地址为 `http://10.0.2.2:8083/api`，从标准模拟器访问宿主机的[本地开发服务](../docs/operations/configuration.md)。本机联调应使用隔离数据库、合成账号和独立图片目录。自定义地址使用 `-PfitApi=https://test.example.org/api`，必须包含 `/api`。电脑、模拟器和测试机使用同一时区便于比较训练日期。遇到连接失败先检查模拟器到主机的网络及服务端口。

| 构建 | 用途 | APK 路径 |
|---|---|---|
| `:app:assembleDebug` | 本地开发与设备测试，允许明文访问隔离服务 | `app/build/outputs/apk/debug/app-debug.apk` |
| `:app:assembleQa` | 指定 HTTPS 服务的不可调试测试包，使用本机调试签名 | `app/build/outputs/apk/qa/app-qa.apk` |
| `:app:assembleRelease` | 指定 HTTPS 服务的未签名构建，正式签名与发布另行处理 | `app/build/outputs/apk/release/app-release-unsigned.apk` |

QA 包向构建指定的服务提交真实写入。测试时先核对地址和账号。生产签名、凭据、本地配置及安装包不入库。切换签名时系统可能要求卸载，卸载会删除尚未上传的本机数据。版本在 [app 构建文件](./app/build.gradle.kts)中独立维护。构建会检查[原生更新说明](./CHANGELOG.md)的版本顺序入口，升级前同时检查版本名、版本码与说明。

Debug 请求与诊断摘要使用 `dev`，QA 和 Release 使用应用的三段版本号。可在指定 HTTPS 地址后运行 `:app:testQaUnitTest :app:testReleaseUnitTest` 检查这两种构建的标头与诊断。测试通过本机模拟 HTTP 服务验证请求头。

## 使用与实现

- 登录时，服务端明确返回的账号或密码错误会显示在表单内。HTTP 成功响应中的业务码 1000 表示业务拒绝。服务器异常和响应无法解析时，写入操作仍需先核对结果。

- 训练日志与统计按秒数四舍五入显示分钟，详情保留秒。月度汇总和列表可以分别重试。查看日志出现加载失败时，恢复网络后重读失败的区域即可。
- 饮食记录页用日期栏翻日，点日期可选过去的日期。首次称重之前的记录只说明缺少体重。当天缺资料时可进入身体档案补全。点「每次」调整饮水步长，减号撤销所选日期最后记入的一笔。目标、食物库和当天的边吃边数入口在饮水卡下方。
- 饮食趋势图按天显示实际摄入。设置正数目标后，普通和全屏视图都会标出目标值和虚线。目标不会计入实际摄入。
- 趋势图上单指按住或横拖查看数值，双指捏合缩放、平移日期。数据足够时可显示 3 至 365 天。单指上下滑动可滚动页面。
- 食物库可以搜索食物、拍照识别和导入导出。食物详情先展示主要营养和已有的升糖指数，向下滚动可换算份量。日记编辑时横滑工具栏可插入图片和引用，切换预览不会提交草稿。

- 首页支持数据概览、经典简洁两种布局。点日期下方的饮食卡片进入饮食，点餐次快速录入，长按餐次打开边吃边数。首页样式在「我的 → 设置」即时保存到本机。
- 底栏中央哑铃打开训练，有进行中训练时点按继续、长按重新选择。返回会最小化训练。训练中点「加一组」沿用上一组的输入。要增减动作，点「编辑本次计划」，只调整当前训练。计划预览下方的「先不练」只关闭预览。删除计划需从列表进入编辑，再确认计划名称。训练结束后若结果未确认，先查日志和详情再决定是否重试。若已提示训练保存成功而汇总加载失败，重试只会重新读取这场训练。未结束会话的回收站恢复可能消耗服务端副本，先核对本机状态。
- 日记离页保留本机草稿。照片和识别共用两个上传名额，点顶部进度查看明细。失败后进度条消失，明细区分上传、识别和保存失败。如果显示“结果未确认”，先核对记录再重试，避免重复上传或再次消耗识别额度。进程退出后先核对相册、原草稿或识别历史。原图可能含定位，实况可能含声音。查看大图时在右上角保存或关闭，在下方看详情或删除。实况播放时可单独静音，静音不改变原文件。保存到设备后服务端删除不影响设备副本。
- [代码入口](./app/src/main/java/com/fitapp/nativeapp/MainActivity.kt)负责窗口、返回和页面切换。[应用容器](./app/src/main/java/com/fitapp/nativeapp/FitApp.kt)按服务、账号和登录代次管理认证、请求、Room 记录、DataStore 偏好及任务。功能分别在 `training`、`home`、`food`、`life`，共享媒体逻辑位于 `core/media`，原生视觉资源与主题在 `ui` 和 `res`。
- [设计与验收矩阵](../docs/rfc/0004-android-native.md)列出 31 个入口、非路由交互和 V1–V14。旧端无需参与原生构建。首版以同类合成记录逐页核对晴窗布局、触控、字体、动效和操作顺序。

## 测试与设备验收

先启动隔离服务和测试模拟器。使用全新安装，保证没有已登录账号。`LocalSmokeTest`、`LocalRoundTripTest` 和 `LocalDiaryPickerTest` 仅对默认地址执行，使用随机测试账号。测试会向隔离库写入训练、计划、身体、日记与照片等记录。自定义地址或已登录会跳过相应测试，请核对报告中的实际执行数。日记多图用例用三张合成图替代系统选择器的返回值，实际上传后检查原草稿回填与图片顺序。无需配置真实识别服务。

```bash
./gradlew :app:connectedDebugAndroidTest
./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.snapshots=true
```

可选截图仅用于隔离模拟器。检查计划预览和照片工具时，核对取消后计划仍在、没有开启训练，保存和删除确认取消后仍能读取测试图片。它们位于应用缓存的 `sample-*.png`，由测试账号生成，含系统栏。识别详情在没有识别记录时覆盖错误与重试界面。测试结果见 `app/build/reports`。自动化不覆盖所有手势与厂商差异。

真机复核时记录设备型号、Android 版本、密度、字体、刷新率、主题、动效和 APK 版本。优先检查以下场景。

1. 安装、登录、切账号、失效后重登和冷启动。检查登录态、草稿及媒体隔离。
2. 连续数字输入、暂停、锁屏、最小化、进程回收、结束后核对日志。试验组合动作、撤销、编辑和回收站恢复。
3. 逐餐记录、切换计量单位、跨日计数和多篇日记插图。识别请求会消耗额度，使用已授权的测试账号。
4. 小米相机、系统选图、实况视频和声音、长按切图、后台释放、保存原件及系统相册回读。不同画质分别核对。
5. 对照旧端检查首页两种布局、折叠区域、底栏和弹层，覆盖大字体、键盘避让、图表拖动和减少动效。记录可复现步骤与截图。
