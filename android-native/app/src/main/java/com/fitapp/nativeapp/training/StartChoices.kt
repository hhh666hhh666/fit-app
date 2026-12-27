package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import java.time.LocalDate

internal fun orderedStartPlans(plans: List<Obj>, today: Obj?): List<Obj> =
    if (today == null) plans else plans.sortedByDescending { it === today }

/** 首页中钮只负责选计划，查看动作与编辑仍由计划管理页负责。 */
@Composable
internal fun StartChoices(app: FitApp, busy: Boolean, free: () -> Unit, pick: (Obj) -> Unit) {
    TrainingLoad(app, "start-plans", {
        (app.get("/plans") as Arr).objects() to (app.get("/schedule") as Arr).objects()
    }) { (plans, days) ->
        val slot = days.find { it.getInt("day") + 1 == app.day.dayOfWeek.value }
        val rest = slot?.optBoolean("isRest") == true
        val today = plans.find { !rest && it.getLong("id") == slot?.optLong("planId") }
        Label(when {
            today != null -> "今天 · ${today.str("name")}"
            rest -> "今天休息"
            else -> "今天没有安排"
        }, size = 13, color = Muted)
        if (plans.isEmpty()) {
            Label("还没有训练计划", bold = true)
            Label("在「我的 → 训练计划」里建一个，之后就能在这里选。", size = 13, color = Muted)
            Action("去新建计划", Modifier.fillMaxWidth(), !busy) { app.go("plan-edit") }
        } else {
            val screen = LocalConfiguration.current
            val maxHeight = minOf(screen.screenWidthDp * 560f / 750, screen.screenHeightDp * .47f, 350f).dp
            Column(Modifier.fillMaxWidth().heightIn(max = maxHeight).clip(FitRound).background(Surface)
                .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 4.dp)) {
                orderedStartPlans(plans, today).forEachIndexed { index, p ->
                    if (index > 0) HorizontalDivider(thickness = .5.dp, color = LineColor)
                    Line(Modifier.fillMaxWidth().clickable(enabled = !busy, role = Role.Button, onClickLabel = "开始训练") { pick(p) }
                        .heightIn(min = 68.dp).padding(vertical = 12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Line {
                                Label(p.str("name"), Modifier.weight(1f, fill = false), size = 15, bold = true)
                                if (p === today) Label("今天 · 建议", Modifier.background(Wash, CircleShape)
                                    .padding(horizontal = 7.dp, vertical = 1.dp), size = 11, color = Deep, bold = true)
                            }
                            val last = p.str("lastTrainedAt").takeIf { it.isNotBlank() }?.let {
                                val date = it.take(10)
                                " · 上次 " + (runCatching { LocalDate.parse(date).calendarLabel() }.getOrNull() ?: date)
                            }.orEmpty()
                            Label("${p.optInt("exerciseCount")} 个动作$last", size = 12, color = Muted)
                        }
                        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = Muted)
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().clip(CircleShape).border(.5.dp, LineColor, CircleShape)
        .clickable(enabled = !busy, role = Role.Button, onClick = free)
        .heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
        Label("自由训练", color = Muted, bold = true)
    }
}
