package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class AlbumPageTest {
    @Test fun datesComeFromMealDayOrDiaryUploadAndMissingMetadataIsAllowed() {
        val photos = Arr().put(json("id" to 4, "logDate" to "2026-09-01", "meal" to "lunch",
            "createdAt" to "2026-09-02T00:01:04", "motion" to true)).put(json("id" to 3))
        val diet = albumPage("diet", photos)
        val diary = albumPage("diary", photos)
        assertEquals("2026-09-01", diet.first().date)
        assertEquals("2026-09-02", diary.first().date)
        assertEquals("/diet/photos/4", diet.first().path)
        assertEquals("/diary/photos/4", diary.first().path)
        assertEquals("2026-09-02 · 日记", diary.first().title)
        assertEquals("日记", diary.last().title)
        assertEquals("2026-09-01 · 午餐", diet.first().title)
        assertTrue(diet.first().motion)
        assertFalse(diary.last().motion)
        assertTrue(diary.last().date.isBlank())
        assertThrows(IllegalArgumentException::class.java) { albumPage("other", photos) }
        assertThrows(IllegalArgumentException::class.java) { AlbumRow("diary", 0) }
    }
}
