package com.fitapp.nativeapp

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test

class DiaryInsertRestoreTest {
    @get:Rule val ui = createComposeRule()
    private val app get() = (InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as FitApplication).app

    private val photo7 = photoMarkdown("diary", 7L)
    private val photo8 = photoMarkdown("diary", 8L)
    private val photo9 = photoMarkdown("diary", 9L)
    private val photo10 = photoMarkdown("diary", 10L)
    private val photo11 = photoMarkdown("diary", 11L)

    private fun <T> main(block: suspend FitApp.() -> T): T =
        runBlocking { withContext(Dispatchers.Main) { app.block() } }

    private fun guard() {
        Assume.assumeTrue(BuildConfig.API == "http://10.0.2.2:8083/api")
        ui.waitUntil(15_000L) { app.ready }
        assertTrue(app.userId == 0L && app.uploads.isEmpty() && app.stack.size == 1)
    }

    private suspend fun FitApp.uniqueNegativeId(): Long {
        while (true) {
            val candidate = -(UUID.randomUUID().mostSignificantBits and Long.MAX_VALUE)
            if (candidate < 0L && memoryDraft(this, candidate) == null && load(draftKey(candidate)) == null) {
                return candidate
            }
        }
    }

    private fun FitApp.newDraft(id: Long): Draft = Draft(
        this,
        id,
        json(
            "title" to "",
            "content" to "",
            "writtenAt" to LocalDateTime.now().format(minuteFormat)
        ),
        restored = false
    )

    private suspend fun FitApp.awaitSaved(id: Long, expectedRev: Long, expectedContent: String): Obj =
        withTimeout(10_000L) {
            var saved: Obj? = null
            while (saved == null) {
                val raw = load(draftKey(id))
                val parsed = raw?.let { Obj(it) }
                if (parsed != null && parsed.optLong("revision") == expectedRev) {
                    saved = parsed
                } else {
                    delay(25L)
                }
            }
            assertEquals(expectedContent, saved.str("content"))
            saved
        }

    private fun assertPhotos(expectedIds: List<Long>, content: String) {
        assertEquals(expectedIds, parseDiary(content).filter { it.kind == "photo" }.map { it.key.toLong() })
    }

    private suspend fun FitApp.verifySavedAndRestore(
        id: Long,
        draft: Draft,
        expectedRev: Long,
        expectedContent: String,
        expectedIds: List<Long>
    ): Draft {
        val saved = awaitSaved(id, expectedRev, expectedContent)
        assertTrue(draft.dirty)
        assertFalse(draft.failed)
        assertEquals(draft.title, saved.str("title"))
        assertEquals(draft.at.format(minuteFormat), saved.str("writtenAt"))
        assertFalse(saved.optBoolean("pending"))

        draft.closed = true
        assertNull(memoryDraft(this, id))

        val restored = draftFor(this, id)
        assertNotSame(draft, restored)
        assertTrue(restored.dirty)
        assertFalse(restored.failed)
        assertFalse(restored.uncertain)
        assertEquals(draft.title, restored.title)
        assertEquals(draft.at, restored.at)
        assertEquals(expectedContent, restored.value.text)
        assertPhotos(expectedIds, restored.value.text)
        return restored
    }

    private fun cleanupDraft(id: Long, vararg instances: Draft?) {
        main {
            assertEquals(0L, userId)
            for (instance in instances.toList() + memoryDraft(this, id)) {
                if (instance == null) continue
                withTimeout(10_000L) {
                    while (instance.saving) delay(25L)
                }
                if (!instance.current) continue
                instance.picker = null
                instance.dirty = false
                instance.releaseIfClean()
                instance.closed = true
            }
            store(draftKey(id), null)
            assertNull(memoryDraft(this, id))
            assertNull(load(draftKey(id)))
        }
    }

