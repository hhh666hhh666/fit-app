package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BodyCardsTest {
    @get:Rule val ui = createComposeRule()

    @Test fun unitsAndMissingMeasurements() {
        val overview = json(
            "latest" to json("weight" to 70, "date" to "2026-12-19"),
            "weekDiff" to -2,
            "weightSeries" to listOf(
                json("date" to "2026-12-17", "weight" to 72),
                json("date" to "2026-12-18", "weight" to 71),
                json("date" to "2026-12-19", "weight" to 69),
                json("date" to "2026-12-19", "weight" to 75)
            )
        )
        var jin by mutableStateOf(false)
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BodyCards(overview, jin) { jin = !jin }
                }
            }
        }
        ui.onNodeWithText("70.00").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("较上周 -2.00 kg").performScrollTo().assertIsDisplayed()
        val range = ui.onNodeWithText("72.00 → 69.00 kg").performScrollTo().assertIsDisplayed()
        val headerBottom = maxOf(range.getUnclippedBoundsInRoot().bottom,
            ui.onNodeWithText("体重").getUnclippedBoundsInRoot().bottom)
        // 69 至 72 kg 上下各留 20%，顶部刻度为 72.6 取整后的 73。
        val axis = ui.onNodeWithText("73").getUnclippedBoundsInRoot()
        assertTrue("首条刻度与体重切换栏或换行的区间读数之间应留空", axis.top - headerBottom >= 18.dp)
        ui.onNodeWithText("还没有围度记录，「记录今天的数据」里可以一起量").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("—").assertDoesNotExist()

        ui.onNodeWithText("切换至斤").assertDoesNotExist()
        ui.onNodeWithContentDescription("切换至斤").assert(hasStateDescription("70.00 kg"))
            .assertHasClickAction().performScrollTo().performClick()
        ui.onNodeWithText("140.0").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("较上周 -4.0 斤").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("144.0 → 138.0 斤").performScrollTo().assertIsDisplayed()

        ui.onNodeWithText("切换至千克").assertDoesNotExist()
        ui.onNodeWithContentDescription("切换至千克").assert(hasStateDescription("140.0 斤"))
            .assertHasClickAction().performScrollTo().performClick()
        ui.onNodeWithText("70.00").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("体脂").performScrollTo().performClick()
        ui.onNodeWithText("再记一次体脂，就能看到趋势线").performScrollTo().assertIsDisplayed()
    }

    @Test fun heldCursorShowsTheActualPointAndDisappearsOnRelease() {
        ui.setContent {
            FitTheme {
                Trend(listOf(70f, 71f, 72f), Modifier.height(180.dp).testTag("bodyTrend"),
                    labels = listOf("2026-12-17", "2026-12-18", "2026-12-19"), bodyAxes = true,
                    tooltip = { "测量点$it" })
            }
        }
        val chart = ui.onNodeWithTag("bodyTrend")
        chart.performTouchInput { down(percentOffset(.12f, .5f)) }
        ui.onNode(hasStateDescription("测量点0")).assertIsDisplayed()
        chart.performTouchInput { moveTo(percentOffset(.94f, .5f)) }
        ui.onNode(hasStateDescription("测量点2")).assertIsDisplayed()
        chart.performTouchInput { up() }
        ui.onNode(hasStateDescription("测量点2")).assertDoesNotExist()
    }

    @Test fun optionalFatAndGirth() {
        val overview = json(
            "latest" to json("weight" to 70, "date" to "2026-12-19"),
            "bodyFat" to json("value" to 18.3, "date" to "2026-12-19"),
            "girth" to json("waist" to 82.5, "date" to "2026-12-19")
        )
        ui.setContent {
            FitTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    BodyCards(overview, false) {}
                }
            }
        }
        ui.onNodeWithText("18.3%").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("82.5 cm").performScrollTo().assertIsDisplayed()
        ui.onAllNodesWithText("—").assertCountEquals(3)
    }
}
