package com.fitapp.nativeapp

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoPanLimitTest {
    @Test fun squareImageInTallScreenOnlyTravelsAsFarAsItsFittedEdges() {
        val square = Size(500f, 500f)
        assertEquals(Offset.Zero, photoPanLimit(1440, 2883, square, 1f))
        assertEquals(Offset(720f, 0f), photoPanLimit(1440, 2883, square, 2f))
        assertEquals(Offset(1080f, 358.5f), photoPanLimit(1440, 2883, square, 2.5f))
    }

    @Test fun letterboxedAxesStayCenteredAndLimitsFollowTheViewport() {
        assertEquals(Offset(0f, 300f), photoPanLimit(800, 400, Size(100f, 400f), 2.5f))
        assertEquals(Offset(300f, 0f), photoPanLimit(400, 800, Size(400f, 100f), 2.5f))
        assertEquals(Offset.Zero, photoPanLimit(400, 800, Size.Zero, 3f))
    }

    @Test fun imageMovesOnlyWithinUnusedLetterboxSpace() {
        val landscape = Size(1440f, 960f)
        assertEquals(-72f, photoCenterShift(1440f, 2883f, landscape, 144f, 1f), 0f)
        assertEquals(-15f, photoCenterShift(1440f, 2883f, Size(1440f, 2853f), 144f, 1f), 0f)
        assertEquals(0f, photoCenterShift(1440f, 2883f, landscape, 144f, 4f), 0f)
        assertEquals(0f, photoCenterShift(1440f, 2883f, Size(720f, 1800f), 144f, 1f), 0f)
    }
}
