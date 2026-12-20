package com.fitapp.nativeapp

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.*
import java.util.UUID

/** Only run registration on the disposable emulator service. Never write to an arbitrary endpoint. */
class LocalSmokeTest {
    @get:Rule val ui=createAndroidComposeRule<MainActivity>()

    private fun awaitText(text:String) {
        ui.waitUntil(25000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun registerAndNavigate() {
        Assume.assumeTrue(BuildConfig.API=="http://10.0.2.2:8083/api")
        val app=(ui.activity.application as FitApplication).app
        ui.waitUntil(15000) { app.ready }
        Assume.assumeTrue(app.userId==0L)
        awaitText("注册")
        if(androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("snapshots")=="true") {
            val screen=androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            try {
                java.io.File(app.context.cacheDir,"sample-login.png").outputStream().use {
                    screen.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it)
                }
            } finally { screen.recycle() }
        }
        ui.onNodeWithText("注册").performClick()
        val fields=ui.onAllNodes(hasSetTextAction())
        fields[0].performTextInput("test_"+UUID.randomUUID().toString().take(10).replace("-",""))
        fields[1].performTextInput(UUID.randomUUID().toString().take(16))
        ui.onAllNodesWithText("注册").onLast().performScrollTo().performClick()
        awaitText("知道了")
        ui.onNodeWithText("知道了").assertIsDisplayed().performClick()
        awaitText("上次训练")
        ui.onNodeWithText("我的").performClick()
        awaitText("训练计划")
        ui.onNodeWithText("身体档案").performScrollTo().performClick()
        ui.waitUntil(10000) { app.stack.last().route=="body" }
        ui.runOnIdle { app.back() }
        awaitText("训练计划")
        ui.onNodeWithText("首页").performClick()
        awaitText("上次训练")
        ui.runOnIdle { app.logout() }
        awaitText("注册")
    }
}
