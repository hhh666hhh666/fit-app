package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ProfileCardsTest {
    @get:Rule val ui = createComposeRule()

    private val shared = "餐照、日记图片和头像共用容量，满后无法再上传新照片"

    private fun track(value: Float) = ui.onNode(SemanticsMatcher.expectValue(
        SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(value, 0f..1f)
    ))

    private fun textLayout(label: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText(label).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        return results.single()
    }

    private fun show(width: Int, scale: Float, body: @Composable ColumnScope.() -> Unit) {
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)) {
                FitTheme {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(14.dp),
                        content = body)
                }
            }
        }
    }

    @Test fun totalsKeepCountAndUnitOnOneBaselineAndStorageHasRoomAboveTheThinTrack() {
        show(393, 1f) {
            Glass { ProfileTotals("8", "11,830") }
            ProfileStorage(used = 1024, quota = 2048, trash = 0)
        }
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        fun baseline(text: String) = ui.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top +
            textLayout(text).lastBaseline
        assertEquals(3f, (bounds("次").left - bounds("8").right).value, 1f)
        assertEquals(baseline("8"), baseline("次"), 1f)
        assertEquals(bounds("累计训练").top.value, bounds("总容量").top.value, 1f)
        val bar = track(.5f).getUnclippedBoundsInRoot()
        assertEquals(6f, (bar.bottom - bar.top).value, .5f)
        assertTrue(bar.top - bounds("存储占用").bottom >= 11.dp)
        assertTrue(bounds(shared).top - bar.bottom >= 7.dp)
        assertEquals(1, textLayout(shared).lineCount)
    }

    @Test fun narrowLargeTypeKeepsTheQuotaWarningAndRetryWithAndWithoutPriorData() {
        var previous by mutableStateOf(true)
        var retries = 0
        show(320, 1.5f) {
            Glass { ProfileTotals("123", "1,234,567") }
            if (previous) ProfileStorage(3072, 2048, 1024) { retries++ }
            else ProfileStorage(null, null, 0) { retries++ }
        }
        assertEquals(1, textLayout("1,234,567").lineCount)
        val volume = ui.onNodeWithText("1,234,567").getUnclippedBoundsInRoot()
        val unit = ui.onNodeWithText("kg").getUnclippedBoundsInRoot()
        assertTrue(volume.right <= unit.left && unit.top < volume.bottom)
        track(1f).assertExists()
        ui.onNodeWithText("含回收站 1 KB，满后无法再上传新照片").assertExists()
        ui.onNodeWithText("更新失败，保留上次结果").assertExists()
        ui.onNodeWithText("重试").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(1, retries); previous = false }
        ui.onNodeWithText("读取失败").assertExists()
        ui.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)).assertCountEquals(0)
        val layout = textLayout(shared)
        assertFalse(layout.hasVisualOverflow)
        assertTrue(layout.getLineStart(layout.lineCount - 1) <= shared.indexOf("新照片"))
        ui.onNodeWithText("重试").performScrollTo().performClick()
        ui.runOnIdle { assertEquals(2, retries) }
    }
}
