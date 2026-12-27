package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import android.app.TimePickerDialog
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.RamenDining
import androidx.compose.ui.platform.LocalContext
import androidx.compose.material3.Text
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.time.LocalTime

@Composable
fun FoodScreen(app: FitApp, route: String, id: Long, arg: String) {
    when (route) {
        "diet" -> DietPage(app, arg)
        "foods" -> FoodLibrary(app)
        "food-detail" -> FoodDetail(app, id)
        "food-edit" -> FoodEditor(app, id, arg)
        "eat-count" -> CountingPage(app, arg)
        "recognition-log" -> RecognitionHistory(app)
        "recognition-log/detail" -> RecognitionDetail(app, id)
        "recognition-log/stats" -> RecognitionStats(app)
    }
}

@Composable
internal fun <T : Any> NutritionLoad(
    app: FitApp,
    source: Any,
    delayMs: Long = 0,
    request: suspend () -> T,
    render: @Composable (T) -> Unit
) {
    var data by remember(app, source) { mutableStateOf<T?>(null) }
    var error by remember(app, source) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    if (data == null && error == null) LoadingListSection()
    LaunchedEffect(app, app.revision, source, retry) {
        error = null
        try {
            if (delayMs > 0) delay(delayMs)
            data = request()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (e is ApiError) e.message ?: "读取失败" else "数据暂时无法读取"
        }
    }
    if (error != null) {
        Line {
            Label(error.orEmpty(), Modifier.weight(1f), color = Danger)
            Chip("重试") { retry++ }
        }
    } else if (data == null) Label("正在加载…", color = Muted)
    data?.let { render(it) }
}

@Composable
internal fun FoodStrip(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        content = content
    )
}

@Composable
internal fun FoodRule() {
    HorizontalDivider(color = LineColor)
}

@Composable
internal fun TimeChoice(time: String, clearable: Boolean = true, change: (String) -> Unit) {
    val context = LocalContext.current
    Line {
        Chip(time.ifBlank { "选择时刻" }) {
            val start = runCatching { LocalTime.parse(time) }.getOrElse { LocalTime.now() }
            TimePickerDialog(context, { _, h, m -> change(mealClock(LocalTime.of(h, m))) },
                start.hour, start.minute, true).show()
        }
        if (clearable && time.isNotEmpty()) Chip("清除") { change("") }
    }
}

