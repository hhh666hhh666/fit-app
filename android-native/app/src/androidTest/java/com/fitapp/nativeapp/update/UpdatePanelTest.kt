package com.fitapp.nativeapp.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fitapp.nativeapp.BuildConfig
import com.fitapp.nativeapp.FitApplication
import com.fitapp.nativeapp.FitTheme
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test

/** Only synthetic view state. No discovery traffic, account, APK or system settings. */
class UpdatePanelTest {
    @get:Rule val ui = createComposeRule()
    private val target = UpdateManifest(
        applicationId = "com.example.fixture", keyId = "demo", trustEpoch = 1, sequence = 2,
        versionCode = 3, versionName = "1.1.0", minSdk = 26, apkBytes = 4L * 1024 * 1024,
        apkSha256 = "a".repeat(64), signerSha256 = "b".repeat(64), sourceCommit = "c".repeat(40),
        issuedAt = 1, expiresAt = 2, notes = "改进训练记录展示。", payloadSha256 = "d".repeat(64),
        envelopeSha256 = "e".repeat(64), apiOrigin = "https://updates.invalid"
    )
    private val actions = mutableListOf<String>()
    private var stage by mutableStateOf<UpdateScreen>(UpdateScreen.Offer(target))

    private fun render() {
        ui.setContent {
            FitTheme {
                UpdateSheet(stage,
                    close = { actions.add("close") }, retry = { actions.add("retry") },
                    download = { actions.add("download") }, permission = { actions.add("permission") },
                    install = { actions.add("install") })
            }
        }
    }

    @Test fun disabledBuildHidesEntryAndNeverBlocksTheApp() {
        assumeFalse(BuildConfig.NATIVE_UPDATES_ENABLED)
        ui.setContent {
            val app = (LocalContext.current.applicationContext as FitApplication).app
            FitTheme { UpdateEntry(app) }
            SideEffect {
                assertFalse(app.installGuard.blocked)
                assertFalse(app.installGuard.pending)
                assertNull(app.updates.screen)
            }
        }
        ui.onNodeWithText("检查更新").assertDoesNotExist()
    }

    @Test fun progressAndVerificationNeverExposeInstallation() {
        render()
        ui.onNodeWithText("v1.1.0 · 4.0 MiB").assertExists()
        ui.onNodeWithText(target.notes).assertExists()
        ui.onNodeWithText("稍后").assertHasClickAction()
        ui.onNodeWithText("下载更新").performClick()
        ui.runOnIdle { stage = UpdateScreen.Download(target, target.apkBytes / 4) }
        ui.onNodeWithText("1.0 MiB / 4.0 MiB").assertExists()
        ui.onNodeWithText("25%").assertExists()
        ui.onNodeWithText("安装更新").assertDoesNotExist()
        ui.onNodeWithText("取消下载").performClick()
        ui.runOnIdle { stage = UpdateScreen.Verifying }
        ui.onNodeWithText("正在校验更新").assertExists()
        ui.onNodeWithText("安装更新").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("download", "close"), actions) }
    }

    @Test fun returningFromSourceSettingsRequiresAnotherClickAndDenialIsRetryable() {
        stage = UpdateScreen.Ready(target, permission = true)
        render()
        ui.onNodeWithText("安装更新").assertDoesNotExist()
        ui.onNodeWithText("打开系统设置").performClick()
        ui.runOnIdle { stage = UpdateScreen.Ready(target) }
        ui.onNodeWithText("打开系统设置").assertDoesNotExist()
        ui.runOnIdle { assertEquals(listOf("permission"), actions) }
        ui.onNodeWithText("安装更新").performClick()
        ui.runOnIdle { stage = UpdateScreen.Result("当前账号没有获取更新的资格") }
        ui.onNodeWithText("安装更新").assertDoesNotExist()
        ui.onNodeWithText("重新检查").performClick()
        ui.runOnIdle { assertEquals(listOf("permission", "install", "retry"), actions) }
    }

    @Test fun unknownInstallationKeepsAllExitsReachableWithLargeText() {
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Column(Modifier.width(320.dp).verticalScroll(rememberScrollState())) {
                        InstallRecoveryControls("安装状态尚未确认", true,
                            recheck = { actions.add("check") }, cancel = { actions.add("cancel") },
                            exit = { actions.add("exit") })
                    }
                }
            }
        }
        listOf("重新核对", "取消本次安装", "退出").forEach {
            ui.onNodeWithText(it).performScrollTo().assertIsDisplayed().performClick()
        }
        ui.runOnIdle { assertEquals(listOf("check", "cancel", "exit"), actions) }
    }
}
