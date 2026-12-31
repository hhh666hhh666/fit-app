package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
private fun recentHints(app: FitApp): List<String> {
    val stored = app.pref("recognitionHints", "[]")
    return remember(stored) {
        runCatching { Arr(stored).texts().distinct().take(5) }.getOrDefault(emptyList())
    }
}

@Composable
private fun rememberRecognitionLauncher(
    app: FitApp, group: String, meal: Boolean, hint: String, previous: List<String>,
    mealName: String = "餐次", enabled: Boolean = true, onPickCancelled: ((hasHint: Boolean) -> Unit)? = null,
    recognized: (Uri, String, Obj) -> Unit
): () -> Unit {
    val freshCallback by rememberUpdatedState(recognized)
    return rememberPickImage(app) { uris ->
        val source = uris.firstOrNull()
        if (source == null) {
            onPickCancelled?.invoke(hint.isNotBlank())
        } else if (enabled && !app.queued(group)) {
            val message = hint.trim()
            if (message.isNotBlank()) {
                app.setPref("recognitionHints",Arr((listOf(message) + previous).distinct().take(5)).toString())
            }
            val fields = if (message.isEmpty()) emptyMap() else mapOf("hint" to message)
            app.upload(if (meal) "/food-recognition/meal" else "/food-recognition",
                source, if (meal) "${mealName}识别" else "营养成分表", fields, group, true) {
                if (it is Obj) freshCallback(source,message,it)
                else app.toast("未收到识别结果，请重新选图")
            }
        }
    }
}

@Composable
internal fun FoodLabelRecognition(app: FitApp, group: String, prompt: Boolean, dismiss: () -> Unit) {
    val owner = remember(app) { app.stack.last() }
    val previous = recentHints(app)
    var submittedHint by rememberSaveable { mutableStateOf("") }
    // 提示层在选图前收起。将启动器留在食物库，取消选图不产生空表单。
    val pick = rememberRecognitionLauncher(app, group, false, submittedHint, previous,
        onPickCancelled = { submittedHint = "" }) { _, _, result ->
        submittedHint = ""
        app.openRecognizedFood(owner, result)
    }
    if (prompt) {
        var hint by rememberSaveable { mutableStateOf("") }
        val title = "拍营养成分表"
        Sheet(title, dismiss, compactClose = true, slideClose = true, horizontalPadding = 14.dp,
            containerColor = NutritionSheetSurface, header = {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Label(title, size = 20, bold = true)
                    Label("拍包装上的营养成分表，识别后在确认页核对", color = Muted, size = 13)
                }
            }) {
            RecognitionPrompt(
                hint, { hint = it }, previous, enabled = true, ready = !app.queued(group),
                cancel = dismiss, recognize = {
                    submittedHint = hint.trim()
                    dismiss()
                    pick()
                }, notify = app::toast,
                nutritionLabel = true
            )
        }
    }
}

@Composable
internal fun RecognitionPicker(
    app: FitApp, group: String, meal: Boolean,
    cancel: (() -> Unit)? = null, enabled: Boolean = true, mealName: String = "餐次",
    onPickCancelled: ((hasHint: Boolean) -> Unit)? = null,
    recognized: (Uri, String, Obj) -> Unit
) {
    var hint by rememberSaveable { mutableStateOf("") }
    val previous = recentHints(app)
    val pick = rememberRecognitionLauncher(app, group, meal, hint, previous, mealName, enabled, onPickCancelled, recognized)
    val ready = enabled && !app.queued(group)
    if (meal && cancel != null) {
        MealPrompt(hint, { hint = it }, previous, enabled, ready, cancel, { pick() }, app::toast)
    } else {
        Field(hint, { hint = it.take(500) }, "提示词（选填）")
        if (previous.isNotEmpty()) FoodStrip {
            previous.forEach { item -> Chip(item.take(16), hint == item) { hint = item } }
        }
        Action("拍照或选图识别", Modifier.fillMaxWidth(), ready) { pick() }
        Label("照片将发送给识别服务，结果需自行核对。", size = 12, color = Muted)
    }
}

private const val MealHintLimit = 500

// 只去重整个片段。“半份”和“不是半份”不能因为包含关系而被视为同一条。
internal fun appendMealHint(current: String, previous: String): String? {
    val text = previous.trim()
    if (text.isEmpty() || "\n${current.trim()}\n".contains("\n$text\n")) return current
    val separator = if (current.isBlank() || current.endsWith('\n')) "" else "\n"
    return (current + separator + text).takeIf { it.length <= MealHintLimit }
}

@Composable
internal fun MealPrompt(
    hint: String, change: (String) -> Unit, previous: List<String>,
    enabled: Boolean, ready: Boolean, cancel: () -> Unit, recognize: () -> Unit,
    notify: (String) -> Unit
) {
    RecognitionPrompt(hint, change, previous, enabled, ready, cancel, recognize, notify,
        nutritionLabel = false)
    Label("可估算饭菜或读取营养表。照片将上传识别，结果需自行核对。", size = 12, color = Muted)
}

