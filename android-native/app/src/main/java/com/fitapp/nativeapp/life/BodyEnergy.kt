package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate

@Composable
internal fun BodyEnergySheet(e: Obj, dismiss: () -> Unit) {
    BodyFormSheet("今日消耗怎么算的", dismiss, hint = null, footer = {
        Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .fitClick(PressStyle.Scale, role = Role.Button, onClick = dismiss)
            .shadow(3.dp, CircleShape, ambientColor = FrostShadow, spotColor = FrostShadow)
            .background(FloatFrost, CircleShape).border(.5.dp, FrostEdge, CircleShape)
            .padding(horizontal = 20.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            Text("知道了", color = DietLinkInk, style = FitType.itemTitle, fontSize = 15.sp)
        }
    }) {
        val factor = e.amount("activityFactor")
        val level = activity[e.str("activityLevel")] ?: "–"
        val base = e.amount("baseKcal")
        val training = e.amount("trainingKcal")
        val total = e.amount("totalKcal")
        BodyGroup {
            Spacer(Modifier.height(2.dp))
            val formula = energySubstitution(e)
            var expanded by remember(e) { mutableStateOf(false) }
            val toggle = if (formula == null) Modifier else Modifier
                .fitClick(role = Role.Button, onClickLabel = if (expanded) "收起计算步骤" else "查看计算步骤") {
                    expanded = !expanded
                }.semantics { stateDescription = if (expanded) "已展开" else "已收起" }
            Column(Modifier.fillMaxWidth().then(toggle)) {
                EnergyRow("基础代谢", "${e.amount("bmr")} 大卡")
                val sex = when (e.str("sex")) {
                    "male" -> "男"
                    "female" -> "女"
                    else -> "–"
                }
                Text("按 Mifflin-St Jeor：体重 ${e.amount("weightKg")} kg · 身高 ${e.amount("heightCm")} cm · " +
                    "年龄 ${e.amount("age")} · $sex", Modifier.padding(bottom = 6.dp),
                    color = Muted, style = FitType.body, fontSize = 11.5.sp, lineHeight = 18.5.sp)
            }
            if (expanded && formula != null) {
                Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Label(formula, size = 13)
                    Label("基础代谢 ${e.amount("bmr")} × 活动系数 $factor = $base 大卡", size = 13)
                    Label("$base + $training = $total 大卡", size = 13)
                    Label("基础代谢和乘以活动系数后的结果分步四舍五入，再加上训练消耗。", size = 13, color = Muted)
                }
            }
            BodyRule()
            EnergyRow("× 生活活动系数", "$factor（$level）")
            BodyRule()
            EnergyRow("= 基础消耗", "$base 大卡")
            BodyRule()
            EnergyRow("+ 今日训练消耗", "$training 大卡")
            HorizontalDivider(thickness = 1.dp, color = DietLinkInk)
            EnergyRow("= 今日总消耗", "$total 大卡")
            Spacer(Modifier.height(2.dp))
        }
        val hint = FitType.body.copy(fontSize = 12.5.sp, lineHeight = 21.5.sp)
        val measured = runCatching { LocalDate.parse(e.str("weightAt").take(10)) }.getOrNull()
        val date = measured?.let { "（${it.calendarLabel()}）" }.orEmpty()
        Text("生活活动系数只算日常活动（工作、走动），专门训练不在里面——所以训练消耗是单独加上去的，不会重复计算。",
            color = Muted, style = hint)
        Text("体重取身体档案里最新一条$date，换体重后数字会跟着变。", color = Muted, style = hint)
    }
}

@Composable
private fun EnergyRow(label: String, value: String) {
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 8.5.dp)) {
        val density = LocalDensity.current
        val compact = maxWidth < 224.dp * density.fontScale
        val caption = FitType.body.copy(fontSize = if (compact) 12.sp else 13.5.sp, lineHeight = 20.5.sp)
        val number = FitType.number.copy(fontSize = if (compact) 13.5.sp else 15.sp, lineHeight = 22.sp)
        val required = measurer.measure(label, caption).size.width + measurer.measure(value, number).size.width
        if (required + with(density) { 6.dp.roundToPx() } <= constraints.maxWidth) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(label, Modifier.alignByBaseline(), color = Muted, style = caption)
                Text(value, Modifier.alignByBaseline(), color = Ink, style = number)
            }
        } else {
            Column(Modifier.fillMaxWidth()) {
                Text(label, color = Muted, style = caption)
                Text(value, Modifier.align(Alignment.End), color = Ink, style = number)
            }
        }
    }
}
