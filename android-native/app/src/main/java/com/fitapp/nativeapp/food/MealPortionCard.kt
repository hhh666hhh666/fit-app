package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 仅餐次新增使用此排版。份量的输入、换算、校验与修改已有记录共用 FoodAmount。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MealPortionCard(
    food: Obj, raw: String, change: (String) -> Unit, byPortion: Boolean, changeMode: (Boolean) -> Unit,
    grams: Double?, confirm: String, enabled: Boolean, saving: Boolean,
    returnToSearch: () -> Unit, submit: () -> Unit
) {
    val unit = food.catalogUnit()
    val serving = food.optDouble("portionGrams", 0.0)
    val portion = food.portionName()
    val large = compactForm()
    val longUnit = serving > 0 && (portion.length > 3 || unit == null)
    val stacked = large || longUnit
    val amountUnit = unit ?: "原份量"
    val basis = if (unit == null) "每100（单位未知）" else "每100$unit"
    Column(Modifier.fillMaxWidth().background(Surface, FitRound)
        .border(1.dp, Protein.copy(alpha = .55f).compositeOver(Surface), FitRound)
        .padding(horizontal = 15.dp, vertical = 14.dp)) {
        Line(Modifier.fillMaxWidth()) {
            Label(food.str("name"), Modifier.weight(1f), size = 16, bold = true)
            Box(Modifier.widthIn(min = 48.dp).clickable(enabled = !saving, role = Role.Button,
                onClickLabel = "返回搜索", onClick = returnToSearch).padding(vertical = 6.dp),
                contentAlignment = Alignment.CenterEnd) {
                Label("取消", color = Muted, size = 14)
            }
        }
        Text("$basis · ${food.amount("kcal", 0)} 大卡 · 蛋白 ${food.amount("protein")}g",
            style = FitType.smallNumber, color = Muted)
        Spacer(Modifier.height(10.dp))
        @Composable fun mode(text: String, portions: Boolean) {
            val selected = portions == byPortion
            Box(Modifier.clip(CircleShape).background(if (selected) SelectedTab else Surface)
                .selectable(selected, enabled = !saving, role = Role.RadioButton) { changeMode(portions) }
                .heightIn(min = 28.dp).widthIn(min = 40.dp).padding(horizontal = 10.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center) {
                Label(text, size = 13, color = if (selected) Ink else Muted, bold = selected)
            }
        }
        @Composable fun amount(modifier: Modifier) {
            Row(modifier.background(Tint, RoundedCornerShape(10.dp)).heightIn(min = 40.dp)
                .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicTextField(raw, change,
                    Modifier.weight(1f).librarySearchFocus().semantics { contentDescription = "份量" }
                        .padding(vertical = 9.dp),
                    enabled = !saving, singleLine = true,
                    textStyle = FitType.metric.copy(fontSize = 16.sp, lineHeight = 22.sp, color = Ink),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                if (serving <= 0) {
                    Label(amountUnit, size = 13, color = Muted)
                } else if (!stacked) {
                    Row(Modifier.background(Surface, CircleShape).padding(2.dp)) {
                        mode(portion, true)
                        mode(amountUnit, false)
                    }
                }
            }
        }
        val ready = enabled && !saving && grams != null
        val addButton = Modifier.heightIn(min = 40.dp).semantics { onClick(label = "加入这一餐", action = null) }
        if (stacked) {
            amount(Modifier.fillMaxWidth())
            FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (serving > 0) {
                    mode(portion, true)
                    mode(amountUnit, false)
                }
                Action(confirm, addButton, ready, submit)
            }
        } else {
            Line(Modifier.fillMaxWidth()) {
                amount(Modifier.weight(1f))
                Action(confirm, addButton, ready, submit)
            }
        }
        if (serving > 0 || grams != null) {
            FlowRow(Modifier.fillMaxWidth().padding(top = 7.dp).semantics(mergeDescendants = true) {
                if (grams != null) {
                    val calories = (grams * food.optDouble("kcal") / 100).foodNumber(1)
                    stateDescription = "$calories 大卡，${food.nutritionProfile(grams / 100)}"
                }
            },
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (serving > 0) {
                    val base = "一$portion ${serving.foodNumber()}${unit.orEmpty()}"
                    Text(if (grams == null) base else "$base ·", color = Muted, style = FitType.smallNumber)
                }
                if (grams != null) {
                    val amount = if (serving > 0 && !byPortion) "约 ${(grams / serving).foodNumber()} $portion"
                        else "共 ${grams.foodNumber()}${unit.orEmpty()}"
                    Text(amount, color = Muted, style = FitType.smallNumber)
                }
            }
        }
    }
}
