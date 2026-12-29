package com.fitapp.nativeapp

import android.app.DatePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

private val profileSexes = listOf("male", "female")
private val profileActivityHints = mapOf(
    "sedentary" to "办公室、几乎不走动（×1.2）",
    "light" to "时不时起身、通勤走路（×1.35）",
    "active" to "整天站着或搬东西（×1.5）"
)

internal class BodyProfileDraft(profile: Obj, val activities: Map<String, String>) {
    var sex by mutableStateOf(profile.str("sex"))
    var birth by mutableStateOf(profile.str("birthDate"))
    var height by mutableStateOf(profile.str("heightCm").toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString().orEmpty())
    var level by mutableStateOf(profile.str("activityLevel"))

    fun payloadOrNull(): Obj? {
        val cm = height.toDoubleOrNull() ?: return null
        if (sex.isBlank() || birth.isBlank() || level !in activities || cm !in 100.0..250.0) return null
        return json("sex" to sex, "birthDate" to birth, "heightCm" to cm, "activityLevel" to level)
    }
}

@Composable
internal fun BodyProfileFields(draft: BodyProfileDraft, today: LocalDate) {
    val context = LocalContext.current
    val keyboard = LocalSoftwareKeyboardController.current
    BodyGroup {
        BodyFormRow {
            Label("性别", Modifier.weight(1f), size = 13, color = Muted)
            BodyChoice(listOf("男", "女"), profileSexes.indexOf(draft.sex)) {
                keyboard?.hide()
                draft.sex = profileSexes[it]
            }
        }
        BodyRule()
        BodyDateRow("出生日期", draft.birth.ifBlank { "选择日期" }) {
            keyboard?.hide()
            val date = draft.birth.takeIf { it.isNotBlank() }?.let(LocalDate::parse) ?: today.minusYears(25)
            DatePickerDialog(context, { _, year, month, day ->
                draft.birth = LocalDate.of(year, month + 1, day).toString()
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        BodyRule()
        BodyFormRow {
            Label("身高（cm）", size = 13, color = Muted)
            BodyInput(draft.height, { draft.height = it }, "身高（cm）", Modifier.weight(1f), hint = "如 175")
        }
    }
    BodyGroup {
        ActivityHeading()
        Column(Modifier.selectableGroup()) {
            draft.activities.entries.forEachIndexed { index, (key, name) ->
                if (index > 0) BodyRule()
                val selected = key == draft.level
                Line(Modifier.fillMaxWidth().fitSelectable(selected, role = Role.RadioButton) {
                    keyboard?.hide()
                    draft.level = key
                }.padding(vertical = 11.5.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(name, color = Ink, style = FitType.itemTitle, fontSize = 14.5.sp, lineHeight = 23.sp)
                        Text(profileActivityHints.getValue(key), color = Muted, style = FitType.caption,
                            fontSize = 12.5.sp, lineHeight = 19.sp)
                    }
                    BodyTick(selected)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActivityHeading() {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text("平时活动量", Modifier.padding(end = 8.dp), color = Muted, fontSize = 13.sp, lineHeight = 22.sp)
        Text("只算日常，训练另记", color = LoginHint, fontSize = 11.5.sp, lineHeight = 22.sp)
    }
}