    @Test fun deletingPreviousPhotoLineKeepsFollowingPhotoIntactAcrossInsertAndRestore() {
        guard()
        var id = 0L
        var draft: Draft? = null
        var restored: Draft? = null
        try {
            main {
                id = uniqueNegativeId()
                val current = newDraft(id)
                draft = current

                val initial = "$photo7\n$photo8\n"
                current.edit(TextFieldValue(initial, TextRange(initial.length)))
                val mark9 = current.positions.track("$photo7\n".length)
                current.edit(TextFieldValue("$photo8\n", TextRange(0)))
                current.insert(mark9, photo9)

                val expected = "$photo9\n$photo8\n"
                assertEquals(expected, current.value.text)
                assertEquals(TextRange("$photo9\n".length), current.value.selection)
                assertPhotos(listOf(9L, 8L), current.value.text)

                restored = verifySavedAndRestore(id, current, 3L, expected, listOf(9L, 8L))
            }
        } finally {
            if (id < 0L) cleanupDraft(id, draft, restored)
        }
    }

    @Test fun reversedSelectionTracksDeletedLineInsertAndRestoresIntact() {
        guard()
        var id = 0L
        var draft: Draft? = null
        var restored: Draft? = null
        try {
            main {
                id = uniqueNegativeId()
                val current = newDraft(id)
                draft = current

                val initial = "$photo7\n$photo8\n"
                current.edit(TextFieldValue(initial, TextRange(initial.length)))
                val mark9 = current.positions.track("$photo7\n".length)
                current.edit(TextFieldValue("$photo8\n", TextRange(photo8.length, 0)))
                current.insert(mark9, photo9)

                val expected = "$photo9\n$photo8\n"
                val shift = "$photo9\n".length
                val expectedSelection = TextRange(shift + photo8.length, shift)
                assertEquals(expected, current.value.text)
                assertEquals(expectedSelection, current.value.selection)
                assertTrue(current.value.selection.start > current.value.selection.end)
                assertEquals(photo8, current.value.text.substring(current.value.selection.min, current.value.selection.max))
                assertPhotos(listOf(9L, 8L), current.value.text)

                restored = verifySavedAndRestore(id, current, 3L, expected, listOf(9L, 8L))
            }
        } finally {
            if (id < 0L) cleanupDraft(id, draft, restored)
        }
    }

    @Test fun outOfOrderDualPendingAnchorsAndCancelledMarkPreserveOrderSelectionAndRestore() {
        guard()
        var id = 0L
        var draft: Draft? = null
        var restored: Draft? = null
        try {
            main {
                id = uniqueNegativeId()
                val current = newDraft(id)
                draft = current

                val initial = "$photo7\n$photo8\n"
                current.edit(TextFieldValue(initial, TextRange(initial.length)))
                val insertAt = "$photo7\n".length
                val markFirst = current.positions.track(insertAt)
                val markCanceled = current.positions.track(insertAt)
                val markSecond = current.positions.track(insertAt)

                current.edit(TextFieldValue("$photo8\n", TextRange(photo8.length, 0)))
                current.positions.remove(markCanceled)

                current.insert(markSecond, photo11)
                val afterFirstInsert = "$photo11\n$photo8\n"
                val shift1 = "$photo11\n".length
                val selectionAfterFirst = TextRange(shift1 + photo8.length, shift1)
                assertEquals(afterFirstInsert, current.value.text)
                assertEquals(selectionAfterFirst, current.value.selection)
                assertTrue(current.value.selection.start > current.value.selection.end)
                assertEquals(photo8, current.value.text.substring(current.value.selection.min, current.value.selection.max))

                current.insert(markCanceled, photo10)
                assertEquals(afterFirstInsert, current.value.text)
                assertEquals(selectionAfterFirst, current.value.selection)

                current.insert(markFirst, photo9)
                val expected = "$photo9\n$photo11\n$photo8\n"
                val shift2 = "$photo9\n".length
                val expectedSelection = TextRange(shift2 + shift1 + photo8.length, shift2 + shift1)
                assertEquals(expected, current.value.text)
                assertEquals(expectedSelection, current.value.selection)
                assertTrue(current.value.selection.start > current.value.selection.end)
                assertEquals(photo8, current.value.text.substring(current.value.selection.min, current.value.selection.max))
                assertPhotos(listOf(9L, 11L, 8L), current.value.text)

                restored = verifySavedAndRestore(id, current, 4L, expected, listOf(9L, 11L, 8L))
            }
        } finally {
            if (id < 0L) cleanupDraft(id, draft, restored)
        }
    }