@Composable
private fun RecognitionPrompt(
    hint: String, change: (String) -> Unit, previous: List<String>,
    enabled: Boolean, ready: Boolean, cancel: () -> Unit, recognize: () -> Unit,
    notify: (String) -> Unit, nutritionLabel: Boolean
) {
    var preview by remember { mutableStateOf<String?>(null) }
    fun append(item: String) {
        val merged = appendMealHint(hint, item)
        when {
            merged == null -> notify("提示最多 500 字，请先精简内容")
            merged == hint -> notify("这条提示已经添加")
            else -> change(merged)
        }
    }
    Text("给 AI 一点提示（选填）",
        modifier = if (nutritionLabel) Modifier.padding(top = 12.dp) else Modifier,
        style = FitType.itemTitle, color = Ink)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val placeholder = if (nutritionLabel) "如：表是按每份印的，一份 30g；这是无糖版"
            else "如：这是半份；用的橄榄油；米饭只吃了一半"
        val shape = if (nutritionLabel) FormRound else RoundedCornerShape(10.dp)
        // 营养表的留白放进 decorationBox，让点击框内边缘也能聚焦。
        val field = if (nutritionLabel) Modifier.heightIn(min = 66.dp) else Modifier
        val inset = Modifier.padding(horizontal = if (nutritionLabel) 14.dp else 13.dp, vertical = 11.dp)
        val style = FitType.body.copy(fontSize = if (nutritionLabel) 14.sp else 14.5.sp, color = Ink)
        BasicTextField(
            hint, { if (it.length <= MealHintLimit) change(it) else notify("提示最多 500 字") },
            field.fillMaxWidth().background(Surface, shape).border(.5.dp, Tint, shape)
                .then(if (nutritionLabel) Modifier else inset),
            enabled = ready, minLines = if (nutritionLabel) 2 else 3, maxLines = 6, cursorBrush = SolidColor(Accent),
            textStyle = style,
            decorationBox = { input ->
                Box(Modifier.fillMaxWidth().then(if (nutritionLabel) inset else Modifier)) {
                    if (hint.isEmpty()) Text(placeholder,
                        style = style, color = if (nutritionLabel) NutritionSheetHint else Muted.copy(alpha = .78f))
                    input()
                }
            }
        )
        if (previous.isNotEmpty() && ready) FoodStrip {
            previous.forEach { item ->
                val long = item.length > 16 || '\n' in item
                val brief = if (long) item.substringBefore('\n').take(16) + "…" else item
                Chip(brief) { if (long) preview = item else append(item) }
            }
        }
        if (nutritionLabel) {
            NutritionSheetActions(enabled, ready, cancel, recognize)
        } else {
            MealRecognitionActions(enabled, ready, cancel, recognize)
        }
    }
    preview?.let { item ->
        Sheet("最近提示", { preview = null }) {
            Label(item)
            Action("追加到提示", Modifier.fillMaxWidth(), ready) { append(item); preview = null }
        }
    }
}

@Composable
private fun NutritionSheetActions(enabled: Boolean, ready: Boolean, cancel: () -> Unit, recognize: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val button = Modifier.weight(1f).fillMaxHeight().heightIn(min = 48.dp)
        val inset = Modifier.padding(horizontal = 8.dp, vertical = 10.dp)
        Box(button.fitClick(PressStyle.Scale, enabled, role = Role.Button, onClick = cancel)
            .shadow(.5.dp, CircleShape, ambientColor = FrostShadow, spotColor = FrostShadow)
            .background(Surface, CircleShape).border(.7.dp, SheetGrip.copy(alpha = .8f), CircleShape).then(inset),
            contentAlignment = Alignment.Center) {
            Label("取消", size = 16)
        }
        Box(button.fitClick(PressStyle.Scale, ready, "拍照或选图识别", Role.Button, recognize)
            .alpha(if (ready) 1f else .48f)
            .shadow(if (ready) 5.dp else 0.dp, CircleShape, ambientColor = Accent, spotColor = Accent)
            .background(NutritionSheetAction, CircleShape).then(inset),
            contentAlignment = Alignment.Center) {
            Label("拍照识别", size = 16, color = Surface)
        }
    }
}

@Composable
private fun MealRecognitionActions(enabled: Boolean, ready: Boolean, cancel: () -> Unit, recognize: () -> Unit) {
    val height = if (compactForm()) Modifier.height(IntrinsicSize.Min) else Modifier.height(48.dp)
    Line(Modifier.fillMaxWidth().then(height)) {
        Box(Modifier.weight(1f).fillMaxHeight()
            .fitClick(PressStyle.Scale, enabled = enabled, role = Role.Button, onClick = cancel)
            .mealCapsule(FloatFrost)
            .padding(horizontal = 8.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            Label("取消", color = Ink.copy(alpha = .87f), bold = true)
        }
        val glow = if (ready) Modifier.shadow(4.dp, CircleShape, clip = false,
            ambientColor = Deep, spotColor = Accent) else Modifier
        Action("拍照识别", Modifier.weight(1f).fillMaxHeight().then(glow)
            .semantics { onClick(label = "拍照或选图识别", action = null) }, ready, recognize)
    }
}
