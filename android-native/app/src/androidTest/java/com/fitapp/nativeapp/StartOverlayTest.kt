package com.fitapp.nativeapp

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.util.UUID

class StartOverlayTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun centerPickerRetainsTheOriginalTabAndReturnsToItsState() {
        assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        val app = (ui.activity.application as FitApplication).app
        ui.waitUntil(15000) { app.ready }
        assumeTrue(app.userId == 0L)
        runBlocking {
            withContext(Dispatchers.Main) {
                val account = app.post("/auth/register", json(
                    "username" to "native_" + UUID.randomUUID().toString().take(8),
                    "password" to UUID.randomUUID().toString().take(16)
                )) as Obj
                app.login(account)
                app.setPref("native.notes.seen", BuildConfig.VERSION_NAME.substringBefore('-'))
            }
        }
        val owner = app.userId
        try {
            for ((tab, marker) in listOf("home" to "日记", "log" to "训练日志", "profile" to "累计训练", "stats" to "全年")) {
                ui.runOnIdle { app.tab(tab) }
                ui.waitUntil(15000) { ui.onAllNodesWithText(marker).fetchSemanticsNodes().size == 1 }
                if (tab == "stats") ui.onNodeWithText("全年").performClick()
                // 对比未合并语义树中的原节点，排除用一张图片或新建页面伪装背景。
                fun source() = ui.onNodeWithText(marker, useUnmergedTree = true).assertIsDisplayed()
                val before = source().fetchSemanticsNode().id
                ui.onNodeWithContentDescription("开始训练").performClick()
                waitForPicker()
                assertEquals(before, source().fetchSemanticsNode().id)
                ui.onNodeWithContentDescription("开始训练").assertDoesNotExist()
                ui.runOnIdle { assertEquals(listOf(tab, "start"), app.stack.map { it.route }) }
                if (tab == "stats") {
                    ui.activityRule.scenario.recreate()
                    waitForPicker()
                    source()
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                } else {
                    ui.onNodeWithContentDescription("关闭").performClick()
                }
                ui.waitUntil(10000) {
                    ui.onAllNodesWithText("选择训练计划").fetchSemanticsNodes().isEmpty() && ui.activity.hasWindowFocus()
                }
                ui.runOnIdle { assertEquals(listOf(tab), app.stack.map { it.route }) }
                if (tab == "stats") ui.onNodeWithText("全年").assertIsSelected()
                else assertEquals(before, source().fetchSemanticsNode().id)
            }
        } finally {
            ui.runOnUiThread { if (owner > 0L && app.userId == owner) app.logout() }
        }
    }

    private fun waitForPicker() {
        ui.waitUntil(15000) { ui.onAllNodesWithText("选择训练计划").fetchSemanticsNodes().size == 1 }
        ui.onNodeWithText("选择训练计划").assertIsDisplayed()
        ui.onNodeWithText("自由训练").assertExists()
    }
}
