package com.fitapp.nativeapp

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.core.app.ActivityOptionsCompat
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import org.junit.*

class LocalDiaryPickerTest {
    @get:Rule val ui = createComposeRule()
    private val app get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app

    private fun <T> main(block: suspend FitApp.() -> T) =
        runBlocking { withContext(Dispatchers.Main) { app.block() } }

    private fun sample(color: Int): File {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        return try {
            File.createTempFile("diary", ".jpg", app.context.cacheDir).also { file ->
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            }
        } finally { bitmap.recycle() }
    }

    @Test fun threePickedImagesFollowTheOriginalDraftAfterLeaving() {
        Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        ui.waitUntil(15000) { app.ready }
        Assume.assumeTrue(app.userId == 0L && app.uploads.isEmpty())
        val photos = listOf(android.graphics.Color.RED, android.graphics.Color.GREEN, android.graphics.Color.BLUE).map(::sample)
        var editing by mutableStateOf(true)
        try {
            val draft = main {
                login(post("/auth/register", json("username" to "native_" + UUID.randomUUID().toString().take(8),
                    "password" to UUID.randomUUID().toString().take(16))) as Obj)
                draftFor(app, 0L).apply { edit(TextFieldValue("前后", TextRange(1))) }
            }
            // 在返回三张合成图片的同一主线程回合离页，确保网络回调还没机会完成。
            val picker = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                                                input: I, options: ActivityOptionsCompat?) {
                        check(contract is ActivityResultContracts.GetMultipleContents)
                        check(dispatchResult(requestCode, photos.map { Uri.fromFile(it) }))
                        check(app.queued(draft.group) && app.uploads.size == 3)
                        draft.save()
                        check(!draft.saving && draft.current && !draft.uncertain)
                        draft.edit(TextFieldValue("新增前后", TextRange(4)))
                        editing = false
                    }
                }
            }
            ui.setContent {
                FitTheme {
                    CompositionLocalProvider(LocalActivityResultRegistryOwner provides picker) {
                        if (editing) DiaryEntry(app, 0L) else Label("已离开编辑器")
                    }
                }
            }
            ui.waitUntil(15000) { ui.onAllNodesWithContentDescription("插入图片").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithContentDescription("插入图片").assertIsDisplayed().performClick()
            ui.onNodeWithText("上传新图").performClick()
            ui.onNodeWithText("从相册选择").performClick()
            ui.onNodeWithText("已离开编辑器").assertIsDisplayed()
            ui.waitUntil(30000) { app.uploads.all { it.job == null } }
            val uploaded = main {
                check(!queued(draft.group))
                val body = draft.value.text
                val ids = parseDiary(body).filter { it.kind == "photo" }.map { it.key.toLong() }
                check(ids.toSet().size == 3 && ids.size == 3)
                check(body.startsWith("新增前\n") && body.endsWith("\n后"))
                ids.forEachIndexed { index, id ->
                    check(picture("/diary/photos/$id").readBytes().contentEquals(photos[index].readBytes()))
                }
                withTimeout(10000) {
                    while (load(draftKey(0L))?.let { Obj(it).str("content") } != body) delay(50)
                }
                clearDiaryMemory()
                check(draftFor(app, 0L).value.text == body)
                editing = true
                ids
            }
            ui.waitUntil(15000) { ui.onAllNodesWithText("预览").fetchSemanticsNodes().isNotEmpty() }
            ui.onNodeWithText("预览").performClick()
            ui.waitUntil(15000) { ui.onAllNodesWithContentDescription("照片").fetchSemanticsNodes().size == 3 }
            main { uploaded.forEach { delete("/diary/photos/$it") } }
        } finally {
            ui.runOnUiThread { if (app.userId != 0L) app.logout() }
            photos.forEach { it.delete() }
        }
    }
}
