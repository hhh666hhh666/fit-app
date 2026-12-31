package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FoodLibraryRow(
    app: FitApp,
    food: Obj,
    query: String,
    onAdd: (() -> Unit)? = null,
    onHoldTemporary: (() -> Unit)? = null,
    onOpen: () -> Unit
) {
    val serving = food.optDouble("portionGrams").takeIf { it.isFinite() && it > 0 }
    val temporary = onHoldTemporary != null
    val lastAmount = if (temporary) food.optDouble("grams").takeIf { it.isFinite() && it > 0 } else null
    val scale = (lastAmount ?: serving ?: 100.0) / 100
    val unit = if (temporary) food.knownFoodUnit() ?: " · 单位未知" else food.foodUnit()
    val portion = when {
        lastAmount != null -> "上次 ${lastAmount.foodNumber()}$unit"
        serving != null -> "1${food.portionName()}（${serving.foodNumber()}$unit）"
        else -> "每100$unit"
    }
    val alias = remember(food, query) { food.matchingAlias(query) }
    val click = if (onHoldTemporary == null) Modifier.fitClick(onClick = onOpen)
        else Modifier.fitCombinedClick(onClick = onOpen, onLongClick = onHoldTemporary)
    FoodRow(app, food, portion, click, entry = false, temporary = temporary, scale = scale, alias = alias, onAdd = onAdd)
}

// 已记食物来自餐次快照，营养值已按实际份量计算，缩略图也必须用 foodId 而非记录 ID。
@Composable
internal fun MealEntryRow(app: FitApp, record: Obj, amount: String, modifier: Modifier) {
    FoodRow(app, record, amount, modifier, entry = true, temporary = record.optBoolean("temporary"))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoodRow(
    app: FitApp,
    food: Obj,
    portion: String,
    modifier: Modifier,
    entry: Boolean,
    temporary: Boolean,
    scale: Double = 1.0,
    alias: String? = null,
    onAdd: (() -> Unit)? = null
) {
    val name = food.str(if (entry) "foodName" else "name")
    val compact = compactForm()
    val calories = "${(food.optDouble("kcal") * scale).foodNumber(0)} 大卡"
    Row(
        Modifier.fillMaxWidth().then(modifier).padding(vertical = if (onAdd == null) 11.4.dp else 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FoodThumb(app, food, entry, temporary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.25.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, Modifier.weight(1f, fill = false), color = Ink,
                    style = FitType.itemTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact) FoodTags(food, temporary)
            }
            if (compact) FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { FoodTags(food, temporary) }
            if (alias != null) Label("别名：$alias", size = 12, color = Muted)
            Text(portion, color = Muted, style = FitType.detailNumber)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((key, title, color) in nutrients) {
                    val value = food.optDouble(key) * scale
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.125.dp)) {
                        Box(Modifier.size(5.25.dp).background(color, CircleShape).testTag("nutrient-dot-$key"))
                        Text("$title ${value.foodNumber(if (value >= 10) 0 else 1)}g",
                            color = Muted, style = FitType.detailNumber)
                    }
                }
            }
            if (compact) Text(calories, color = Ink, style = FitType.smallNumber)
        }
        if (onAdd == null) {
            if (!compact) Text(calories, color = Ink, style = FitType.smallNumber)
        } else Column(horizontalAlignment = Alignment.End) {
            if (!compact) Text(calories, color = Ink, style = FitType.smallNumber)
            Box(Modifier.size(40.dp).fitClick(PressStyle.Scale, role = Role.Button, onClick = onAdd)
                .clip(CircleShape)
                .semantics { contentDescription = "记一份$name" },
                contentAlignment = Alignment.CenterEnd) {
                // 只调整可见加号，保留整块点击区域与行内独立的快捷添加语义。
                MealPlus(Modifier.padding(end = 7.dp).offset(y = 3.dp).size(13.5.dp)
                    .testTag("meal-add-mark"), Accent, 1.8.dp)
            }
        }
    }
}

private val nutrients = listOf(
    Triple("carb", "碳水", Carb), Triple("protein", "蛋白", Protein), Triple("fat", "脂肪", Fat)
)

