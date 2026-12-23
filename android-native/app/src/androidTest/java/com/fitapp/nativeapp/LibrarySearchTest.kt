package com.fitapp.nativeapp

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class LibrarySearchTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Volatile private var composeVisible = false
    @Volatile private var keyboardHeight = 0

    private fun visible(ime: Boolean) {
        val decor = ui.activity.window.decorView
        ui.waitUntil(5000) {
            ui.runOnUiThread {
                decor.hasWindowFocus() && composeVisible == ime &&
                    (if (ime) keyboardHeight > 0 else keyboardHeight == 0) &&
                    ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == ime
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Test fun hidingKeyboardEndsSearchFocusButClearingTextKeepsEditing() {
        ui.activityRule.scenario.onActivity {
            it.enableEdgeToEdge()
            it.window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        ui.setContent {
            // Android 的窗口标记先于 Compose 的收起动画结束，等两者同步再核焦点。
            val visible = WindowInsets.isImeVisible
            val height = WindowInsets.ime.getBottom(LocalDensity.current)
            SideEffect {
                composeVisible = visible
                keyboardHeight = height
            }
            var value by remember { mutableStateOf("") }
            FitTheme { LibrarySearch(value, "搜索食物") { value = it } }
        }
        val field = ui.onNode(hasSetTextAction())
        field.performTouchInput { click(center) }
        visible(true)
        field.performTextInput("abc")
        ui.onNodeWithText("清空").performClick()
        field.assertIsFocused().performTextInput("qkl")
        visible(true)
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        visible(false)
        field.assertIsNotFocused().assertTextContains("qkl")

        val scenario = ui.activityRule.scenario
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        visible(false)
        field.assertIsNotFocused().assertTextContains("qkl")
        field.performTouchInput { click(center) }
        visible(true)
        field.assertIsFocused()
        // 正在输入时仅失去前台，仍可继续编辑原查询。
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        ui.waitForIdle()
        field.assertIsFocused().assertTextContains("qkl")
    }
}
