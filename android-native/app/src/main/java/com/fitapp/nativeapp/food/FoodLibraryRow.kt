package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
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
    val unit = food.foodUnit()
    val portion = when {
        lastAmount != null -> "上次 ${lastAmount.foodNumber()}$unit"
        serving != null -> "1${food.portionName()}（${serving.foodNumber()}$unit）"
        else -> "每100$unit"
    }
    val name = food.str("name")
    val alias = remember(food, query) { food.matchingAlias(query) }
    val compact = compactForm()
    val calories = "${(food.optDouble("kcal") * scale).foodNumber(0)} 大卡"
    val click = if (onHoldTemporary == null) Modifier.clickable(onClick = onOpen)
        else Modifier.combinedClickable(onClick = onOpen, onLongClick = onHoldTemporary)
    Row(
        Modifier.fillMaxWidth().then(click).padding(vertical = if (onAdd == null) 11.4.dp else 9.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FoodThumb(app, food, temporary, onAdd != null)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.25.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(name, Modifier.weight(1f, fill = false), color = Ink,
                    style = FitType.itemTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!compact) FoodTags(food, temporary)
            }
            if (compact) FlowRow(horizontalArrangement = Arrangement.spacedBy(5.dp)) { FoodTags(food, temporary) }
            if (alias != null) Label("别名：$alias", size = 12, color = Muted)
            Text(portion, color = Muted, style = FitType.detailNumber)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(7.25.dp)) {
                for ((key, title, color) in nutrients) {
                    val value = food.optDouble(key) * scale
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.125.dp)) {
                        Box(Modifier.offset(y = 1.5.dp).size(5.25.dp).background(color, CircleShape))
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
            Box(Modifier.size(40.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClick = onAdd)
                .semantics { contentDescription = "记一份$name" },
                contentAlignment = Alignment.CenterEnd) {
                MealPlus(Modifier.padding(end = 7.dp).size(12.5.dp), Accent, 1.8.dp)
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
    if (cook.isNotEmpty()) RowTag(cook)
    if (food.optBoolean("archived")) RowTag("已下架", warning = true)
}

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
private fun FoodThumb(app: FitApp, food: Obj, temporary: Boolean, meal: Boolean) {
    val id = food.optLong("id")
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
                    .background(Sun.copy(alpha = 0.08f)),
                contentAlignment = Alignment.Center
            ) {
                BowlIcon(Modifier.size(if (meal) 24.dp else 20.dp), meal)
            }
        }
        if (!temporary && !food.optBoolean("preset")) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 2.dp, y = 2.dp)
                    .size(16.dp)
                    .background(Surface, CircleShape)
                    .border(1.dp, LineColor, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = "自定义",
                    modifier = Modifier.size(9.dp),
                    tint = Sun
                )
            }
        }
    }
}

@Composable
private fun BowlIcon(modifier: Modifier, meal: Boolean) {
    Canvas(modifier) {
        val sx = size.width / 24f
        val sy = size.height / 24f
        val stroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        val path = Path().apply {
            moveTo(4f * sx, 10.8f * sy)
            lineTo(20f * sx, 10.8f * sy)
            moveTo(4.6f * sx, 10.8f * sy)
            cubicTo(4.6f * sx, 15.6f * sy, 7.8f * sx, 18.2f * sy, 12f * sx, 18.2f * sy)
            cubicTo(16.2f * sx, 18.2f * sy, 19.4f * sx, 15.6f * sy, 19.4f * sx, 10.8f * sy)
            moveTo(9.2f * sx, 19.2f * sy)
            lineTo(14.8f * sx, 19.2f * sy)
            moveTo(9.4f * sx, 7.8f * sy)
            lineTo(9.4f * sx, 5.4f * sy)
            moveTo(14.6f * sx, 7.8f * sy)
            lineTo(14.6f * sx, 5.4f * sy)
        }
        drawPath(path, color = if (meal) Muted.copy(alpha = .58f) else Sun, style = stroke)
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
