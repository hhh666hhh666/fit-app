package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test

class PhotoPropertyAlignmentTest {
    @get:Rule val ui = createComposeRule()

    private fun textLayout(node: SemanticsNodeInteraction): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val ok = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
            .action?.invoke(results)
        Assert.assertEquals(true, ok)
        val box = node.fetchSemanticsNode().boundsInRoot
        return results.single().also { layout ->
            val text = layout.layoutInput.text.text
            Assert.assertFalse("overflow $text: " + layout.size + " vs " + box, layout.hasVisualOverflow)
            Assert.assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            repeat(layout.lineCount) { line ->
                Assert.assertFalse("ellipsis $text", layout.isLineEllipsized(line))
                Assert.assertTrue("left $text", layout.getLineLeft(line) >= 0f)
                Assert.assertEquals("right $text", box.width, layout.getLineRight(line), 1f)
                Assert.assertTrue("bottom $text", layout.getLineBottom(line) <= box.height)
            }
        }
    }

    @Test fun shortValuesAlignRightWithMediumWeightAndLastRowScrolls() {
        val data = json(
            "mime" to "image/jpeg",
            "uploadInfo" to json(
                "action" to "jpeg",
                "quality" to "high",
                "jpegQuality" to 85
            )
        )
        val camera = mapOf("exposure" to "f/1.8 · 1/120s · ISO 100")
        ui.setContent {
            FitTheme {
                Column(
                    Modifier.width(320.dp).height(260.dp)
                        .verticalScroll(rememberScrollState())
                        .testTag("props")
                ) {
                    AlbumProperties(data, 1536L, 128, 96, "", camera, false) {}
                }
            }
        }

        val container = ui.onNodeWithTag("props").getUnclippedBoundsInRoot()
        val labelBounds = ui.onNodeWithText("保存格式").assertIsDisplayed().getUnclippedBoundsInRoot()
        val valueNode = ui.onNodeWithText("JPEG").assertIsDisplayed()
        val valueBounds = valueNode.getUnclippedBoundsInRoot()
        val valueLayout = textLayout(valueNode)

        Assert.assertTrue("label left ${labelBounds.left} vs ${container.left}",
            (labelBounds.left - container.left) in (-1).dp..1.dp)
        Assert.assertTrue("value right ${valueBounds.right} vs ${container.right}",
            (container.right - valueBounds.right) in (-1).dp..1.dp)
        Assert.assertTrue("value overlaps label: ${valueBounds.left} <= ${labelBounds.right}",
            valueBounds.left > labelBounds.right)
        val textLeft = valueNode.fetchSemanticsNode().boundsInRoot.left + valueLayout.getLineLeft(0)
        Assert.assertTrue("short value not in right half: $textLeft",
            textLeft > ui.onNodeWithTag("props").fetchSemanticsNode().boundsInRoot.center.x)
        Assert.assertTrue("row top misaligned: ${labelBounds.top} vs ${valueBounds.top}",
            (labelBounds.top - valueBounds.top) in (-2).dp..2.dp)
        Assert.assertEquals(FontWeight.Medium, valueLayout.layoutInput.style.fontWeight)
        Assert.assertEquals(TextAlign.End, valueLayout.layoutInput.style.textAlign)

        val qualityNode = ui.onNodeWithText("高").performScrollTo().assertIsDisplayed()
        val qualityBounds = qualityNode.getUnclippedBoundsInRoot()
        Assert.assertTrue("quality right ${qualityBounds.right} vs ${container.right}",
            (container.right - qualityBounds.right) in (-1).dp..1.dp)
        Assert.assertEquals(FontWeight.Medium, textLayout(qualityNode).layoutInput.style.fontWeight)

        val lastLabel = ui.onNodeWithText("曝光参数").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val lastValue = ui.onNodeWithText("f/1.8 · 1/120s · ISO 100").performScrollTo().assertIsDisplayed()
        val lastValueBounds = lastValue.getUnclippedBoundsInRoot()
        Assert.assertTrue("last value right ${lastValueBounds.right} vs ${container.right}",
            (container.right - lastValueBounds.right) in (-1).dp..1.dp)
        Assert.assertTrue("last value overlaps label: ${lastValueBounds.left} <= ${lastLabel.right}",
            lastValueBounds.left > lastLabel.right)
    }

    @Test fun longValuesAndMissingValuesWrapReadablyOnNarrowLargeFont() {
        val longName = "IMG_20261224_103217_synthetic_very_long_continuous_filename_without_breaks.jpg"
        val data = json(
            "mime" to "image/jpeg",
            "uploadInfo" to json(
                "fileName" to longName,
                "action" to "jpeg"
            )
        )
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, 1.3f)
                ) {
                    Column(
                        Modifier.width(280.dp).height(320.dp)
                            .verticalScroll(rememberScrollState())
                            .testTag("narrowProps")
                    ) {
                        AlbumProperties(data, 1536L, 128, 96, "", emptyMap(), false) {}
                    }
                }
            }
        }

        val container = ui.onNodeWithTag("narrowProps").getUnclippedBoundsInRoot()
        val nameLabelBounds = ui.onNodeWithText("原文件名").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val nameValueNode = ui.onNodeWithText(longName).performScrollTo().assertIsDisplayed()
        val nameValueBounds = nameValueNode.getUnclippedBoundsInRoot()
        val nameLayout = textLayout(nameValueNode)

        Assert.assertTrue("long filename should wrap: lines=${nameLayout.lineCount}",
            nameLayout.lineCount > 1)
        Assert.assertEquals(FontWeight.Medium, nameLayout.layoutInput.style.fontWeight)
        Assert.assertEquals(TextAlign.End, nameLayout.layoutInput.style.textAlign)
        Assert.assertTrue("long value overlaps label: ${nameValueBounds.left} <= ${nameLabelBounds.right}",
            nameValueBounds.left > nameLabelBounds.right)
        Assert.assertTrue("long value overflows container: ${nameValueBounds.right} > ${container.right}",
            nameValueBounds.right <= container.right + 1.dp)

        val skipLabelBounds = ui.onNodeWithText("跳过压缩原因").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        val skipValueBounds = ui.onNodeWithText("未跳过").performScrollTo().assertIsDisplayed().getUnclippedBoundsInRoot()
        Assert.assertTrue("skip value overlaps label: ${skipValueBounds.left} <= ${skipLabelBounds.right}",
            skipValueBounds.left > skipLabelBounds.right)
        Assert.assertTrue("skip value right ${skipValueBounds.right} vs ${container.right}",
            (container.right - skipValueBounds.right) in (-1).dp..1.dp)

        val missingNode = ui.onAllNodesWithText("未知").onFirst().performScrollTo().assertIsDisplayed()
        val missingBounds = missingNode.getUnclippedBoundsInRoot()
        val missingLayout = textLayout(missingNode)
        Assert.assertTrue("missing value right ${missingBounds.right} vs ${container.right}",
            (container.right - missingBounds.right) in (-1).dp..1.dp)
        Assert.assertEquals(FontWeight.Medium, missingLayout.layoutInput.style.fontWeight)

        ui.onNodeWithText("曝光参数").performScrollTo().assertIsDisplayed()
    }
}
