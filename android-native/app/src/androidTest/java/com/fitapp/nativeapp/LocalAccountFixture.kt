package com.fitapp.nativeapp

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assume
import org.junit.Rule

/** 仅在隔离后端且没有登录账号时创建临时用户。 */
@OptIn(ExperimentalTestApi::class)
abstract class LocalAccountFixture(effectContext: CoroutineContext = EmptyCoroutineContext) {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>(effectContext = effectContext)
    protected val app get() = (ui.activity.application as FitApplication).app

    protected fun <T> main(work: suspend FitApp.() -> T): T =
        runBlocking { withContext(Dispatchers.Main) { app.work() } }

    protected fun fixture(block: () -> Unit) {
        Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        ui.waitUntil(15_000) { app.ready }
        Assume.assumeTrue(app.userId == 0L)
        main {
            val user = json(
                "username" to "native_" + UUID.randomUUID().toString().take(8),
                "password" to UUID.randomUUID().toString().take(16)
            )
            login(post("/auth/register", user) as Obj)
            setPref("native.notes.seen", BuildConfig.VERSION_NAME)
        }
        try {
            block()
        } finally {
            ui.runOnUiThread { app.logout() }
        }
    }

    protected fun waitForLabel(text: String) {
        ui.waitUntil(15_000) { ui.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