@Composable
private fun FoodTags(food: Obj, temporary: Boolean) {
    if (temporary) RowTag("临时")
    val cook = food.cookLabel()
    if (cook.isNotEmpty()) {
        if (food.str("cookState") == "cooked") {
            Text(cook, Modifier.background(cookedTint, CircleShape).padding(horizontal = 5.25.dp),
                style = FitType.caption, fontSize = 11.5.sp, color = cookedInk, maxLines = 1, softWrap = false)
        } else RowTag(cook)
    }
    if (food.optBoolean("archived")) RowTag("已下架", warning = true)
}

private val bowlTone = Sun.copy(alpha = .4f).compositeOver(Muted)
private val bowlTint = bowlTone.copy(alpha = .12f).compositeOver(Surface)
private val bowlInk = bowlTone.copy(alpha = .54f).compositeOver(bowlTint)
private val cookedTint = Sun.copy(alpha = .14f).compositeOver(Surface)
private val cookedInk = Deep.copy(alpha = .35f).compositeOver(bowlTone)

private fun Obj.matchingAlias(query: String): String? {
    if (query.isBlank()) return null
    fun matches(text: String): Boolean {
        var next = 0
        for (ch in query) {
            if (ch.isWhitespace()) continue
            val i = text.indexOf(ch, next)
            if (i < 0) return false
            next = i + 1
        }
        return true
    }
    if (matches(str("name"))) return null
    val aliases = arr("aliases").texts()
    return aliases.firstOrNull { it == query } ?: aliases.firstOrNull { it.contains(query) }
        ?: aliases.firstOrNull(::matches)
}

@Composable
private fun FoodThumb(app: FitApp, food: Obj, entry: Boolean, temporary: Boolean) {
    val id = food.optLong(if (entry) "foodId" else "id")
    val key = food.str("imageKey")
    val shape = RoundedCornerShape(12.dp)
    Box(modifier = Modifier.size(40.dp)) {
        if (key.isNotEmpty() && id != 0L) {
            Photo(
                app,
                "/foods/$id/image?kind=thumb&v=${Uri.encode(key)}",
                Modifier.size(40.dp).clip(shape)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(shape)
                    .background(bowlTint),
                contentAlignment = Alignment.Center
            ) {
                BowlIcon(Modifier.size(20.dp))
            }
        }
        if (!entry && !temporary && !food.optBoolean("preset")) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 3.dp, y = 3.dp)
                    .size(20.dp)
                    .background(Wash, CircleShape)
                    .border(1.5.dp, Surface, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = "自定义",
                    modifier = Modifier.size(9.dp),
                    tint = Deep
                )
            }
        }
    }
}

@Composable
internal fun BowlIcon(modifier: Modifier, color: Color = bowlInk) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(width = 1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path().apply {
            moveTo(3.5f * sx, 11f * sy)
            lineTo(20.5f * sx, 11f * sy)
            cubicTo(20.5f * sx, 15.7f * sy, 16.7f * sx, 19.5f * sy, 12f * sx, 19.5f * sy)
            cubicTo(7.3f * sx, 19.5f * sy, 3.5f * sx, 15.7f * sy, 3.5f * sx, 11f * sy)
            moveTo(9f * sx, 20f * sy)
            lineTo(15f * sx, 20f * sy)
            moveTo(9f * sx, 7.5f * sy)
            cubicTo(9f * sx, 6.5f * sy, 10f * sx, 6f * sy, 10f * sx, 5f * sy)
            moveTo(13f * sx, 7.5f * sy)
            cubicTo(13f * sx, 6.5f * sy, 14f * sx, 6f * sy, 14f * sx, 5f * sy)
        }
        drawPath(path, color = color, style = stroke)
    }
}

@Composable
private fun RowTag(text: String, warning: Boolean = false) {
    Text(
        text = text,
        modifier = Modifier
            .clip(RoundedCornerShape(4.dp))
            .background(if (warning) Danger.copy(alpha = 0.12f) else Tint)
            .padding(horizontal = 5.dp, vertical = 1.dp),
        color = if (warning) Danger else Muted,
        fontSize = 10.sp,
        lineHeight = 13.sp,
        maxLines = 1,
        softWrap = false
    )
}
