package com.example.fitapp.module.nutrition.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EntryTimeTest {

    private final LocalDate today = LocalDate.of(2026, 12, 10);

    @Test
    void usesCurrentClockAtBothEdgesOfTheWindow() {
        assertEquals(LocalTime.of(6, 0), EntryTime.resolve(null, today, "breakfast", today.atTime(6, 0)));
        assertEquals(LocalTime.of(10, 0), EntryTime.resolve(null, today, "breakfast", today.atTime(10, 0)));
        assertEquals(LocalTime.of(8, 0), EntryTime.resolve(null, today, "breakfast", today.atTime(5, 59)));
        assertEquals(LocalTime.of(8, 0), EntryTime.resolve(null, today, "breakfast", today.atTime(10, 1)));
    }

    @Test
    void respectsExplicitTimeAndTheOtherMealOrDrinkDefaults() {
        var now = today.atTime(10, 1);
        assertEquals(LocalTime.of(10, 1), EntryTime.resolve("10:01", today, "breakfast", now));
        assertEquals(LocalTime.NOON, EntryTime.resolve(null, today.minusDays(1), "lunch", now));
        assertEquals(LocalTime.of(10, 1), EntryTime.resolve(null, today.minusDays(1), "snack", now));
        assertEquals(LocalTime.of(10, 1), EntryTime.resolve(null, today, null, now));
    }
}
