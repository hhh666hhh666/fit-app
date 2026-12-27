package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class WorkoutLogRowsTest {
    private fun row(id: Long) = json("id" to id, "createdAt" to "2026-12-26T10:00:00")
    private fun page(from: Long) = List(50) { row(from + it) }

    @Test fun pageOverlapUsesRawOffsetsAndDoesNotSilentlyExtendSelection() {
        val first = WorkoutLogRows().append(page(1))
        val selected = emptySet<Long>().toggleScope(first.ids)
        assertEquals(50, selected.size)
        assertFalse(first.ended)
        val next = first.append(page(50))
        assertEquals(100, next.offset)
        assertEquals(99, next.rows.size)
        assertEquals((1L..99L).toList(), next.rows.map { it.getLong("id") })
        assertEquals(50, selected.size)
        assertEquals(next.ids, selected.toggleScope(next.ids))
        assertTrue(next.append(emptyList()).ended)
    }

    @Test fun invalidPageLeavesTheLastCompletePrefixAvailableForRetry() {
        val prefix = WorkoutLogRows().append(page(1))
        assertTrue(runCatching { prefix.append(listOf(row(51), row(-1))) }.isFailure)
        assertTrue(runCatching { prefix.append(page(1)) }.isFailure)
        assertEquals(50, prefix.offset)
        assertEquals(50, prefix.rows.size)
        assertFalse(prefix.ended)
        val retry = prefix.append(listOf(row(51)))
        assertTrue(retry.ended)
        assertEquals(51, retry.offset)
        assertEquals(51, retry.ids.size)
    }

    @Test fun confirmationRequiresExactlyTheSameVisibleRecords() {
        val first = WorkoutLogRows().append(page(1))
        val next = first.append(listOf(row(51)))
        val confirmed = setOf(1L, 51L)
        assertFalse(first.canDelete(confirmed, confirmed))
        assertFalse(next.canDelete(confirmed, setOf(1L, 50L)))
        assertFalse(next.canDelete(emptySet(), emptySet()))
        assertTrue(next.canDelete(confirmed, confirmed))
    }
}