    @Test fun threeUploadsFinishingThirdFirstSecondKeepEditsAndRevisionAfterRestore() {
        guard()
        var id = 0L
        var draft: Draft? = null
        var restored: Draft? = null
        try {
            main {
                id = uniqueNegativeId()
                val current = newDraft(id)
                draft = current
                val ref = refMarkdown(json("kind" to "workout", "key" to "workout:1", "title" to "晨练"))
                val tail = "$ref\n$photo8\n后"
                val initial = "前\n$photo7\n$tail"
                current.edit(TextFieldValue(initial, TextRange(initial.indexOf(ref))))
                val marks = List(3) { current.positions.track(current.value.selection.min) }

                current.edit(current.value.copy(selection = TextRange(1)))
                current.edit(TextFieldValue("前文\n$photo7\n$tail", TextRange(2)))
                current.insert(marks[2], photo11)
                val partial = "前文\n$photo7\n$photo11\n$tail"
                assertEquals(TextRange(2), current.value.selection)
                awaitSaved(id, 3L, partial)

                current.edit(current.value.copy(selection = TextRange(partial.length)))
                current.edit(TextFieldValue("${partial}文", TextRange(partial.length + 1)))
                current.insert(marks[0], photo9)
                val two = "前文\n$photo7\n$photo9\n$photo11\n${tail}文"
                assertEquals(two, current.value.text)
                assertEquals(TextRange(two.length), current.value.selection)

                current.edit(current.value.copy(selection = TextRange(0, 2)))
                val shortened = "首" + two.drop(2)
                current.edit(TextFieldValue(shortened, TextRange(1)))
                current.edit(current.value.copy(selection = TextRange(shortened.length)))
                current.edit(TextFieldValue("$shortened!", TextRange(shortened.length + 1)))
                current.insert(marks[1], photo10)
                val expected = "首\n$photo7\n$photo9\n$photo10\n$photo11\n${tail}文!"
                assertEquals(TextRange(expected.length), current.value.selection)

                // 五次文字变更和三次插图，单独移动光标不增加版本。
                val reopened = verifySavedAndRestore(id, current, 8L, expected, listOf(7L, 9L, 10L, 11L, 8L))
                restored = reopened
                assertEquals(MdBlock("ref", "晨练", "workout:1"), parseDiary(reopened.value.text)[5])
                reopened.edit(TextFieldValue("$expected\n续写"))
                awaitSaved(id, 9L, "$expected\n续写")
            }
        } finally {
            if (id < 0L) cleanupDraft(id, draft, restored)
        }
    }

    @Test fun discardedDraftIgnoresLateInsertAndRemovesOnlyItsLocalKey() {
        guard()
        var id = 0L
        var draft: Draft? = null
        var reopened: Draft? = null
        try {
            main {
                id = uniqueNegativeId()
                val current = draftFor(this, id)
                draft = current

                val initial = "$photo7\n$photo8\n"
                current.edit(TextFieldValue(initial, TextRange(initial.length)))
                val pending = current.positions.track("$photo7\n".length)
                awaitSaved(id, 1L, initial)

                current.discard()
                withTimeout(10_000L) {
                    while (current.current || current.saving || memoryDraft(this@main, id) != null || load(draftKey(id)) != null) {
                        delay(25L)
                    }
                }

                current.insert(pending, photo9)
                assertFalse(current.current)
                assertNull(memoryDraft(this, id))
                assertNull(load(draftKey(id)))

                val fresh = draftFor(this, id)
                reopened = fresh
                assertNotSame(current, fresh)
                assertFalse(fresh.dirty)
                assertEquals("", fresh.value.text)
                assertNull(load(draftKey(id)))
            }
        } finally {
            if (id < 0L) cleanupDraft(id, draft, reopened)
        }
    }
}
