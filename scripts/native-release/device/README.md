# 一次性模拟器覆盖安装

在仓库根目录运行。使用自备的空白 AVD，每轮只供本次演练使用，名称以 `fit_update_drill_` 开头。准备 JDK 21、Android SDK Build Tools 34.0.0 和支持 transport ID 的 Platform Tools，设置 `JAVA_HOME`、`ANDROID_HOME`。建议分别用 API 26、28、31、34 和当前可用高版本。绝不指定个人设备，执行期间不切换用户或并发操作目标。

1. 运行 `node scripts/native-release/drill.mjs --build --keep-apks`。保留本次终端打印的演练证书 SHA-256 和临时样本目录。目录包含 `2.apk`、`2.json`、`3.apk`、`3.json` 和异签 `3-other.apk`。证书指纹取自本次构建记录，禁止从待验文件反推。
2. 启动并解锁指定的一次性 AVD，确认只有用户 0。将下面的序列号、AVD 全名、目录绝对路径和 64 位小写十六进制指纹换成本轮参数。

```sh
node scripts/native-release/device/verify.mjs --serial emulator-5554 --avd fit_update_drill_api28 --dir "<样本目录>" --signer "<演练证书 SHA-256>"
```

脚本先校验本次演练清单、APK、来源、版本码、包名和证书。它只接受 `com.fitapp.nativeapp.updateTest` 的演练包和 `https://updates.test.invalid`。核对 AVD 全名、模拟器标志、连接编号和已有安装，包括卸载后保留的数据。前置条件不符即停止。所有写操作绑定同一条连接。

先安装 0.1.2 并冷启动。对异签 0.1.3 仅接受 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，核对原包仍在后才执行同签 0.1.3 覆盖安装并再次冷启动。实装 APK 必须与已验证文件的 SHA-256 一致。每次都核对版本和 UID。成功后输出一行 JSON 供脱敏留存。失败时保留现场，不卸载、不清数据、不授予安装来源权限。重跑须换用新的演练 AVD。

可选加上 `--smoke "<android-native/app/build/outputs/apk 的绝对路径>" --debug-signer "<独立核对的调试证书 SHA-256>"`。预先构建 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest`。额外安装同签的全新 Debug 和测试包，运行 [InstallJournalDeviceTest](../../../android-native/app/src/androidTest/java/com/fitapp/nativeapp/update/InstallJournalDeviceTest.kt) 的两项存储与清单检查及 [ArchiveSignatureTest](../../../android-native/app/src/androidTest/java/com/fitapp/nativeapp/update/ArchiveSignatureTest.kt) 的归档签名检查。调试包必须和演练包异签。单独运行 `node --test scripts/native-release/device/verify.test.mjs` 只使用模拟 ADB。

在 API 28 和 29 上分别运行带 `--smoke` 的演练。第三项将实装 APK 复制到应用私有缓存，用更新器的归档读取逻辑核对其当前签名。两档系统解析归档时需要同时传入两种签名标志，验证仍只采用 `SigningInfo.apkContentsSigners`。若归档读不到证书，即使 ADB 安装成功也要停止验收。

## 等待应用内更新完成（API 29）

在另行准备的一次性 Android 10 模拟器上，从应用内下载 0.1.3 并通过系统安装器确认时使用。原来的 ADB 覆盖安装仍以 `adb install` 返回成功为准。应用内更新时，系统可能已报告新版版本号和 APK 摘要，但尚未完成替换，过早打开的进程可能被系统终止。

1. 首装本轮 0.1.2 后、升级前，从演练包的 `dumpsys package com.fitapp.nativeapp.updateTest` 记录应用 UID。在系统确认页核对本次应用安装记录与系统活动会话的编号一致，保留该编号。只使用本轮模拟器和演练材料。
2. 在系统页确认更新后，用下列命令只读核对。将两个新增参数分别换成这次的会话号和原 UID，不能与 `--smoke` 或 `--debug-signer` 混用。

```sh
node scripts/native-release/device/verify.mjs --serial emulator-5554 --avd fit_update_drill_api29 \
  --dir "<样本目录>" --signer "<演练证书 SHA-256>" --session "<会话号>" --uid "<原 UID>"
```

3. 只在命令成功后打开应用，继续核对冷启动和业务数据。脚本复用样本签验与设备身份检查，等待指定会话进入成功的历史记录，核对实装 APK 摘要、版本、UID 后复查会话。结果中的 `polls` 为等到成功历史记录时的查询次数。此模式不安装、不启动应用、不代为确认或授权。

只读模式依赖 API 29 演练镜像的 `dumpsys package installs` 格式。还原折行后，核对所需的字段必须各出现一次且值有效。重复字段即使有一个值为空也会停止核对。轮询限 60 秒或 120 次，先到即停。设备重连、归属不明、同包并发会话、目标缺失、安装失败、结果冲突和超时均停止，保留现场核实。不要只凭等待时长或版本号判定升级成功。

## 仍须独立验证

ADB 覆盖和 UID 保持只能证明安装路径及应用身份连续。业务数据、系统确认、撤权和进程中断需按 [RFC 0005 第 8.1 节及 V08–V10](../../../docs/rfc/0005-native-updates.md#81-设备与阶段证据) 另测。默认样本的服务名不可访问，无法直接做应用内更新。

- 另用全新演练 AVD、可访问且证书受信的隔离 HTTPS 源、同一套临时信任材料和两个相邻码的演练包。先受控首装低版本，登录合成获邀账号，记下已保存草稿、偏好和训练。由隔离服务提供高版本清单和文件。
- 从「我的 → 设置 → 检查更新」下载。先拒绝来源权限，返回确认仍可用旧版。再次主动打开设置、手工同意后回到应用，确认安装时先取消。核对旧版和数据后再试，最终在系统页确认，冷启动核对新版本、更新日志、账号与记录。
- 分轮在下载中、来源设置页和复制中撤权、换版或暂停，确认末次核验拦截。分别在创建会话、写入提交标记前后、回调到达和系统确认页切换时中断应用进程，再冷启动。记录系统会话、版本、写入保护和补传次数。尚未确认终止时不得二次提交。逐项覆盖查询失败、恢复、迟到回调及长期未知时的只读和退出。不能重现的场景保留为待验证。
