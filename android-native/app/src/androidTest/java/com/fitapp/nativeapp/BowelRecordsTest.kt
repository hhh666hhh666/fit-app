package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BowelRecordsTest {
    @get:Rule val ui = createComposeRule()
    private val requests = mutableListOf<Uri>()
    private val opened = mutableListOf<Obj>()
    private val retry = "加载失败，点此重试"
    private lateinit var refresh: () -> Unit

    private fun note(index: Int) = "样本${index.toString().padStart(2, '0')}"
    private fun time(index: Int) = "11月9日 10:${60 - index}"
    private fun row(index: Int): SemanticsNodeInteraction {
        val urine = index % 2 == 0
        val prefix = if (urine) "浅黄" else "4 型 · 光滑的香肠状"
        return ui.onNode(hasClickAction() and hasText("$prefix · ${note(index)}") and
            hasText(if (urine) "小便" else "大便") and hasText(time(index)))
    }

    private fun samples(count: Int) = (1..count).map { index ->
        val urine = index % 2 == 0
        json("id" to 900L - index, "kind" to if (urine) "urine" else "stool",
            "occurredAt" to "2026-11-09T10:${60 - index}:00", "note" to note(index),
            "bristol" to if (urine) null else 4, "color" to if (urine) 2 else null)
    }

    private fun render(rows: List<Obj>, narrow: Boolean = false, beforePage: suspend (Int) -> Unit = {}) {
        val app = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app
        ui.waitUntil(15_000) { app.ready }
        suspend fun get(path: String): Arr {
            val uri = Uri.parse(path)
            requests += uri
            val offset = requireNotNull(uri.getQueryParameter("offset")).toInt()
            val limit = requireNotNull(uri.getQueryParameter("limit")).toInt()
            beforePage(offset)
            return Arr().apply { rows.drop(offset).take(limit).forEach { put(it) } }
        }
        ui.setContent {
            FitTheme {
                val scope = rememberCoroutineScope()
                SideEffect { refresh = { scope.launch { app.refreshFromPull() } } }
                val scale = if (narrow) 1.5f else 1f
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Box(Modifier.width(if (narrow) 320.dp else 390.dp)) {
                        Page(app, "排便记录", restoreList = true) {
                            BowelRecords(app, get = ::get) { opened.add(it) }
                        }
                    }
                }
            }
        }
    }

    private fun checkRequests(vararg offsets: Int) = ui.runOnIdle {
        assertEquals(offsets.toList(), requests.map { it.getQueryParameter("offset")!!.toInt() })
        requests.forEach {
            assertEquals("/bowel", it.path)
            assertEquals("31", it.getQueryParameter("limit"))
        }
    }

    @Test fun emptyRecordsOfferNeitherNavigationNorTotal() {
        render(emptyList())
        ui.onNodeWithText("还没有记录，点上面的按钮记第一次。").assertIsDisplayed()
        ui.onNodeWithText("共 0 条").assertDoesNotExist()
        ui.onNodeWithText("加载更多").assertDoesNotExist()
        checkRequests(0)
    }

    @Test fun refreshRetainsRowsAndFooterWithoutASecondIndicator() {
        val initial = CompletableDeferred<Unit>()
        val replacement = CompletableDeferred<Unit>()
        val rows = samples(2).toMutableList()
        render(rows) {
            if (requests.size == 1) initial.await() else replacement.await()
        }
        val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo) and
            hasAnyAncestor(hasScrollAction())
        val spinner = ui.onNode(progress).fetchSemanticsNode().size
        assertEquals(spinner.height, spinner.width)
        initial.complete(Unit)
        val total = ui.onNodeWithText("共 2 条")
        val position = total.assertIsDisplayed().getUnclippedBoundsInRoot()
        ui.runOnIdle { refresh() }
        checkRequests(0, 0)
        ui.onAllNodes(progress).assertCountEquals(0)
        assertEquals(position, total.getUnclippedBoundsInRoot())
        row(2).assertExists()
        ui.runOnIdle {
            rows.removeAt(1)
            replacement.complete(Unit)
        }
        row(2).assertDoesNotExist()
        ui.onNodeWithText("共 1 条").assertIsDisplayed()
    }

    @Test fun exactThirtyStopsAtTheLastRecord() {
        render(samples(30))
        ui.onNodeWithText("共 30 条").performScrollTo().assertIsDisplayed()
        row(30).assertIsDisplayed()
        ui.onAllNodesWithText("样本", substring = true).assertCountEquals(30)
        for (label in listOf("上一页", "下一页", "加载更多", "本页没有记录")) {
            ui.onNodeWithText(label).assertDoesNotExist()
        }
        checkRequests(0)
    }

    @Test fun narrowBottomAppendRetainsRowsAndRetriesTheSameOffset() {
        val failure = CompletableDeferred<Unit>()
        var firstAppend = true
        render(samples(32), narrow = true) { offset ->
            if (offset == 30 && firstAppend) {
                firstAppend = false
                failure.await()
                throw IOException()
            }
        }
        row(1).assertIsDisplayed()
        ui.onNodeWithText(note(31), substring = true).assertDoesNotExist()
        ui.onNodeWithText("共 30 条").assertDoesNotExist()
        checkRequests(0)

        ui.onNodeWithText("加载更多").performScrollTo()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("加载更多").fetchSemanticsNodes().isEmpty() }
        checkRequests(0, 30)
        row(1).assertExists()
        row(30).assertExists()
        failure.complete(Unit)
        ui.waitUntil(5_000) { ui.onAllNodesWithText(retry).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(retry).performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("样本", substring = true).assertCountEquals(30)
        row(1).assertExists()
        row(30).assertExists()
        ui.onNodeWithText("共 30 条").assertDoesNotExist()
        checkRequests(0, 30)
        ui.onNodeWithText(retry).performClick()

        ui.onNodeWithText("共 32 条").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("样本", substring = true).assertCountEquals(32)
        ui.onNodeWithText(retry).assertDoesNotExist()
        ui.onNodeWithText("加载更多").assertDoesNotExist()
        row(31).performScrollTo().assertIsDisplayed()
        val last = row(32).performScrollTo().assertIsDisplayed()
        val date = ui.onNodeWithText(time(32), useUnmergedTree = true).assertIsDisplayed()
        val detail = ui.onNodeWithText("浅黄 · ${note(32)}", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(date.getUnclippedBoundsInRoot().bottom <= detail.getUnclippedBoundsInRoot().top)
        last.performClick()
        row(1).performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(listOf(868L, 899L), opened.map { it.getLong("id") }) }
        checkRequests(0, 30, 30)
    }

    @Test fun narrowLongNoteLeavesBadgeDateAndEditAffordanceVisible() {
        val note = "饮水".repeat(100)
        val item = samples(1).single().put("note", note).put("occurredAt", "2026-11-09 08:05:20")
        render(listOf(item), narrow = true)
        val dateText = "11月9日 08:05"
        val detailText = "4 型 · 光滑的香肠状 · $note"
        val record = ui.onNode(hasText(dateText) and hasText(detailText) and hasClickAction()).assertIsDisplayed()
        fun layout(node: SemanticsNodeInteraction): TextLayoutResult {
            val layouts = mutableListOf<TextLayoutResult>()
            val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
            assertTrue(action?.invoke(layouts) == true)
            return layouts.single()
        }
        val badge = ui.onNodeWithText("大便", useUnmergedTree = true).assertIsDisplayed()
        val date = ui.onNodeWithText(dateText, useUnmergedTree = true).assertIsDisplayed()
        val detail = ui.onNodeWithText(detailText, useUnmergedTree = true).assertIsDisplayed()
        badge.assertTextFits("大便", layout(badge))
        val dateLayout = layout(date)
        val noteLayout = layout(detail)
        date.assertTextFits(dateText, dateLayout)
        assertEquals(1, dateLayout.lineCount)
        assertEquals(1, noteLayout.lineCount)
        assertTrue(noteLayout.isLineEllipsized(0))
        val dateBounds = date.getUnclippedBoundsInRoot()
        val noteBounds = detail.getUnclippedBoundsInRoot()
        assertTrue(badge.getUnclippedBoundsInRoot().right <= dateBounds.left)
        assertTrue(dateBounds.bottom <= noteBounds.top)
        assertTrue(noteBounds.right + 16.dp <= record.getUnclippedBoundsInRoot().right)
        record.performClick()
        ui.runOnIdle { assertEquals(note, opened.single().getString("note")) }
    }

    @Test fun invalidTimestampDoesNotBecomeCurrentTime() {
        val item = samples(1).single().put("occurredAt", "2026-02-30T13:12:00")
        render(listOf(item))
        ui.onNodeWithText("时间无效").assertIsDisplayed()
        assertThrows(java.time.format.DateTimeParseException::class.java) { BowelDraft.from(item) }
    }
}
