package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * 未登录 MainActivity 短周期前后台往返与一次重建回归测试。
 * 仅覆盖本应用生命周期与登录表单交互，不代替已登录真机失焦复验。
 */
class FocusReturnTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun waitReady() {
        var ready = false
        var locked = false
        var userId = -1L
        ui.waitUntil(5000L) {
            ui.activityRule.scenario.onActivity { activity ->
                val app = (activity.application as FitApplication).app
                locked = app.locked
                userId = app.userId
                ready = app.ready && activity.window.decorView.hasWindowFocus()
            }
            ready
        }
        assertTrue("需要未登录且可读取状态: locked=$locked", !locked && userId == 0L)
        ui.waitForIdle()
    }

    private val selectable = isSelected() or isNotSelected()

    private fun modeTab(label: String) = ui.onNode(hasText(label) and selectable)

    private fun usernameField() = ui.onNode(hasSetTextAction() and hasContentDescription("用户名"))

    private fun assertMode(register: Boolean) {
        val active = if (register) "注册" else "登录"
        val inactive = if (register) "登录" else "注册"
        modeTab(active).assertIsSelected()
        modeTab(inactive).assertIsNotSelected()
        ui.onNode(hasText(active) and !selectable).assertExists()
    }

    private fun editUsername(expected: String, replace: Boolean) {
        val field = usernameField()
        field.performScrollTo().performTouchInput { click(center) }
        field.assertIsEnabled().assertIsFocused()
        if (replace) field.performTextReplacement(expected) else field.performTextInput(expected)
        field.assertTextContains(expected)
    }

    private fun roundTrip() {
        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        waitReady()
    }

    @Test fun loginFormStaysEditableAndKeepsModeAcrossLifecycleAndRecreate() {
        org.junit.Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        waitReady()
        assertMode(register = false)
        editUsername("demo_a", replace = false)

        roundTrip()
        assertMode(register = false)
        usernameField().assertTextContains("demo_a")
        editUsername("demo_b", replace = true)

        modeTab("注册").performScrollTo().performClick()
        assertMode(register = true)
        editUsername("demo_c", replace = true)

        roundTrip()
        assertMode(register = true)
        usernameField().assertTextContains("demo_c")

        ui.activityRule.scenario.recreate()
        waitReady()
        assertMode(register = true)
        usernameField().assertTextContains("demo_c")
        editUsername("demo_d", replace = true)

        modeTab("登录").performScrollTo().performClick()
        assertMode(register = false)
        editUsername("demo_e", replace = true)
    }
}
