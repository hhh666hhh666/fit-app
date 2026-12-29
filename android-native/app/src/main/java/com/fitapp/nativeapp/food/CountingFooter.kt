package com.fitapp.nativeapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun CountFooter(counted: List<CountFood>, onFinish: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stacked = maxWidth < 300.dp || fontScale >= 1.4f
        val shape = RoundedCornerShape(if (stacked) 25.dp else 34.dp)
        val frame = Modifier.fillMaxWidth().glassFrame(shape, FloatFrost)
        val finish: @Composable () -> Unit = {
            val button = if (stacked) Modifier.fillMaxWidth() else Modifier.widthIn(min = 96.dp).height(50.dp)
            // Clip the disabled shadow to avoid rectangular corners on the translucent button.
            Action(
                "吃完了", if (counted.isEmpty()) button.clip(CircleShape) else button,
                enabled = counted.isNotEmpty(), labelSize = 16, labelWeight = FontWeight.Bold, onClick = onFinish
            )
        }
        if (stacked) {
            Column(frame.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CounterSummary(counted)
                finish()
            }
        } else {
            Row(
                frame.padding(start = 19.dp, end = 9.dp, top = 9.dp, bottom = 9.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) { CounterSummary(counted) }
                finish()
            }
        }
    }
}

@Composable
internal fun CounterSummary(counted: List<CountFood>) {
    val missingCount = counted.count { it.grams == null }
    if (missingCount > 0) {
        val known = counted.filter { it.grams != null }
        DisplayNum("待补重量", size = 22, color = Muted)
        val detail = if (known.isEmpty()) {
            "仅合计已核对重量的食物"
        } else {
            val partialKcal = known.sumOf { it.nutrient("kcal") }.foodNumber(1)
            "仍有 $missingCount 项未填重量 · 已称部分约 $partialKcal 大卡"
        }
        Label(detail, size = 11, color = Muted)
        return
    }

    val energy = counted.sumOf { it.nutrient("kcal") }.foodNumber(0)
    val value = energy.toIntOrNull()
    Row(
        Modifier.clearAndSetSemantics { text = AnnotatedString("$energy 大卡") },
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (value != null) CountRoll(value, 25, Ink, Modifier.alignByBaseline())
        else DisplayNum(energy, Modifier.alignByBaseline(), size = 25)
        Label("大卡", Modifier.alignByBaseline(), size = 12, color = Muted, bold = true)
    }
    val macros = listOf("protein" to "蛋白", "carb" to "碳水", "fat" to "脂肪").joinToString(" · ") { (key, label) ->
        val grams = counted.sumOf { it.nutrient(key) }
        "$label ${grams.foodNumber(if (grams >= 10) 0 else 1)}g"
    }
    Text(macros, style = FitType.detailNumber, color = Muted)
}
