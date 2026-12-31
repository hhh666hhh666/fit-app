package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class BowelDraftTest {
    private val row = json("id" to 41, "kind" to "urine", "color" to 3, "bristol" to null,
        "occurredAt" to "2026-12-22 22:51:00", "note" to "初始")

    @Test fun switchingKindsKeepsBothSelectionsButOnlySendsApplicableValue() {
        val stool = BowelDraft.from(row).withKind("stool").toggleBristol(4)
        val urine = stool.withKind("urine")
        assertEquals(stool, urine.withKind("stool"))
        val first = stool.toPayload()
        assertEquals("stool", first.getString("kind"))
        assertEquals(4, first.getInt("bristol"))
        assertSame(Obj.NULL, first.get("color"))
        val second = urine.toPayload()
        assertEquals("urine", second.getString("kind"))
        assertEquals(3, second.getInt("color"))
        assertSame(Obj.NULL, second.get("bristol"))
        assertEquals("2026-12-22T22:51:00", second.getString("occurredAt"))
    }

    @Test fun eachOptionCanBeToggledOffIndependently() {
        val blank = BowelDraft.from(row).toggleColor(3)
        for (i in 1..7) {
            val selected = blank.toggleColor(i).withKind("stool").toggleBristol(i)
            assertEquals(i, selected.toPayload().getInt("bristol"))
            assertEquals(i, selected.withKind("urine").toPayload().getInt("color"))
            assertSame(Obj.NULL, selected.toggleBristol(i).toPayload().get("bristol"))
            assertSame(Obj.NULL, selected.withKind("urine").toggleColor(i).toPayload().get("color"))
        }
    }

    @Test fun cancelledEditsDoNotChangeTheSourceOrOtherRecords() {
        val original = BowelDraft.from(row)
        val next = original.withNote("  修订  ").copy(at = LocalDateTime.of(2026, 12, 21, 17, 25))
            .withKind("stool").toggleBristol(7)
        assertEquals(original, BowelDraft.from(row))
        assertEquals("修订", next.toPayload().getString("note"))
        assertEquals("2026-12-21T17:25:00", next.toPayload().getString("occurredAt"))
        val fresh = BowelDraft.from(json("kind" to "stool", "occurredAt" to "2026-12-22T11:00:00"))
        assertEquals(0, fresh.bristolType)
        assertEquals(0, fresh.urineColor)
        assertSame(Obj.NULL, fresh.withNote("  ").toPayload().get("note"))
        assertEquals(200, fresh.withNote("测".repeat(201)).toPayload().getString("note").length)
    }
}
