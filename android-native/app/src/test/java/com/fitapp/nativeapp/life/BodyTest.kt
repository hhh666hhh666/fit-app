package com.fitapp.nativeapp

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class BodyTest {
    private val at = LocalDateTime.of(2026,1,2,12,5,45)

    @Test fun convertsJinWithoutInventingMissingMeasurements() {
        val row = measurement(mapOf("weight" to "138.1", "waist" to ""), true, at)
        assertEquals(69.05, row.getDouble("weight"), 0.0001)
        assertTrue(row.isNull("waist"))
        assertEquals("2026-01-02T12:05:00", row.getString("measuredAt"))
        assertEquals("138.0", displayMass("69", true))
    }

    @Test fun girthAloneIsValid() {
        val row = measurement(mapOf("chest" to "99"), false, at)
        assertTrue(row.isNull("weight"))
        assertEquals(99, row.getInt("chest"))
    }

    @Test fun rejectsEmptyOrOutOfRange() {
        listOf(emptyMap(), mapOf("bodyFat" to "2.9"), mapOf("weight" to "100.111"),
            mapOf("weight" to "0"), mapOf("hip" to "NaN")).forEach {
            assertTrue(runCatching { measurement(it, false, at) }.isFailure)
        }
    }
}
