package com.fitapp.nativeapp

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class MeasurementReviewTest {
    @Test fun keepOnlyUntouchedPrefillsWhenWeightCleared() {
        val values = mapOf("weight" to "", "chest" to "97", "waist" to "77", "note" to "手填")
        val date = "2026-12-25"
        assertEquals("已预填 2026-12-25 的胸围，没量的项目请清空", bodyPrefillHint(date, values, setOf("waist")))
        assertNull(bodyPrefillHint(date, values, setOf("waist", "chest")))
        assertNull(bodyPrefillHint("", values, emptySet()))
        val result = measurement(values + ("weight" to "135.0"), true, LocalDateTime.of(2026, 12, 26, 10, 30))
        assertEquals(67.5, result.getDouble("weight"), 0.0)
        assertEquals(97, result.getInt("chest"))
        assertEquals(77, result.getInt("waist"))
    }

    @Test fun switchingDisplayUnitsNeverRewritesUntouchedPrecision() {
        val at = LocalDateTime.of(2026, 12, 26, 10, 30)
        val other = mapOf("waist" to "77", "note" to "只改备注和腰围")
        val original = BodyWeightInput("69.03", jin = true)
        assertEquals("138.1", original.text)
        val payload = original.payload(other, at)
        assertEquals(69.03, payload.getDouble("weight"), 0.0)
        assertEquals(77, payload.getInt("waist"))
        assertEquals("只改备注和腰围", payload.getString("note"))
        assertEquals("69.03", original.switchTo(false).text)
        val typed = BodyWeightInput("", jin = false, typed = "69.03").switchTo(true)
        assertEquals("138.1", typed.text)
        assertEquals("69.03", typed.switchTo(false).text)
        assertEquals(69.03, typed.payload(other, at).getDouble("weight"), 0.0)
        val replaced = typed.copy(typed = "138.3")
        assertEquals("69.15", replaced.switchTo(false).text)
        assertEquals(69.15, replaced.payload(other, at).getDouble("weight"), 0.0)
        assertTrue(typed.copy(typed = "").switchTo(false).payload(other, at).isNull("weight"))
        assertThrows(IllegalArgumentException::class.java) { typed.copy(typed = "138.32").switchTo(false) }
    }

    @Test fun recordCountAndSentinelAgree() {
        assertEquals("共 20 条", bodyPageLabel(0, 20, 20))
        assertEquals("第 1 / 2 页", bodyPageLabel(0, 21, 21))
        assertEquals("第 2 / 3 页", bodyPageLabel(1, 21, 41))
        assertEquals("第 2 / 2 页", bodyPageLabel(1, 20, 40))
        assertEquals("第 1 页", bodyPageLabel(0, 21, -1))
        assertEquals("第 1 页", bodyPageLabel(0, 21, 20))
    }

    @Test fun energyStepsUseServerValuesAndRequireCompleteInputs() {
        val data = json("sex" to "female", "weightKg" to 60, "heightCm" to 168, "age" to 30, "bmr" to 1339)
        assertEquals("10 × 60 kg + 6.25 × 168 cm − 5 × 30 岁 − 161 ≈ 1339 大卡", energySubstitution(data))
        data.put("sex", "male").put("bmr", 1505)
        assertTrue(energySubstitution(data)!!.endsWith("+ 5 ≈ 1505 大卡"))
        data.remove("age")
        assertNull(energySubstitution(data))
    }

    @Test fun unsavedKindIsNotPresentedAsRecorded() {
        assertEquals("已记一次小便", bowelEditTitle(true, "urine", "urine"))
        assertEquals("改为大便（待保存）", bowelEditTitle(true, "urine", "stool"))
        assertEquals("改为小便（待保存）", bowelEditTitle(true, "stool", "urine"))
        assertEquals("编辑记录", bowelEditTitle(false, "stool", "urine"))
        assertEquals("编辑记录", bowelEditTitle(true, "unknown", "unknown"))
    }
}
