package com.fitapp.nativeapp

import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Assert.*

/** 语义查询可能用父布局宽度重建段落。逐行核对实际绘制范围和最终可见字符。 */
internal fun SemanticsNodeInteraction.assertTextFits(text: String, layout: TextLayoutResult) {
    val box = fetchSemanticsNode().size
    val info = "node=$box layout=${layout.size} paragraph=${layout.multiParagraph.width}x${layout.multiParagraph.height}"
    if (layout.didOverflowWidth) {
        val right = (0 until layout.lineCount).maxOf { layout.getLineRight(it) }
        android.util.Log.i("FitTextMeasure", "$info right=$right lines=${layout.lineCount}")
    }
    assertEquals(text, layout.layoutInput.text.text)
    assertFalse("$text $info", layout.didOverflowHeight)
    assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    repeat(layout.lineCount) { i ->
        assertFalse("$text line $i", layout.isLineEllipsized(i))
        assertTrue("$text $info left=${layout.getLineLeft(i)}", layout.getLineLeft(i) >= 0f)
        assertTrue("$text $info right=${layout.getLineRight(i)}", layout.getLineRight(i) <= box.width)
        assertTrue("$text $info bottom=${layout.getLineBottom(i)}", layout.getLineBottom(i) <= box.height)
    }
}
