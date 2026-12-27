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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun RecognitionPicker(
    app: FitApp, group: String, meal: Boolean,
    cancel: (() -> Unit)? = null, enabled: Boolean = true,
    onPickCancelled: ((hasHint: Boolean) -> Unit)? = null,
    recognized: (Uri, String, Obj) -> Unit
) {
    var hint by rememberSaveable { mutableStateOf("") }
    val stored = app.pref("recognitionHints", "[]")
    val previous = remember(stored) {
        runCatching { Arr(stored).texts().distinct().take(5) }.getOrDefault(emptyList())
    }
    val freshCallback by rememberUpdatedState(recognized)
    val pick = rememberPickImage(app) { uris ->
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
                source, if (meal) "餐次识别" else "营养成分表", fields, group, true) {
                if (it is Obj) freshCallback(source,message,it)
            }
        }
    }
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
    var preview by remember { mutableStateOf<String?>(null) }
    fun append(item: String) {
        val merged = appendMealHint(hint, item)
        when {
            merged == null -> notify("提示最多 500 字，请先精简内容")
            merged == hint -> notify("这条提示已经添加")
            else -> change(merged)
        }
    }
    Text("给 AI 一点提示（选填）", style = FitType.itemTitle, color = Ink)
    BasicTextField(
        hint, { if (it.length <= MealHintLimit) change(it) else notify("提示最多 500 字") },
        Modifier.fillMaxWidth().background(Surface, FormRound).border(1.dp, LineColor, FormRound)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        enabled = ready, minLines = 3, maxLines = 6, cursorBrush = SolidColor(Accent),
        textStyle = FitType.body.copy(color = Ink),
        decorationBox = { input ->
            Box(Modifier.fillMaxWidth()) {
                if (hint.isEmpty()) Text("如：这是半份；用的橄榄油；米饭只吃了一半",
                    style = FitType.body, color = Muted)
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
    preview?.let { item ->
        Sheet("最近提示", { preview = null }) {
            Label(item)
            Action("追加到提示", Modifier.fillMaxWidth(), ready) { append(item); preview = null }
        }
    }
    Line(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        Box(Modifier.weight(1f).fillMaxHeight().glassFrame(CircleShape, Surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = cancel)
            .heightIn(min = ButtonHeight).padding(horizontal = 8.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center) {
            Label("取消", bold = true)
        }
        Action("拍照或选图识别", Modifier.weight(1f).fillMaxHeight(), ready, recognize)
    }
    Label("可估算饭菜或读取营养表。照片将发送给识别服务，结果需自行核对。", size = 12, color = Muted)
}
