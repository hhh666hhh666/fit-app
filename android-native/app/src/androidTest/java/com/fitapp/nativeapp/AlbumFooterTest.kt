package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class AlbumFooterTest {
    @get:Rule val ui = createComposeRule()

    private fun DpRect.centerYDp(): Float = (top.value + bottom.value) / 2f

    private fun SemanticsNodeInteraction.textLayout(): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        Assert.assertNotNull("missing GetTextLayoutResult", action)
        Assert.assertTrue("GetTextLayoutResult failed", action!!.invoke(results))
        Assert.assertTrue("empty TextLayoutResult", results.isNotEmpty())
        return results.first().also { layout ->
            // Compose semantics may reconstruct a paragraph with the entire available width.
            // Check actual lines, including the last character, against the painted node.
            val box = fetchSemanticsNode().boundsInRoot
            val text = layout.layoutInput.text.text
            Assert.assertFalse("height overflow $text", layout.didOverflowHeight)
            Assert.assertEquals(text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
            repeat(layout.lineCount) { i ->
                Assert.assertFalse("ellipsis $text", layout.isLineEllipsized(i))
                Assert.assertTrue("line $i left $text", layout.getLineLeft(i) >= 0f)
                Assert.assertTrue("line $i right $text", layout.getLineRight(i) <= box.width)
                Assert.assertTrue("line $i bottom $text", layout.getLineBottom(i) <= box.height)
            }
        }
    }

    private fun assertButton(node: SemanticsNodeInteraction, viewport: DpRect, name: String): DpRect {
        node.assertIsDisplayed()
        Assert.assertEquals("$name role", Role.Button, node.fetchSemanticsNode().config[SemanticsProperties.Role])
        val bounds = node.getUnclippedBoundsInRoot()
        Assert.assertTrue("$name width ${bounds.right - bounds.left}", bounds.right - bounds.left >= 44.dp)
        Assert.assertTrue("$name height ${bounds.bottom - bounds.top}", bounds.bottom - bounds.top >= 44.dp)
        Assert.assertTrue("$name left ${bounds.left} < ${viewport.left}", bounds.left >= viewport.left)
        Assert.assertTrue("$name right ${bounds.right} > ${viewport.right}", bounds.right <= viewport.right)
        return bounds
    }

    @Test fun regularWidthKeepsCaptionPositionAndActionsOnOneLine() {
        val title = "2026-12-20 · 日记"
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Box(Modifier.width(392.dp).height(240.dp).testTag("viewport")) {
                        AlbumViewport(playback = false, controls = {
                            AlbumFooter(
                                title = title,
                                index = 2,
                                size = 5,
                                removing = false,
                                onMove = {},
                                onDetails = {},
                                onDelete = {}
                            )
                        }) {}
                    }
                }
            }
        }
        val viewport = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val titleNode = ui.onNodeWithText(title).assertIsDisplayed()
        val posNode = ui.onNodeWithText("3 / 5").assertIsDisplayed()
        val titleLayout = titleNode.textLayout()
        val posLayout = posNode.textLayout()
        Assert.assertEquals("title lineCount", 1, titleLayout.lineCount)
        Assert.assertEquals("position lineCount", 1, posLayout.lineCount)
        Assert.assertEquals(FontWeight.Bold, posLayout.layoutInput.style.fontWeight)

        val prev = assertButton(ui.onNodeWithContentDescription("上一张"), viewport, "上一张")
        val next = assertButton(ui.onNodeWithContentDescription("下一张"), viewport, "下一张")
        val details = assertButton(ui.onNodeWithText("详情"), viewport, "详情")
        val delete = assertButton(ui.onNodeWithText("删除"), viewport, "删除")
        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        val posBounds = posNode.getUnclippedBoundsInRoot()
        Assert.assertEquals(10f, (posBounds.left - titleBounds.right).value, .6f)

        val rowItems = listOf(
            "上一张" to prev,
            "标题" to titleBounds,
            "页码" to posBounds,
            "下一张" to next,
            "详情" to details,
            "删除" to delete
        )
        // width(392.dp) is capped by the actual host width on a narrow emulator.
        val compact = viewport.right - viewport.left < 340.dp
        for ((label, bounds) in rowItems) {
            val anchorY = if (compact && label != "标题" && label != "页码") prev.centerYDp()
                else titleBounds.centerYDp()
            Assert.assertTrue("$label left ${bounds.left} < ${viewport.left}", bounds.left >= viewport.left)
            Assert.assertTrue("$label right ${bounds.right} > ${viewport.right}", bounds.right <= viewport.right)
            Assert.assertTrue(
                "$label centerY ${bounds.centerYDp()} vs $anchorY",
                abs(bounds.centerYDp() - anchorY) <= 2f
            )
        }
        if (compact) {
            Assert.assertTrue(titleBounds.right <= posBounds.left)
            Assert.assertTrue(maxOf(titleBounds.bottom, posBounds.bottom) <= prev.top)
            Assert.assertTrue(prev.right <= details.left)
            Assert.assertTrue(details.right <= delete.left)
            Assert.assertTrue(delete.right <= next.left)
            Assert.assertTrue(next.bottom <= viewport.bottom)
            return
        }
        Assert.assertTrue("prev <= title", prev.right <= titleBounds.left)
        Assert.assertEquals(0f, (titleBounds.left - prev.right).value, .6f)
        Assert.assertTrue("title <= pos", titleBounds.right <= posBounds.left)
        Assert.assertTrue("pos <= next", posBounds.right <= next.left)
        Assert.assertEquals(0f, (next.left - posBounds.right).value, .6f)
        Assert.assertTrue("next <= details", next.right <= details.left)
        Assert.assertTrue("details <= delete", details.right <= delete.left)
    }

    @Test fun narrowScreenLargeFontPreservesSourcePositionAndTouchTargets() {
        val title = "2026-12-20 · 日记"
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                    Box(Modifier.width(320.dp).height(280.dp).testTag("viewport")) {
                        AlbumViewport(playback = false, controls = {
                            AlbumFooter(
                                title = title,
                                index = 2,
                                size = 5,
                                removing = false,
                                onMove = {},
                                onDetails = {},
                                onDelete = {}
                            )
                        }) {}
                    }
                }
            }
        }
        val viewport = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val titleNode = ui.onNodeWithText(title).assertIsDisplayed()
        val posNode = ui.onNodeWithText("3 / 5").assertIsDisplayed()
        val titleLayout = titleNode.textLayout()
        val posLayout = posNode.textLayout()
        Assert.assertTrue("title lines ${titleLayout.lineCount}", titleLayout.lineCount in 1..2)
        Assert.assertEquals("position lineCount", 1, posLayout.lineCount)
        Assert.assertEquals(FontWeight.Bold, posLayout.layoutInput.style.fontWeight)

        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        val posBounds = posNode.getUnclippedBoundsInRoot()
        Assert.assertTrue("title inside left", titleBounds.left >= viewport.left)
        Assert.assertTrue("pos inside right", posBounds.right <= viewport.right)
        Assert.assertTrue("title <= pos", titleBounds.right <= posBounds.left)

        val prev = assertButton(ui.onNodeWithContentDescription("上一张"), viewport, "上一张")
        val details = assertButton(ui.onNodeWithText("详情"), viewport, "详情")
        val delete = assertButton(ui.onNodeWithText("删除"), viewport, "删除")
        val next = assertButton(ui.onNodeWithContentDescription("下一张"), viewport, "下一张")

        val infoBottom = maxOf(titleBounds.bottom, posBounds.bottom)
        val actionsTop = minOf(prev.top, details.top, delete.top, next.top)
        Assert.assertTrue("info bottom $infoBottom <= actions top $actionsTop", infoBottom <= actionsTop)
        Assert.assertTrue("prev <= details", prev.right <= details.left)
        Assert.assertTrue("details <= delete", details.right <= delete.left)
        Assert.assertTrue("delete <= next", delete.right <= next.left)
    }

    @Test fun longTitleRemainsReadableWithoutDroppingPositionOrActions() {
        val title = "2026-12-20 · 非常长的晚餐记录名称用于验证长标题换行可读性"
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Box(Modifier.width(392.dp).height(280.dp).testTag("viewport")) {
                        AlbumViewport(playback = false, controls = {
                            AlbumFooter(
                                title = title,
                                index = 2,
                                size = 5,
                                removing = false,
                                onMove = {},
                                onDetails = {},
                                onDelete = {}
                            )
                        }) {}
                    }
                }
            }
        }
        val viewport = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        val titleNode = ui.onNodeWithText(title).assertIsDisplayed()
        val posNode = ui.onNodeWithText("3 / 5").assertIsDisplayed()
        val titleLayout = titleNode.textLayout()
        val posLayout = posNode.textLayout()
        Assert.assertEquals("long title lineCount", 2, titleLayout.lineCount)
        Assert.assertEquals("position lineCount", 1, posLayout.lineCount)

        val titleBounds = titleNode.getUnclippedBoundsInRoot()
        val posBounds = posNode.getUnclippedBoundsInRoot()
        Assert.assertTrue("title inside left", titleBounds.left >= viewport.left)
        Assert.assertTrue("pos inside right", posBounds.right <= viewport.right)
        Assert.assertTrue("title <= pos", titleBounds.right <= posBounds.left)

        val prev = assertButton(ui.onNodeWithContentDescription("上一张"), viewport, "上一张")
        val details = assertButton(ui.onNodeWithText("详情"), viewport, "详情")
        val delete = assertButton(ui.onNodeWithText("删除"), viewport, "删除")
        val next = assertButton(ui.onNodeWithContentDescription("下一张"), viewport, "下一张")
        Assert.assertTrue("info above actions", maxOf(titleBounds.bottom, posBounds.bottom) <= minOf(prev.top, details.top, delete.top, next.top))
    }

    @Test fun footerButtonsDispatchExpectedEventsAndHonorBoundaryAndRemovingStates() {
        var title by mutableStateOf("2026-12-20 · 日记")
        var index by mutableIntStateOf(1)
        var size by mutableIntStateOf(3)
        var removing by mutableStateOf(false)
        val moves = mutableListOf<Int>()
        var detailsClicks = 0
        var deleteClicks = 0

        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1f)) {
                    Box(Modifier.width(392.dp).height(240.dp).testTag("viewport")) {
                        AlbumViewport(playback = false, controls = {
                            AlbumFooter(
                                title = title,
                                index = index,
                                size = size,
                                removing = removing,
                                onMove = { moves.add(it) },
                                onDetails = { detailsClicks++ },
                                onDelete = { deleteClicks++ }
                            )
                        }) {}
                    }
                }
            }
        }
        val viewport = ui.onNodeWithTag("viewport").getUnclippedBoundsInRoot()
        assertButton(ui.onNodeWithContentDescription("上一张"), viewport, "上一张").also {
            ui.onNodeWithContentDescription("上一张").performClick()
        }
        assertButton(ui.onNodeWithContentDescription("下一张"), viewport, "下一张").also {
            ui.onNodeWithContentDescription("下一张").performClick()
        }
        assertButton(ui.onNodeWithText("详情"), viewport, "详情").also {
            ui.onNodeWithText("详情").performClick()
        }
        assertButton(ui.onNodeWithText("删除"), viewport, "删除").also {
            ui.onNodeWithText("删除").performClick()
        }
        ui.runOnIdle {
            Assert.assertEquals(listOf(-1, 1), moves)
            Assert.assertEquals(1, detailsClicks)
            Assert.assertEquals(1, deleteClicks)
            index = 0
        }
        ui.onNodeWithText("1 / 3").assertIsDisplayed()
        ui.onNodeWithContentDescription("上一张").assertDoesNotExist()
        ui.onNodeWithContentDescription("下一张").assertIsDisplayed()

        ui.runOnIdle {
            index = 2
            removing = true
        }
        ui.onNodeWithText("3 / 3").assertIsDisplayed()
        ui.onNodeWithContentDescription("上一张").assertIsDisplayed()
        ui.onNodeWithContentDescription("下一张").assertDoesNotExist()
        ui.onNodeWithText("删除").assertDoesNotExist()
        ui.onNodeWithText("删除中…").assertIsDisplayed().assertIsNotEnabled()

        ui.runOnIdle {
            title = "2026-12-20 · 早餐"
            index = 0
            size = 1
            removing = false
        }
        ui.onNodeWithText("2026-12-20 · 早餐").assertIsDisplayed()
        ui.onNodeWithText("1 / 1").assertDoesNotExist()
        ui.onNodeWithContentDescription("上一张").assertDoesNotExist()
        ui.onNodeWithContentDescription("下一张").assertDoesNotExist()
        ui.onNodeWithText("详情").performClick()
        ui.onNodeWithText("删除").performClick()
        ui.runOnIdle {
            Assert.assertEquals(2, detailsClicks)
            Assert.assertEquals(2, deleteClicks)
        }
    }
}
