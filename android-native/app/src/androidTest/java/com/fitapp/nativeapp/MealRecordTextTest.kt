package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class MealRecordTextTest {
    @get:Rule val ui = createComposeRule()
    private val summary = "12:15 · 3 项 · 436 大卡"

    private fun show(photo: Boolean, scale: Float) {
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = 390 }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)
            ) {
                FitTheme {
                    Line(Modifier.fillMaxWidth()) { MealRecordText("午餐", photo, summary) }
                }
            }
        }
    }

    @Test fun photoBadgeSitsByMealNameInsteadOfFollowingTheSummary() {
        show(true, 1f)
        val title = ui.onNodeWithText("午餐").getUnclippedBoundsInRoot()
        val badge = ui.onNodeWithText("照片").assertIsDisplayed().getUnclippedBoundsInRoot()
        val details = ui.onNodeWithText(summary).getUnclippedBoundsInRoot()
        assertTrue(badge.left - title.right in 0.dp..10.dp)
        assertTrue(badge.right < details.left)
        assertTrue(badge.top < title.bottom && title.top < badge.bottom)
    }

    @Test fun largeTextKeepsPhotoBadgeWithTheMealAndMovesDetailsBelow() {
        show(true, 1.4f)
        val badge = ui.onNodeWithText("照片").getUnclippedBoundsInRoot()
        val details = ui.onNodeWithText(summary).assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue(details.top >= badge.bottom)
    }

    @Test fun aMealWithoutPicturesHasNoPhotoBadge() {
        show(false, 1f)
        ui.onNodeWithText("照片").assertDoesNotExist()
        ui.onNodeWithText(summary).assertIsDisplayed()
    }
}
