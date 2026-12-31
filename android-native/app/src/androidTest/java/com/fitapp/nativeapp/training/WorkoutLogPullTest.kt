package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.ui.test.junit4.createComposeRule
import java.time.YearMonth
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class WorkoutLogPullTest {
    @get:Rule val ui = createComposeRule()

    private fun row(id: Long) = json("id" to id, "createdAt" to "2026-12-25T10:00:00")
    private val old = WorkoutLogRows().append(List(50) { row(it + 1L) }).append(listOf(row(51)))
    private var owner by mutableLongStateOf(1L)
    private var month by mutableStateOf(YearMonth.of(2026, 12))
    private var revision by mutableIntStateOf(1)
    private var pullRevision by mutableIntStateOf(-1)
    private var records by mutableStateOf(old)
    private var loading by mutableStateOf(false)
    private var preview: WorkoutLogRows? = null

    private fun mount(initial: WorkoutLogRows = old) {
        records = initial
        ui.setContent {
            val shown = rememberLogPreview(owner, month, revision, pullRevision, records, loading)
            SideEffect { preview = shown }
        }
        ui.runOnIdle { assertNull(preview) }
    }

    private fun refresh(manual: Boolean = true) {
        revision++
        if (manual) pullRevision = revision
        records = WorkoutLogRows()
        loading = true
    }

    @Test fun repeatedPullKeepsSelectionVisibleUntilBothPagesAreVerified() {
        mount()
        val selection = setOf(51L)
        ui.runOnIdle { refresh() }
        ui.runOnIdle {
            assertSame(old, preview)
            assertEquals(0, records.offset)
            assertFalse(records.canDelete(selection, selection))
            records = records.append(List(50) { row(it + 1L) })
        }
        ui.runOnIdle {
            assertSame(old, preview)
            assertFalse(records.canDelete(selection, selection))
            refresh()
        }
        ui.runOnIdle {
            assertSame(old, preview)
            records = records.append(List(50) { row(it + 1L) })
        }
        ui.runOnIdle {
            assertSame(old, preview)
            records = records.append(listOf(row(52)))
            loading = false
        }
        ui.runOnIdle {
            assertNull(preview)
            assertFalse(records.canDelete(selection, selection))
            assertTrue(52L in records.ids)
        }
    }

    @Test fun failedSecondPageAndRetryUseOnlyTheVerifiedPrefix() {
        mount()
        ui.runOnIdle { refresh() }
        ui.runOnIdle { records = records.append(List(50) { row(it + 1L) }) }
        ui.runOnIdle {
            assertSame(old, preview)
            loading = false
        }
        ui.runOnIdle {
            assertNull(preview)
            assertEquals(50, records.offset)
            assertFalse(51L in records.ids)
            loading = true
        }
        ui.runOnIdle {
            assertNull(preview)
            records = records.append(listOf(row(51)))
            loading = false
        }
        ui.runOnIdle { assertEquals(51, records.offset) }
    }

    @Test fun monthAccountAndWriteInvalidateThePreviousFrame() {
        mount()
        ui.runOnIdle { month = month.minusMonths(1); refresh() }
        ui.runOnIdle { assertNull(preview); records = old; loading = false }
        ui.runOnIdle { owner++; refresh() }
        ui.runOnIdle { assertNull(preview); records = old; loading = false }
        ui.runOnIdle { refresh(manual = false) }
        ui.runOnIdle { assertNull(preview); records = old; loading = false }
        // 一次重组内先发生写入再下拉，最新 revision 虽然是手动下拉，也不能沿用写入前的列表。
        ui.runOnIdle { refresh(manual = false); refresh() }
        ui.runOnIdle { assertNull(preview) }
    }

    @Test fun verifiedEmptyMonthKeepsItsEmptyStateWhileRefreshing() {
        val empty = WorkoutLogRows().append(emptyList())
        mount(empty)
        ui.runOnIdle { refresh() }
        ui.runOnIdle { assertSame(empty, preview) }
    }
}
