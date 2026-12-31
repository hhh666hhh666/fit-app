package com.fitapp.nativeapp

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class LocalLargeUploadTest : LocalAccountFixture() {
    @Test fun largeJpegInTwoQueueSlotsKeepsResolutionInBothAlbums() = fixture {
        // 默认使用可复现的合成图。仅在隔离环境显式提供同尺寸样本时，从测试应用缓存读取。
        val provided = InstrumentationRegistry.getArguments().getString("largeJpegFixture") == "true"
        val source = if (provided) File(app.context.cacheDir, "large-upload-fixture.jpg")
            else File.createTempFile("large", ".jpg", app.context.cacheDir)
        try {
            if (!provided) writeLargeJpeg(source)
            val input = dimensions { source.inputStream() }
            assertEquals(5472, input.width)
            assertEquals(3648, input.height)
            assertEquals("image/jpeg", input.mime)
            val completed = mutableListOf<String>()
            main {
                val settings = actionSettings().put("photoQuality", "high")
                if (provided) check(source.length() > 2 * 1024 * 1024)
                settings.put("smallPhotoOriginal", provided).put("smallPhotoMb", 2)
                put("/settings", settings)
                val uri = Uri.fromFile(source)
                upload("/diary/photos", uri, "日记图片", group = "diary") { completed.add("diary") }
                upload("/diet/photos?date=${LocalDate.now()}&meal=breakfast", uri, "早餐照片", group = "meal") {
                    completed.add("diet")
                }
            }
            ui.waitUntil(30000) { app.uploads.all { it.success || it.failure.isNotEmpty() } }
            main {
                assertEquals(uploads.joinToString { it.failure }, listOf("diary", "diet"), completed.sorted())
                for (kind in completed) {
                    val row = (get("/$kind/photos?offset=0&limit=10") as Arr).objects().single()
                    val path = "/$kind/photos/${row.getLong("id")}"
                    val info = (get("$path/details") as Obj).getJSONObject("uploadInfo")
                    assertEquals("high", info.str("quality"))
                    assertEquals(source.length(), info.getLong("originalBytes"))
                    assertTrue(info.str("action") in setOf("jpeg", "noSaving"))
                    val saved = picture(path)
                    val output = dimensions { saved.inputStream() }
                    assertEquals(input.width, output.width)
                    assertEquals(input.height, output.height)
                    assertEquals(input.mime, output.mime)
                    if (info.str("action") == "jpeg") {
                        assertEquals(90, info.getInt("jpegQuality"))
                        assertTrue(saved.length() < source.length())
                    } else {
                        assertArrayEquals(source.readBytes(), saved.readBytes())
                    }
                    delete(path)
                }
            }
        } finally {
            if (!provided) source.delete()
        }
    }
}
