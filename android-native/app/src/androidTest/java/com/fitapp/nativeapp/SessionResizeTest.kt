package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class SessionResizeTest {
    @get:Rule val ui = createComposeRule()

    private data class BoxPx(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val height get() = bottom - top
    }

    private data class LayoutSnapshot(val cardHeight: Int, val items: Map<String, BoxPx>)

    private fun makeSession(id: Long, title: String = "上肢", calories: Int = 0): Obj =
        json("id" to id, "title" to title, "createdAt" to "2026-01-02T11:00:00", "calories" to calories)

    private fun makeBlocks(names: List<String>, prIndex: Int = 0): Obj =
        json("blocks" to names.mapIndexed { i, name ->
            json(
                "name" to name,
                "metric" to if (i == names.lastIndex) "floors" else "weight",
                "sets" to listOf(
                    json("weight" to 55, "reps" to 8, "pr" to (i == prIndex), "floors" to 8),
                    json("weight" to 40, "reps" to 10, "floors" to 7)
                )
            )
        })

    private fun isTextPlaced(text: String): Boolean =
        ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    private fun isDescPlaced(desc: String): Boolean =
        ui.onAllNodesWithContentDescription(desc, useUnmergedTree = true).fetchSemanticsNodes().any { it.layoutInfo.isPlaced }

    private fun placedBoxByText(text: String, originX: Int, originY: Int): BoxPx? {
        val node = ui.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
            .firstOrNull { it.layoutInfo.isPlaced } ?: return null
        val b = node.boundsInRoot
        return BoxPx(
            b.left.roundToInt() - originX,
            b.top.roundToInt() - originY,
            b.right.roundToInt() - originX,
            b.bottom.roundToInt() - originY
        )
    }

    private fun placedBoxByDesc(desc: String, originX: Int, originY: Int): BoxPx? {
        val node = ui.onAllNodesWithContentDescription(desc, useUnmergedTree = true).fetchSemanticsNodes()
            .firstOrNull { it.layoutInfo.isPlaced } ?: return null
        val b = node.boundsInRoot
        return BoxPx(
            b.left.roundToInt() - originX,
            b.top.roundToInt() - originY,
            b.right.roundToInt() - originX,
            b.bottom.roundToInt() - originY
        )
    }

    private fun assertNoVerticalOverlap(ordered: List<Pair<String, BoxPx>>) {
        ordered.zipWithNext().forEach { (upper, lower) ->
            assertTrue(
                "${upper.first} (${upper.second.bottom}) overlaps ${lower.first} (${lower.second.top})",
                upper.second.bottom <= lower.second.top
            )
        }
    }

    private fun capture(
        last: Obj,
        names: List<String>,
        originX: Int,
        originY: Int,
        cardHeight: Int
    ): Pair<LayoutSnapshot, List<Pair<String, BoxPx>>> {
        val titleKey = "上次训练 · ${last.str("title")}"
        val footKey = sessionFooter(last)
        val items = linkedMapOf<String, BoxPx>()
        val vertical = mutableListOf<Pair<String, BoxPx>>()

        val title = placedBoxByText(titleKey, originX, originY)
        assertTrue("Missing title: $titleKey", title != null)
        items[titleKey] = title!!
        vertical += titleKey to title

        for (name in names) {
            placedBoxByText(name, originX, originY)?.let {
                items[name] = it
                vertical += name to it
            }
        }
        placedBoxByDesc("本次刷新个人纪录", originX, originY)?.let { items["PR"] = it }
        placedBoxByText("15 层", originX, originY)?.let { items["15 层"] = it }
        placedBoxByDesc("展开", originX, originY)?.let { items["展开"] = it }
        placedBoxByDesc("收起", originX, originY)?.let {
            items["收起"] = it
            vertical += "收起" to it
        }

        val foot = placedBoxByText(footKey, originX, originY)
        assertTrue("Missing footer: $footKey", foot != null)
        items[footKey] = foot!!
        vertical += footKey to foot

        return LayoutSnapshot(cardHeight, items) to vertical
    }

    @Test fun resizeAcrossBoundariesConvergesToIdenticalLayout() {
        val names = listOf("卧推", "深蹲", "引体向上", "爬楼")
        val last = makeSession(1)
        val detail = makeBlocks(names)
        val titleKey = "上次训练 · ${last.str("title")}"
        val footKey = sessionFooter(last)

        var simulatedHeight by mutableStateOf(600.dp)
        var available by mutableIntStateOf(0)
        var originX = 0
        var originY = 0
        var cardHeight = 0

        ui.setContent {
            val tight = simulatedHeight < 675.dp
            val padding = if (tight) 8.dp else 12.dp
            FitTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    Box(Modifier.fillMaxWidth().onGloballyPositioned {
                        originX = it.positionInRoot().x.roundToInt()
                        originY = it.positionInRoot().y.roundToInt()
                        cardHeight = it.size.height
                    }) {
                        LastSession(last, detail, available, true, tight, padding)
                    }
                }
            }
        }

        // Compact initial state (< 675.dp boundary, collapsible).
        ui.waitForIdle()
        ui.onNodeWithText(titleKey, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText(footKey, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("卧推", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("深蹲", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("本次刷新个人纪录", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (compactFirst, compactVertFirst) = capture(last, names, originX, originY, cardHeight)
        assertNoVerticalOverlap(compactVertFirst)

        // Expand across boundary to roomy window (>= 675.dp).
        ui.runOnIdle { simulatedHeight = 720.dp; available = 10_000 }
        ui.waitForIdle()
        for (name in names) ui.onNodeWithText(name, useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("15 层", useUnmergedTree = true).assertIsDisplayed()
        assertFalse(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (roomyFirst, roomyVertFirst) = capture(last, names, originX, originY, cardHeight)
        assertNoVerticalOverlap(roomyVertFirst)

        // Return to compact boundary and confirm identical layout.
        ui.runOnIdle { simulatedHeight = 600.dp; available = 0 }
        ui.waitForIdle()
        assertTrue(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (compactSecond, compactVertSecond) = capture(last, names, originX, originY, cardHeight)
        assertNoVerticalOverlap(compactVertSecond)
        assertEquals(compactFirst, compactSecond)

        // Probe intermediate boundary computed from measured row heights.
        val titleHeight = roomyFirst.items.getValue(titleKey).height
        val footHeight = roomyFirst.items.getValue(footKey).height
        val firstTwoHeight = roomyFirst.items.getValue(names[1]).bottom - roomyFirst.items.getValue(names[0]).top
        val thirdHalf = roomyFirst.items.getValue(names[2]).height / 2
        val midRoom = titleHeight + footHeight + firstTwoHeight + thirdHalf

        ui.runOnIdle { simulatedHeight = 640.dp; available = midRoom }
        ui.waitForIdle()
        ui.onNodeWithText("卧推", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("深蹲", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (_, midVert) = capture(last, names, originX, originY, cardHeight)
        assertNoVerticalOverlap(midVert)

        // Return to roomy boundary and confirm identical layout.
        ui.runOnIdle { simulatedHeight = 720.dp; available = 10_000 }
        ui.waitForIdle()
        assertFalse(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (roomySecond, roomyVertSecond) = capture(last, names, originX, originY, cardHeight)
        assertNoVerticalOverlap(roomyVertSecond)
        assertEquals(roomyFirst, roomySecond)
    }

    @Test fun missingToFullAndRefreshConvergesAtSameHeight() {
        val names4 = listOf("卧推", "深蹲", "引体向上", "爬楼")
        val names5 = listOf("卧推", "深蹲", "引体向上", "划船", "爬楼")
        val session1 = makeSession(1)
        val session1Refreshed = makeSession(1, title = "上肢刷新", calories = 120)
        val session2 = makeSession(2)
        val emptyDetail = json("blocks" to emptyList<Any>())
        val fullDetail1 = makeBlocks(names4)
        val fullDetail2 = makeBlocks(names5)

        var last by mutableStateOf<Obj?>(null)
        var detail by mutableStateOf<Obj?>(null)
        var simulatedHeight by mutableStateOf(600.dp)
        var available by mutableIntStateOf(0)
        var originX = 0
        var originY = 0
        var cardHeight = 0

        ui.setContent {
            val curLast = last
            val curDetail = detail
            val tight = simulatedHeight < 675.dp
            val padding = if (tight) 8.dp else 12.dp
            FitTheme {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    if (curLast != null && curDetail != null) {
                        Box(Modifier.fillMaxWidth().onGloballyPositioned {
                            originX = it.positionInRoot().x.roundToInt()
                            originY = it.positionInRoot().y.roundToInt()
                            cardHeight = it.size.height
                        }) {
                            LastSession(curLast, curDetail, available, true, tight, padding)
                        }
                    }
                }
            }
        }

        // Missing data: card is not rendered.
        ui.waitForIdle()
        ui.onNodeWithText("上次训练 · 上肢", useUnmergedTree = true).assertDoesNotExist()

        // Empty detail blocks: header and footer render cleanly without arrow.
        ui.runOnIdle { last = session1; detail = emptyDetail }
        ui.waitForIdle()
        ui.onNodeWithText("上次训练 · 上肢", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText(sessionFooter(session1), useUnmergedTree = true).assertIsDisplayed()
        assertFalse(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (_, emptyVert) = capture(session1, emptyList(), originX, originY, cardHeight)
        assertNoVerticalOverlap(emptyVert)

        // Complete data in compact window.
        ui.runOnIdle { detail = fullDetail1 }
        ui.waitForIdle()
        ui.onNodeWithText("卧推", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("深蹲", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("本次刷新个人纪录", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (compactInitial, initialVert) = capture(session1, names4, originX, originY, cardHeight)
        assertNoVerticalOverlap(initialVert)

        // Expand, cross to roomy window and back; same id preserves expanded state.
        ui.onNodeWithContentDescription("展开").performClick()
        ui.waitForIdle()
        ui.onNodeWithText("15 层", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("收起"))
        val (_, expandedVert) = capture(session1, names4, originX, originY, cardHeight)
        assertNoVerticalOverlap(expandedVert)

        ui.runOnIdle { simulatedHeight = 720.dp; available = 10_000 }
        ui.waitForIdle()
        assertFalse(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        val (_, roomyExpandedVert) = capture(session1, names4, originX, originY, cardHeight)
        assertNoVerticalOverlap(roomyExpandedVert)

        ui.runOnIdle { simulatedHeight = 600.dp; available = 0 }
        ui.waitForIdle()
        ui.onNodeWithText("15 层", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("收起"))
        val (_, backExpandedVert) = capture(session1, names4, originX, originY, cardHeight)
        assertNoVerticalOverlap(backExpandedVert)

        // Refresh same session id with updated header, footer, and additional row.
        ui.runOnIdle { last = session1Refreshed; detail = fullDetail2 }
        ui.waitForIdle()
        ui.onNodeWithText("上次训练 · 上肢刷新", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText(sessionFooter(session1Refreshed), useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("划船", useUnmergedTree = true).assertIsDisplayed()
        ui.onNodeWithText("15 层", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(isDescPlaced("收起"))
        val (_, refreshedVert) = capture(session1Refreshed, names5, originX, originY, cardHeight)
        assertNoVerticalOverlap(refreshedVert)

        // Refresh to a new session id with matching content; expanded resets and layout matches initial.
        ui.runOnIdle { last = session2; detail = fullDetail1 }
        ui.waitForIdle()
        assertTrue(isDescPlaced("展开"))
        assertFalse(isDescPlaced("收起"))
        assertFalse(isTextPlaced("15 层"))
        val (compactFinal, finalVert) = capture(session2, names4, originX, originY, cardHeight)
        assertNoVerticalOverlap(finalVert)
        assertEquals(compactInitial, compactFinal)
    }
}
