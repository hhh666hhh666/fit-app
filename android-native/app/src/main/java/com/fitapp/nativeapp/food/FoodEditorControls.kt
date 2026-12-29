package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class EditorFieldStyle { Standard, Name, Alias, Energy }

@Composable
internal fun StyledEditorField(
    value: String, change: (String) -> Unit, hint: String, modifier: Modifier, style: EditorFieldStyle
) {
    val energy = style == EditorFieldStyle.Energy
    val text = when (style) {
        EditorFieldStyle.Name -> FitType.sectionTitle
        EditorFieldStyle.Energy -> FitType.number.copy(textAlign = TextAlign.End)
        else -> FitType.body.copy(fontSize = 16.sp)
    }
    val box = modifier.defaultMinSize(minHeight = 46.dp)
    BasicTextField(
        value, change,
        if (energy) box.padding(vertical = 10.dp)
        else box.background(Surface, FormRound).padding(horizontal = 14.dp, vertical = 12.dp),
        singleLine = true,
        textStyle = text.copy(color = Ink),
        keyboardOptions = KeyboardOptions(keyboardType = if (energy) KeyboardType.Decimal else KeyboardType.Text),
        cursorBrush = SolidColor(Accent),
        decorationBox = { inner ->
            Box(contentAlignment = if (energy) Alignment.CenterEnd else Alignment.CenterStart) {
                if (value.isEmpty()) Text(hint, color = if (style == EditorFieldStyle.Alias) LoginHint else Muted,
                    style = FitType.body, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                inner()
            }
        }
    )
}

@Composable
internal fun FoodEditorOptions(label: String, labels: List<String>, selected: Int, change: (Int) -> Unit) {
    val compact = compactForm()
    @Composable fun track() {
        val width = if (compact) Modifier.fillMaxWidth() else Modifier.width(166.dp)
        Row(width.background(Surface, CircleShape).selectableGroup().padding(3.dp)) {
            labels.forEachIndexed { index, title ->
                val active = selected == index
                Box(
                    Modifier.weight(1f).clip(CircleShape)
                        .background(if (active) SelectedTab else Color.Transparent)
                        .selectable(active, role = Role.RadioButton) { change(index) }
                        .heightIn(min = 32.dp).padding(horizontal = 2.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Label(title, size = 14, color = if (active) Ink else Muted, bold = active)
                }
            }
        }
    }
    if (compact) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Label(label, size = 14, color = Muted)
            track()
        }
    } else Line {
        Label(label, Modifier.weight(1f), size = 14, color = Muted)
        track()
    }
}

@Composable
internal fun EmptyFoodCover(onClick: () -> Unit) {
    Line(Modifier.clip(FormRound).clickable(role = Role.Button, onClick = onClick)) {
        Box(Modifier.size(80.dp).background(Tint, FormRound), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Add, null, Modifier.size(26.dp), tint = Muted)
        }
        Label("选封面", Modifier.padding(horizontal = 4.dp), size = 14, bold = true)
    }
}

@Composable
internal fun FoodEnergyRow(
    kcal: String, kilojoules: Boolean, kjText: String, annotation: String,
    editKcal: (String) -> Unit, display: (Boolean, String) -> Unit
) {
    val unit = if (kilojoules) "千焦" else "大卡"
    var expanded by remember { mutableStateOf(false) }
    @Composable fun title() {
        Label("热量", size = 14, color = Muted)
        if (annotation.isNotBlank()) Label(annotation, color = Accent, size = 12)
    }
    @Composable fun RowScope.amount() {
        // 记录包含内边距的完整输入区域，用于核对键盘与固定保存栏的避让。
        Box(Modifier.weight(1f).testTag("food_energy_frame")) {
            FoodEditorField(if (kilojoules) kjText else kcal, { value ->
                if (kilojoules) {
                    display(true, value)
                    editKcal(value.foodValue()?.let { (it / KjPerKcal).foodNumber(4) }.orEmpty())
                } else editKcal(value)
            }, "—", Modifier.fillMaxWidth().semantics { contentDescription = "热量（$unit）" },
                style = EditorFieldStyle.Energy)
        }
        Box {
            Row(Modifier.heightIn(min = 44.dp).fitClick(press = PressStyle.Text, role = Role.Button) { expanded = true }
                .semantics { contentDescription = "切换热量单位，当前为$unit" },
                verticalAlignment = Alignment.CenterVertically) {
                Label(unit, size = 14, color = Muted)
                Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(16.dp), tint = Muted)
            }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                listOf("大卡", "千焦").forEach { option ->
                    DropdownMenuItem(
                        text = { Label(option, bold = unit == option) },
                        modifier = Modifier.semantics { selected = unit == option },
                        onClick = {
                            expanded = false
                            // 切换时只换显示值，不用四舍五入后的千焦反写大卡。
                            if (unit != option) {
                                val next = option == "千焦"
                                val preview = if (next) kcal.foodValue()?.let { (it * KjPerKcal).foodNumber(2) }.orEmpty() else ""
                                display(next, preview)
                            }
                        }
                    )
                }
            }
        }
    }
    if (compactForm()) {
        Line { title() }
        Line { amount() }
    } else Line {
        title()
        amount()
    }
}
