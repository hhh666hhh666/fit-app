package com.fitapp.nativeapp

import android.content.res.Configuration
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

class BodyProfileFormTest {
    @get:Rule val ui = createComposeRule()

    private fun render(profile: Obj, width: Int, scale: Float): BodyProfileDraft {
        val draft = BodyProfileDraft(profile, mapOf("sedentary" to "久坐", "light" to "经常走动", "active" to "体力工作"))
        ui.setContent {
            val config = Configuration(LocalConfiguration.current).apply { screenWidthDp = width }
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalDensity provides Density(LocalDensity.current.density, scale)
            ) {
                FitTheme {
                    Column(Modifier.requiredWidth(width.dp).verticalScroll(rememberScrollState())
                        .padding(horizontal = PageGutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        BodyProfileFields(draft, LocalDate.of(2026, 1, 1))
                    }
                }
            }
        }
        return draft
    }

    @Test fun editPreservesBirthdayAndSavesTheFourCurrentFieldsTogether() {
        val draft = render(json("sex" to "male", "birthDate" to "1998-03-21", "heightCm" to 178.0,
            "activityLevel" to "light"), 390, 1f)
        ui.onNodeWithText("1998-03-21").assertHasClickAction()
        val height = ui.onNode(hasSetTextAction()).assertTextContains("178")
        val label = ui.onNodeWithText("身高（cm）").getUnclippedBoundsInRoot()
        val field = height.getUnclippedBoundsInRoot()
        assertTrue(label.right < field.left && label.top < field.bottom && label.bottom > field.top)
        val heading = ui.onNodeWithText("平时活动量").getUnclippedBoundsInRoot()
        val hint = ui.onNodeWithText("只算日常，训练另记").getUnclippedBoundsInRoot()
        assertTrue(heading.right < hint.left && hint.top < heading.bottom)

        ui.onNodeWithText("男").assertIsSelected()
        ui.onNodeWithText("女").performClick().assertIsSelected()
        ui.onNodeWithText("男").assertIsNotSelected()
        ui.onNodeWithText("经常走动").assertIsSelected()
        ui.onNodeWithText("体力工作").performScrollTo().performClick().assertIsSelected()
        ui.onNodeWithText("经常走动").assertIsNotSelected()
        height.performScrollTo().performTextReplacement("178.5")
        ui.runOnIdle {
            val payload = requireNotNull(draft.payloadOrNull())
            assertEquals(4, payload.length())
            assertEquals("female", payload.str("sex"))
            assertEquals("1998-03-21", payload.str("birthDate"))
            assertEquals(178.5, payload.getDouble("heightCm"), 0.0)
            assertEquals("active", payload.str("activityLevel"))
        }
    }

    @Test fun narrowLargeTypeKeepsActivityDetailsReadableAndTheWholeRowSelectable() {
        val draft = render(json(), 320, 1.6f)
        ui.onNodeWithText("选择日期").assertHasClickAction()
        ui.onNodeWithText("男").assertIsNotSelected()
        ui.onNodeWithText("女").assertIsNotSelected()
        ui.onNodeWithText("如 175").assertExists()
        val options = listOf(
            "久坐" to "办公室、几乎不走动（×1.2）",
            "经常走动" to "时不时起身、通勤走路（×1.35）",
            "体力工作" to "整天站着或搬东西（×1.5）"
        )
        for ((name, detail) in options) {
            val row = ui.onNode(hasText(name) and hasText(detail))
            row.performScrollTo().assertIsDisplayed().assertIsNotSelected()
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            val title = ui.onNodeWithText(name, useUnmergedTree = true).getUnclippedBoundsInRoot()
            val description = ui.onNodeWithText(detail, useUnmergedTree = true)
            assertTrue(title.bottom < description.getUnclippedBoundsInRoot().top)
            val layouts = mutableListOf<TextLayoutResult>()
            description.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            description.assertTextFits(detail, layouts.single())
            row.performClick().assertIsSelected()
        }
        ui.runOnIdle { assertNull(draft.payloadOrNull()) }
    }

    @Test fun incompleteOrOutOfRangeProfileCannotBeSubmitted() {
        val draft = BodyProfileDraft(json("heightCm" to 175.5), mapOf("light" to "经常走动"))
        assertEquals("175.5", draft.height)
        draft.birth = "1998-03-21"
        draft.level = "light"
        assertNull(draft.payloadOrNull())
        draft.sex = "female"
        draft.birth = ""
        assertNull(draft.payloadOrNull())
        draft.birth = "1998-03-21"
        draft.level = ""
        assertNull(draft.payloadOrNull())
        draft.level = "light"
        for (value in listOf("", "99.9", "250.1", "NaN")) {
            draft.height = value
            assertNull(value, draft.payloadOrNull())
        }
        for (value in listOf("100", "250")) {
            draft.height = value
            assertEquals(value.toDouble(), requireNotNull(draft.payloadOrNull()).getDouble("heightCm"), 0.0)
        }
    }
}
