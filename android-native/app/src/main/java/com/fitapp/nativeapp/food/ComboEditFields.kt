package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ComboEditName(value: String, enabled: Boolean, change: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().background(Surface, FitRound).padding(horizontal = 15.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Label("组合名", size = 14, color = Muted)
        BasicTextField(value, change,
            Modifier.weight(1f).heightIn(min = 48.dp).librarySearchFocus()
                .semantics { contentDescription = "组合名" },
            enabled = enabled, singleLine = true, cursorBrush = SolidColor(Accent),
            textStyle = FitType.body.copy(color = Ink, fontWeight = FontWeight.Bold),
            decorationBox = { input ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text("如：减脂早餐", style = FitType.body, color = LoginHint,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    input()
                }
            })
    }
}

@Composable
internal fun ComboEditItems(
    items: List<Obj>, sourceUnits: Map<Long, String>, conflicts: Set<Long>, enabled: Boolean,
    changeAmount: (Int, String) -> Unit, remove: (Int) -> Unit
) {
    Column(Modifier.fillMaxWidth().background(Surface, FitRound)) {
        if (items.isEmpty()) {
            Label("还没有添加食物", Modifier.align(Alignment.CenterHorizontally).padding(vertical = 19.dp),
                size = 13, color = Muted)
        }
        val compact = compactForm()
        items.forEachIndexed { index, item ->
            val id = item.optLong("foodId")
            val name = item.str("foodName")
            val deleted = item.isNull("foodId")
            val conflict = id in conflicts
            val unit = if (deleted || conflict) null else item.comboUnit(sourceUnits)
            if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 15.dp), Dp.Hairline, LineColor)
            key(index, id) {
                Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(start = 15.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f).padding(end = 8.dp, top = 5.dp, bottom = 5.dp),
                        color = Ink, style = FitType.body, maxLines = if (compact) 2 else 1,
                        overflow = TextOverflow.Ellipsis)
                    if (!deleted) {
                        ComboAmountField(name, item.str("grams"), enabled) { changeAmount(index, it) }
                        if (unit != null) Label(unit, Modifier.padding(start = 4.dp), size = 13, color = Muted)
                    }
                    // 点按范围延伸至白卡右边，圆形图标仍与卡片内边距对齐。
                    Box(Modifier.size(48.dp).fitClick(PressStyle.Scale, enabled, role = Role.Button) { remove(index) }
                        .padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
                        Icon(Icons.Rounded.Close, "移除$name", Modifier.size(25.dp)
                            .background(Tint, CircleShape).padding(5.dp), tint = Muted)
                    }
                }
            }
            val note = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 8.dp)
            when {
                deleted -> Label("已下架，请先移除", note, size = 13, color = Danger)
                conflict -> Column(note) {
                    Label("单位冲突", size = 13, color = Danger)
                    Label("请移除后重新选择该食物", size = 12, color = Danger)
                }
                unit == null -> Label("单位未记录", note, size = 13, color = Muted)
            }
        }
    }
}

@Composable
private fun ComboAmountField(name: String, value: String, enabled: Boolean, change: (String) -> Unit) {
    // 常规值保持 128rpx 的窄框。长小数和大字号按字宽扩展，超出后保留单行横向滚动。
    val width = with(LocalDensity.current) {
        ((if (value.length > 5) 64.sp else 51.sp).toDp() + 16.dp).coerceIn(67.dp, 112.dp)
    }
    BasicTextField(value, change,
        Modifier.width(width).heightIn(min = 48.dp).librarySearchFocus()
            .semantics { contentDescription = "${name}份量" },
        enabled = enabled, singleLine = true, cursorBrush = SolidColor(Accent),
        textStyle = FitType.number.copy(color = Ink, textAlign = TextAlign.End),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        decorationBox = { input ->
            Box(contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().background(Tint, RoundedCornerShape(10.dp))
                    .heightIn(min = 34.dp).padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.CenterEnd) {
                    if (value.isEmpty()) Label("份量", size = 13, color = Muted)
                    input()
                }
            }
        })
}

@Composable
internal fun ComboAddFood(add: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(FitRound).drawWithCache {
        val stroke = Stroke(width = 2.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 1.5.dp.toPx())))
        val corner = CornerRadius(minOf(25.dp.toPx(), size.height / 2f))
        onDrawBehind { drawRoundRect(CountDash, cornerRadius = corner, style = stroke) }
    }.fitClick(PressStyle.Card, role = Role.Button, onClick = add).padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        MealPlus(Modifier.size(11.dp), DietLinkInk, 1.5.dp)
        Label("添加食物", size = 14, color = DietLinkInk)
    }
}

@Composable
internal fun ComboEditSearch(query: String, change: (String) -> Unit, collapse: () -> Unit) {
    Line(Modifier.fillMaxWidth()) {
        Box(Modifier.weight(1f)) { MealSearch(query, change = change) }
        Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .fitClick(PressStyle.Text, role = Role.Button, onClick = collapse),
            contentAlignment = Alignment.Center) {
            Label("收起", size = 14, color = Muted)
        }
    }
}
