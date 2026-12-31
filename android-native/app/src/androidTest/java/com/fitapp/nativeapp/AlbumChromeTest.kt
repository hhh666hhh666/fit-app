package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class AlbumChromeTest {
    @get:Rule val ui = createComposeRule()

    private fun layout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(text).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    @Test fun countStaysCenteredAndPullRefreshWorksEvenForAShortAlbum() {
        var refreshes = 0
        var loading by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                Box(Modifier.size(300.dp, 360.dp)) {
                    AlbumGrid(rememberLazyListState(), loading, refreshing = false, refresh = { refreshes++ }) {
                        item { AlbumPhotoCount(2) }
                    }
                }
            }
        }
        val grid = ui.onNode(hasScrollToIndexAction())
        val viewport = grid.getUnclippedBoundsInRoot()
        val count = ui.onNodeWithText("共 2 张").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertEquals((viewport.left + viewport.right).value / 2f, (count.left + count.right).value / 2f, .6f)
        assertEquals(FontWeight.Bold, layout("共 2 张").layoutInput.style.fontWeight)
        assertEquals(1, layout("共 2 张").lineCount)
        ui.onNodeWithText("刷新").assertDoesNotExist()
        grid.performTouchInput { swipeDown() }
        ui.runOnIdle { assertEquals(1, refreshes) }
        val refresh = grid.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "刷新照片" }
        ui.runOnIdle {
            assertTrue(refresh.action())
            assertEquals(2, refreshes)
            loading = true
        }
        grid.performTouchInput { swipeDown() }
        ui.runOnIdle { assertEquals(2, refreshes) }
    }

    @Test fun mealBadgesUseTheirOwnColorsAndTheCardCastsASoftLowerShadow() {
        ui.setContent {
            FitTheme {
                Box(Modifier.size(200.dp, 128.dp).background(Surface).testTag("card")) {
                    Row(Modifier.fillMaxWidth().height(80.dp).albumCardBottom()) {
                        Box(Modifier.testTag("lunch")) { AlbumMealBadge("lunch", Modifier) }
                        Box(Modifier.testTag("snack")) { AlbumMealBadge("snack", Modifier) }
                    }
                }
            }
        }
        fun checkBadge(tag: String, label: String, index: Int) {
            val image = ui.onNodeWithTag(tag).captureToImage().toPixelMap()
            val sample = image[with(ui.density) { 7.dp.roundToPx() }, image.height / 2]
            val expected = MealTints[index]
            assertEquals(expected.red, sample.red, .01f)
            assertEquals(expected.green, sample.green, .01f)
            assertEquals(expected.blue, sample.blue, .01f)
            assertEquals(MealInks[index], layout(label).layoutInput.style.color)
        }
        checkBadge("lunch", "午餐", 1)
        checkBadge("snack", "加餐", 3)
        val card = ui.onNodeWithTag("card").captureToImage().toPixelMap()
        fun red(y: Int) = card[card.width / 2, with(ui.density) { y.dp.roundToPx() }].red
        assertTrue(red(86) < red(124) - .01f)
    }

    @Test fun saveIconKeepsItsNameAndDisabledState() {
        var saves = 0
        var enabled by mutableStateOf(true)
        ui.setContent {
            FitTheme {
                ViewerAction("保存照片", Icons.Rounded.Download, enabled) { saves++; enabled = false }
            }
        }
        val action = ui.onNodeWithContentDescription("保存照片")
        action.assertWidthIsAtLeast(44.dp).assertHeightIsAtLeast(44.dp).performClick()
        action.assertIsNotEnabled()
        ui.runOnIdle { assertEquals(1, saves) }
    }

    @Test fun shortViewportLeavesBothViewerButtonsAboveDetailsAndKeepsRoomToScroll() {
        ui.setContent {
            Box(Modifier.size(260.dp, 300.dp).testTag("host"), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.limitSheetHeight(WindowInsets(top = 24.dp), AlbumToolClearance)
                    .size(240.dp, 800.dp).testTag("panel"))
            }
        }
        val host = ui.onNodeWithTag("host").getUnclippedBoundsInRoot()
        val panel = ui.onNodeWithTag("panel").getUnclippedBoundsInRoot()
        assertEquals(110f, (panel.top - host.top).value, 1f)
        assertEquals(190f, (panel.bottom - panel.top).value, 1f)
        assertEquals(host.bottom.value, panel.bottom.value, 1f)
    }

    @Test fun photoDetailsKeepCloseControlAndLastRowReachable() {
        var dismissed = false
        ui.setContent {
            FitTheme {
                AlbumDetailsPanel({ dismissed = true }) {
                    AlbumProperties(json("mime" to "image/jpeg"), 32537L, 1000, 720, "",
                        mapOf("exposure" to "ISO 100"), false) {}
                }
            }
        }
        val close = ui.onNodeWithContentDescription("关闭").assertIsDisplayed()
        val bounds = close.getUnclippedBoundsInRoot()
        assertTrue(bounds.top >= 86.dp)
        assertTrue(bounds.right - bounds.left >= 47.5.dp)
        val format = ui.onNodeWithText("保存格式").getUnclippedBoundsInRoot()
        val bytes = ui.onNodeWithText("保存大小").getUnclippedBoundsInRoot()
        val value = ui.onNodeWithText("JPEG").getUnclippedBoundsInRoot()
        assertEquals(20.sp, layout("JPEG").layoutInput.style.lineHeight)
        assertEquals(19.sp, layout("保存格式").layoutInput.style.lineHeight)
        assertEquals(format.top, value.top)
        // 只测两行文字框之间的留白，正文的 sp 行高随系统字号变化。
        assertEquals(11.5f, (bytes.top - maxOf(format.bottom, value.bottom)).value, 1f)
        ui.onNodeWithText("720,000").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("ISO 100").performScrollTo().assertIsDisplayed()
        close.assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(dismissed) }
    }
}
