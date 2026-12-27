package com.fitapp.nativeapp

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiaryAlbumReviewTest {
    @Test fun onlySharedDiaryPhotosBlockBatchDelete() = runBlocking {
        val january = json("writtenAt" to "2026-01-03T09:10", "content" to "旧稿 ![图](diary-photo:17)").toString()
        val december = json("writtenAt" to "2026-12-12T12:03", "content" to "![餐](meal-photo:18)").toString()
        val stored = draftPhotoIds(listOf(january, december))
        assertEquals(setOf(17L), stored)
        val checked = mutableListOf<Long>()
        val blocked = diaryDeleteTouchesDraft(listOf(3L, 6L, 7L), stored, { emptySet() }) { id ->
            checked.add(id)
            if (id == 6L) "开头".repeat(400) + "![图](diary-photo:17)" else "![餐](meal-photo:17)"
        }
        assertTrue(blocked)
        assertEquals(listOf(3L, 6L), checked)
        assertFalse(diaryDeleteTouchesDraft(listOf(3L), stored, { emptySet() }) { "![图](diary-photo:18)" })
        assertFalse(diaryDeleteTouchesDraft(listOf(3L), emptySet(), { emptySet() }) { error("不需要读取正文") })
    }

    @Test fun pendingInsertAndReadFailureCannotBeIgnored() = runBlocking {
        var pending = setOf(7L)
        assertTrue(diaryDeleteTouchesDraft(listOf(1L), emptySet(), { pending }) { "![图](diary-photo:7)" })
        assertTrue(diaryDeleteTouchesDraft(listOf(2L), emptySet(), { pending }) {
            pending = setOf(11L)
            "![图](diary-photo:11)"
        })
        val failure = runCatching {
            diaryDeleteTouchesDraft(listOf(2L), emptySet(), { pending }) { throw ApiError(-2, "断网") }
        }.exceptionOrNull()
        assertEquals(-2, (failure as ApiError).code)
        assertTrue(runCatching { draftPhotoIds(listOf("{}")) }.isFailure)
    }

    @Test fun mixedPhotosUseIndependentIdsAndTapOrder() {
        val meal = AlbumRow("diet", 7).markdown()
        val diary = AlbumRow("diary", 7).markdown()
        val chosen = emptyList<String>().toggleDiaryPhoto(meal).toggleDiaryPhoto(diary)
        assertEquals(listOf("![图片](meal-photo:7)", "![图片](diary-photo:7)"), chosen)
        val reordered = chosen.toggleDiaryPhoto(meal).toggleDiaryPhoto(meal)
        assertEquals(listOf(diary, meal), reordered)
        val parsed = parseDiary(reordered.joinToString("\n"))
        assertEquals(listOf("diary", "diet"), parsed.map { it.body })
    }

    @Test fun galleryOffsetDoesNotTreatSentinelAsConsumed() {
        val records = (1L..25L).map { AlbumRow("diary", it, motion = it == 25L) }
        val state = DiaryPictures()
        state.append(records)
        assertEquals(24, state.offset)
        assertEquals(24, state.rows.size)
        assertTrue(state.more)
        state.append(records.takeLast(2))
        assertEquals(25, state.rows.size)
        assertTrue(state.rows.last().motion)
        assertFalse(state.more)
    }

    @Test fun readerSkipsMissingBlocksAndStartsAtTappedOccurrence() {
        val first = AlbumRow("diary", 5)
        val second = AlbumRow("diet", 5)
        val loaded = linkedMapOf(8 to first, 2 to first, 5 to second)
        assertNull(diaryViewer(loaded, 3))
        val deck = diaryViewer(loaded, 5)!!
        assertEquals(1, deck.index)
        assertEquals(2, deck.move(-1))
        assertEquals(8, deck.move(1))
        assertEquals(8, diaryViewer(loaded, 8)!!.move(1))
        assertEquals(2, diaryViewer(loaded, 2)!!.move(-1))
        loaded[3] = AlbumRow("diary", 8)
        assertEquals(3, diaryViewer(loaded, 5)!!.move(-1))
    }

    @Test fun otherYearsAndMotionDurationsAreReadable() {
        assertEquals("12月25日 周五", albumGroupLabel("2026-12-25", 2026))
        assertEquals("2025年12月25日 周四", albumGroupLabel("2025-12-25", 2026))
        assertEquals("日期未知", albumGroupLabel("", 2026))
        assertEquals("1.50 秒（1500 毫秒）", motionDurationLabel(1_500_000L))
        assertEquals("1.51 秒（1505 毫秒）", motionDurationLabel(1_505_000L))
    }
}
