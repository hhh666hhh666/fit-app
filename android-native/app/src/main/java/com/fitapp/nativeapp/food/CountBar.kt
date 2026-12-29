package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException

@Composable
internal fun CountBar(app: FitApp) {
    var current by remember(app.userId) { mutableStateOf<Eating?>(null) }
    // 快速返回时来源页可能仍在转场，且本地计数更新不改变网络数据版本。
    val counting = app.stack.lastOrNull()?.route == "eat-count"
    LaunchedEffect(app.userId, app.revision, counting) {
        if (counting) return@LaunchedEffect
        try {
            current = app.loadCounter()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            app.toast("无法读取边吃边数，请重新打开")
        }
    }
    current?.let { state -> CountResumeCard(state) { app.go("eat-count") } }
}

@Composable
internal fun CountResumeCard(state: Eating, onOpen: () -> Unit) {
    if (state.foods.isEmpty() && !state.pending) return
    val source = remember { MutableInteractionSource() }
    val meal = mealNames[state.meal]
    val title = if (state.pending) "记录待核对" else if (meal == null) "边吃边数" else "边吃边数 · $meal"
    val summary = state.counted.joinToString(" · ") { "${it.name} ${it.count} ${it.unit}" }
        .ifBlank { "还没开始数" }
    Row(
        Modifier.fillMaxWidth().pressFeedback(source, shrink = false).glassFrame()
            .clickable(source, indication = null, role = Role.Button, onClick = onOpen)
            .padding(start = 11.dp, end = 15.dp, top = 11.dp, bottom = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(34.dp).background(CountIconTint, RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center
        ) {
            FitIcon(Glyph.Tally, CountIconInk, Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, color = if (state.pending) Accent else Ink,
                style = FitType.itemTitle, fontSize = 14.5.sp, lineHeight = 23.sp)
            Text(summary, color = Muted, style = FitType.number, fontSize = 12.5.sp, lineHeight = 20.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(if (state.pending) "去核对" else "继续数", color = DietLinkInk,
            style = FitType.itemTitle, fontSize = 13.5.sp)
    }
}
