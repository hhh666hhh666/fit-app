package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp

@Composable
internal fun RecognitionPicker(
    app: FitApp, group: String, meal: Boolean,
    recognized: (Uri, String, Obj) -> Unit
) {
    var hint by rememberSaveable { mutableStateOf("") }
    val previous = runCatching { Arr(app.pref("recognitionHints","[]")).texts() }.getOrDefault(emptyList())
    val freshCallback by rememberUpdatedState(recognized)
    val pick = rememberPickImage(app) { uris ->
        val source = uris.firstOrNull()
        if (source != null && !app.queued(group)) {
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
    Field(hint, { hint = it.take(500) }, "提示词（选填）")
    if (previous.isNotEmpty()) FoodStrip {
        previous.forEach { item -> Chip(item.take(16),hint==item) { hint = item } }
    }
    Action("拍照或选图识别",Modifier.fillMaxWidth(),!app.queued(group)) { pick() }
    Label("照片将发送给识别服务，结果需自行核对。",size=12,color=Muted)
}
