package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class BodyProfileGeometryTest {
    @get:Rule val ui = createComposeRule()

    @Test fun incompleteProfileLeavesRoomBeforeWeight() = checkProfile(390, 1f)

    @Test fun narrowProfileKeepsWrappedHintClearOfEditButton() = checkProfile(320, 1.6f)

    @Test fun phoneProfileShowsFourColumnsAndKeepsCentimetersWithTheValue() =
        checkMeasurements(393, 1f, columns = 4)

    @Test fun narrowProfilePairsMeasurementsWithoutSplittingNumbersOrUnits() =
        checkMeasurements(320, 1.6f, columns = 2)

    private fun checkMeasurements(width: Int, scale: Float, columns: Int) {
        val energy = json("complete" to true, "totalKcal" to 2260)
        val person = json("complete" to true, "sex" to "male", "age" to 29, "heightCm" to 178.0,
            "activityLevel" to "light", "energy" to energy)
        val overview = json(
            "latest" to json("weight" to 70.1, "date" to "2026-12-25"),
            "weekDiff" to -0.2, "bodyFat" to json("value" to 17, "date" to "2026-12-24"),
            "girth" to json("chest" to 97, "waist" to 77, "hip" to 93, "arm" to 34, "date" to "2026-12-21")
        )
        var edits = 0
        var explained = 0
        ui.setContent {
            FitTheme {
                val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
                CompositionLocalProvider(LocalConfiguration provides config,
                    LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        BodyProfileCard(person, onEdit = { edits++ }, onExplain = { explained = it.getInt("totalKcal") })
                        BodyCards(overview, jin = true) {}
                    }
                }
            }
        }
        fun singleLine(text: String): TextLayoutResult {
            val node = ui.onNodeWithText(text, useUnmergedTree = true)
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
            return layouts.single().also {
                node.assertTextFits(text, it)
                assertEquals(text, 1, it.lineCount)
            }
        }
        fun checkGrid(vararg texts: String) {
            val bounds = texts.map { text ->
                singleLine(text)
                ui.onNodeWithText(text).getUnclippedBoundsInRoot()
            }
            bounds.chunked(columns).forEach { row ->
                row.zipWithNext().forEach { (a, b) ->
                    assertTrue(a.right < b.left)
                    assertEquals(a.top.value, b.top.value, .5f)
                }
            }
            if (columns == 2) assertTrue(bounds[1].bottom < bounds[2].top)
        }
        checkGrid("性别", "年龄", "身高", "活动量")
        checkGrid("男", "29", "178 cm", "经常走动")
        checkGrid("97 cm", "77 cm", "93 cm", "34 cm")
        val mass = singleLine("140.2")
        val unit = singleLine("斤")
        assertTrue(mass.layoutInput.style.fontSize.value > unit.layoutInput.style.fontSize.value)
        fun baseline(text: String, result: TextLayoutResult) =
            ui.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y + result.firstBaseline
        assertEquals(baseline("140.2", mass), baseline("斤", unit), 1f)
        listOf("12月25日 · 最近一次", "较上周 -0.4 斤", "17.0%", "12月24日", "12月21日 测定").forEach {
            singleLine(it)
        }
        ui.onNodeWithText("编辑").performScrollTo().performClick()
        ui.onNodeWithText("怎么算的").performScrollTo().performClick()
        ui.runOnIdle {
            assertEquals(1, edits)
            assertEquals(2260, explained)
        }
    }

    private fun checkProfile(width: Int, scale: Float) {
        var edits = 0
        ui.setContent {
            FitTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    Column(Modifier.width(width.dp).verticalScroll(rememberScrollState()).padding(horizontal = PageGutter),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        BodyProfileCard(json(), onEdit = { edits++ }, onExplain = { error("档案尚未填写") })
                        BodyCards(json(), jin = false) {}
                    }
                }
            }
        }
        fun bounds(text: String) = ui.onNodeWithText(text).getUnclippedBoundsInRoot()
        val title = bounds("个人档案")
        val empty = bounds("还没填个人档案")
        val hint = bounds("填一下性别、生日、身高和活动量，就能算出每天消耗。")
        val button = bounds("去填写")
        val weight = bounds("当前体重")
        assertTrue(empty.top - title.bottom >= 21.dp)
        assertTrue(hint.top - empty.bottom >= 6.dp)
        assertTrue(button.top - hint.bottom >= 10.dp)
        assertTrue(weight.top - button.bottom >= 65.dp)
        assertTrue(weight.bottom < bounds("基础围度").top)
        ui.onNodeWithText("去填写").performScrollTo().assertIsDisplayed().performClick()
        ui.runOnIdle { assertEquals(1, edits) }
    }
}
