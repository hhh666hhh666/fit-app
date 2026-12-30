package com.fitapp.nativeapp

import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import coil.compose.AsyncImage
import coil.request.CachePolicy
import coil.request.ErrorResult
import coil.request.ImageRequest
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.decodeHex
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExerciseGifPlaybackTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val loader = mediaImageLoader(context)
    @get:Rule val temp = TemporaryFolder(context.cacheDir)
    @get:Rule val ui = createComposeRule()

    @After fun closeLoader() = loader.shutdown()

    private fun request(bytes: ByteArray) = ImageRequest.Builder(context)
        .data(temp.newFile("demo.gif").apply { writeBytes(bytes) })
        .memoryCachePolicy(CachePolicy.DISABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .networkCachePolicy(CachePolicy.DISABLED)
        .build()

    @Test fun exerciseDemoDisplaysBothFrames() {
        // 合成 1×1 GIF89a，红蓝两帧各 500 ms，循环播放。
        val gif = ("47494638396101000100f00000ff00000000ff" +
            "21ff0b4e45545343415045322e300301000000" +
            "21f90404320000002c0000000001000100000202440100" +
            "21f90404320000002c00000000010001000002024c01003b").decodeHex()
        val model = request(gif.toByteArray())
        val exercise = json("media" to true, "preset" to true, "name" to "演示动作")
        // 旧版 GifDecoder 持续重绘，先在播放前完成 setContent 和节点定位。
        val legacy = Build.VERSION.SDK_INT < 28
        val playing = mutableStateOf(!legacy)
        ui.setContent {
            FitTheme {
                Column(Modifier.width(160.dp).verticalScroll(rememberScrollState())) {
                    ExerciseDetails(exercise) { frame ->
                        AsyncImage(model = if (playing.value) model else null,
                            imageLoader = loader, contentDescription = "演示动图",
                            modifier = frame, contentScale = ContentScale.Fit)
                    }
                }
            }
        }

        // 不依赖首帧时序或解码器的包装类型，直接检查画面确实发生变化。
        val demo = ui.onNodeWithContentDescription("演示动图")
        if (legacy) {
            val center = demo.fetchSemanticsNode().boundsInWindow.center
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            try {
                ui.runOnUiThread { playing.value = true }
                assertBothFrames {
                    val screen = automation.takeScreenshot()
                    try {
                        Color(screen.getPixel(center.x.toInt(), center.y.toInt()))
                    } finally { screen.recycle() }
                }
            } finally {
                ui.runOnUiThread { playing.value = false }
                ui.mainClock.advanceTimeByFrame()
            }
        } else {
            assertBothFrames {
                val pixels = demo.captureToImage().toPixelMap()
                pixels[pixels.width / 2, pixels.height / 2]
            }
        }
    }

    private fun assertBothFrames(sample: () -> Color) {
        var red = false
        var blue = false
        ui.waitUntil(5000) {
            val center = sample()
            red = red || (center.red > .9f && center.blue < .1f)
            blue = blue || (center.blue > .9f && center.red < .1f)
            red && blue
        }
    }

    @Test fun gifWithOnlyHeaderFailsToDecode() {
        val result = runBlocking { loader.execute(request("GIF89a".toByteArray())) }
        assertTrue("残缺 GIF 应触发加载失败，实际为 ${result.javaClass.simpleName}", result is ErrorResult)
    }
}