@Composable
internal fun FoodAmount(
    initial: Double,
    food: Obj,
    confirm: String,
    enabled: Boolean = true,
    returnToSearch: (() -> Unit)? = null,
    saving: Boolean = false,
    onConfirm: (Double, Boolean) -> Unit
) {
    val serving = food.optDouble("portionGrams", 0.0)
    // 食物库候选含 id 和库单位。历史编辑的营养快照不带 id，仅沿用已查明的单位。
    val unit = food.catalogUnit()
    val name = food.portionName()
    var byPortion by rememberSaveable { mutableStateOf(serving > 0 && food.optBoolean("byPortion", true)) }
    // 份数是显示值。未编辑时不能用四舍五入后的 0.3333 份反推原来的 100 克。
    fun portionsOf(amount: Double): String {
        val count = amount / serving
        return count.foodNumber(if (count > 0 && count < .0001) 8 else 4)
    }
    var raw by rememberSaveable { mutableStateOf(if (byPortion) portionsOf(initial) else initial.foodNumber()) }
    var exact by rememberSaveable { mutableStateOf(initial.takeIf { it in 0.01..9999.99 }) }
    // 切换单位和提交时读取当下输入，避免记住旧回调中的初始份量。
    fun currentWeight() = exact ?: portionWeight(raw, byPortion, serving)
    val grams = currentWeight()
    fun input(value: String) {
        if (value != raw) exact = null
        raw = value
    }
    fun changeMode(portions: Boolean) {
        if (byPortion == portions || saving) return
        val amount = currentWeight()
        exact = amount
        raw = amount?.let { if (portions) portionsOf(it) else it.foodNumber() }.orEmpty()
        byPortion = portions
    }
    if (returnToSearch != null) {
        MealPortionCard(food, raw, ::input, byPortion, ::changeMode,
            grams, confirm, enabled, saving, returnToSearch) {
            if (enabled && !saving) currentWeight()?.let { onConfirm(it, byPortion) }
        }
        return
    }
    Line {
        Field(raw, ::input, "份量", Modifier.weight(1f), numeric = true)
        if (serving > 0) {
            Chip(name, byPortion) { changeMode(true) }
            Chip(unit ?: "原份量", !byPortion) { changeMode(false) }
        } else Label(unit ?: "原份量")
    }
    if (unit == null) Label("单位未记录，请按原来的计量方式填写。", size = 12, color = Muted)
    if (grams != null) {
        val g = if (serving > 0 && !byPortion) "约 ${(grams / serving).foodNumber()} $name" else "共 ${grams.foodNumber()}${unit.orEmpty()}"
        Label("$g  ·  ${(grams * food.optDouble("kcal") / 100).foodNumber(1)} 大卡", color = Muted)
        Label(food.nutritionProfile(grams / 100), size = 13)
    }
    Action(confirm, Modifier.fillMaxWidth(), enabled && grams != null) {
        if (enabled && !saving) currentWeight()?.let { onConfirm(it, byPortion) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FoodLine(
    app: FitApp,
    food: Obj,
    onOpen: () -> Unit,
    onAdd: (() -> Unit)? = null,
    onHold: (() -> Unit)? = null,
    library: Boolean = false
) {
    val id = food.optLong("id")
    val key = food.str("imageKey")
    val unit = food.foodUnit()
    val serving = food.optDouble("portionGrams", 0.0)
    val extra = buildList {
        if (id == 0L) add("临时") else if (!food.optBoolean("preset")) add("自建")
        if (food.cookLabel().isNotEmpty()) add(food.cookLabel())
        if (serving > 0) add("1${food.portionName()} ${serving.foodNumber()}$unit")
    }.joinToString(" · ")
    Line(Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = onHold).padding(vertical = if (library) 5.dp else 7.dp)) {
        if (key.isNotEmpty() && id != 0L) {
            Photo(app, "/foods/$id/image?kind=thumb&v=${Uri.encode(key)}",
                Modifier.size(44.dp).clip(RoundedCornerShape(13.dp)))
        } else {
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(if (library) Sun.copy(alpha = .08f) else Tint), contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.RamenDining, null, Modifier.size(18.dp), tint = if (library) Sun else Muted)
            }
        }
        Column(Modifier.weight(1f)) {
            Label(food.str("name"), bold = true)
            if (extra.isNotBlank()) Label(extra, size = 12, color = Muted)
            Label("每 100$unit", size = 12, color = Muted)
            if (library) Text(buildAnnotatedString {
                listOf(Triple("carb", "碳水", Carb), Triple("protein", "蛋白", Protein),
                    Triple("fat", "脂肪", Fat)).forEach { (key, title, tone) ->
                    val value = food.optDouble(key)
                    withStyle(SpanStyle(color = tone)) { append("•") }
                    append("$title ${value.foodNumber(if (value >= 10) 0 else 1)}g")
                    if (key != "fat") append("  ")
                }
            }, color = Muted, fontSize = 11.sp, lineHeight = 15.sp)
            else Label(food.nutritionProfile(), size = 12, color = Muted)
        }
        Column(horizontalAlignment = Alignment.End) {
            if (library) Label("${food.amount("kcal", 0)} 大卡", size = 12, bold = true)
            else Num("${food.amount("kcal", 0)} 大卡", size = 14)
            if (onAdd != null) Chip("＋", true) { onAdd() }
        }
    }
}

@Composable
internal fun PortionUnitField(value: String, onChange: (String) -> Unit) {
    Field(value, { onChange(it.take(8)) }, "每份单位，例如「个」")
    FoodStrip { foodUnits.forEach { Chip(it, value == it) { onChange(it) } } }
}
