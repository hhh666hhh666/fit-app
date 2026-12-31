package com.fitapp.nativeapp

import org.junit.Assert.*
import org.junit.Test

class PlanStartTest {
    @Test fun scheduledPlanMovesToTopWithoutReorderingOthersOrMutatingSource() {
        val rows = (1..5).map { json("id" to it) }
        val displayed = orderedStartPlans(rows, rows[3])
        assertEquals(listOf(4, 1, 2, 3, 5), displayed.map { it.getInt("id") })
        assertEquals(listOf(1, 2, 3, 4, 5), orderedStartPlans(rows, null).map { it.getInt("id") })
        assertEquals(rows, orderedStartPlans(rows, rows.first()))
    }

    @Test fun cancelledRequestCannotStartOrUnlockAReplacementRequest() {
        val gate = PlanStartGate()
        val first = requireNotNull(gate.begin())
        assertNull(gate.begin())
        assertTrue(gate.cancelRead())
        val second = requireNotNull(gate.begin())
        assertFalse(gate.owns(first))
        gate.finish(first)
        assertTrue(gate.owns(second))
        assertNull(gate.begin())
        gate.finish(second)
        assertFalse(gate.busy)
    }

    @Test fun writingCannotBeDismissedOrDoubleSubmittedAndFailureAllowsRetry() {
        val gate = PlanStartGate()
        val ticket = requireNotNull(gate.begin())
        gate.writing(ticket)
        assertFalse(gate.cancelRead())
        assertNull(gate.begin())
        gate.finish(ticket)
        assertNotNull(gate.begin())
    }
}
