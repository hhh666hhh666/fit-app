package com.fitapp.nativeapp

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.assertEquals
import org.junit.Test

class ProfileTypographyTest : LocalAccountFixture() {
    @Test fun settingsHasNoSummaryAndProfileCardsShareTypography() = fixture {
        main { tab("profile") }
        waitForLabel("未生成")
        ui.onNodeWithText("首页样式 · 饮食目标 · 图片压缩", useUnmergedTree = true).assertDoesNotExist()
        fun style(label: String, partial: Boolean = false): List<Any?> {
            val results = mutableListOf<TextLayoutResult>()
            val node = ui.onNodeWithText(label, substring = partial, useUnmergedTree = true)
                .performScrollTo().assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val layout = results.single()
            // 语义段落可能按整行宽度重建。逐行检查节点内的绘制边界和最后一个可见字符。
            node.assertTextFits(if (partial) layout.layoutInput.text.text else label, layout)
            return with(layout.layoutInput.style) { listOf(fontFamily, fontWeight, fontSize, lineHeight) }
        }
        val title = style("识别用量")
        assertEquals(title, style("外部 agent"))
        assertEquals(title, style("更新日志"))
        assertEquals(style(" · 共 ", partial = true), style("未生成"))
        assertEquals(style("识别累计", partial = true), style("让自己的 agent", partial = true))
        ui.onNodeWithText("设置").performScrollTo().assertIsDisplayed().assertHasClickAction()
    }
}
