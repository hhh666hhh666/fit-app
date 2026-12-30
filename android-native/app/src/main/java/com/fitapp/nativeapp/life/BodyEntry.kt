package com.fitapp.nativeapp

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeParseException

internal class BodyEntryDraft(
    row: Obj, jin: Boolean, val girths: Map<String, String>, private val latest: () -> Obj = { row }
) {
    private val source = if (row.optLong("id") == 0L) row.str("prefilled") else ""
    // 未动过的字段跟随上次写入的结果。空串表示本次主动清空，不能再取旧值。
    private val changes = mutableStateMapOf<String, String>()
    private val values get() = (girths.keys + "bodyFat" + "note").associateWith { value(it) }
    private var unitJin by mutableStateOf(jin)
    private var enteredWeight by mutableStateOf<BodyWeightInput?>(null)
    val weight get() = enteredWeight ?: BodyWeightInput(latest().str("weight"), unitJin)
    private val initialTime = row.str("date").toMinute()
    private var day by mutableStateOf<LocalDate?>(null)
    private var time by mutableStateOf<LocalTime?>(null)
    var at: LocalDateTime
        get() {
            val original = latest().str("date").takeIf { it.isNotBlank() }?.toMinute() ?: initialTime
            return (day ?: original.toLocalDate()).atTime(time ?: original.toLocalTime())
        }
        set(value) {
            if (saving.value) return
            val previous = at
            if (previous.toLocalDate() != value.toLocalDate()) day = value.toLocalDate()
            if (previous.toLocalTime() != value.toLocalTime()) time = value.toLocalTime()
        }
    val saving = mutableStateOf(false)
    var error by mutableStateOf("")
        private set

    // 新增的默认值来自同一条测量。手填和预填并存时只点名仍沿用上次的项目。
    val hint: String?
        get() {
            if (source.isBlank()) return null
            val edited = (changes.keys - "note") + if (enteredWeight == null) emptySet() else setOf("weight")
            val detail = bodyPrefillHint(source, values + ("weight" to weight.text), edited) ?: return null
            if (edited.isNotEmpty()) return detail
            val day = try { LocalDate.parse(source) } catch (_: DateTimeParseException) { return detail }
            return "上次 ${day.monthValue}月${day.dayOfMonth}日的数据已预填，没量的项清空即可"
        }

    fun value(key: String) = if (key == "weight") weight.text else changes[key] ?: latest().str(key)

    fun change(key: String, text: String) {
        if (saving.value || text == value(key)) return
        if (key == "note") {
            changes[key] = text.take(64)
            return
        }
        if (key == "weight") enteredWeight = weight.copy(typed = text) else changes[key] = text
        error = ""
    }

    fun switchUnit(jin: Boolean, onUnitChanged: (Boolean) -> Unit) {
        if (saving.value || weight.jin == jin) return
        try {
            enteredWeight = enteredWeight?.switchTo(jin)
            unitJin = jin
        } catch (e: IllegalArgumentException) {
            error = e.message.orEmpty()
            return
        }
        error = ""
        onUnitChanged(jin)
    }

    fun payload(): Obj? = try {
        weight.payload(values, at)
    } catch (e: IllegalArgumentException) {
        error = e.message.orEmpty()
        null
    }
}

@Composable
internal fun BodyEntryFields(draft: BodyEntryDraft, onUnitChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val at = draft.at
    val enabled = !draft.saving.value
    BodyGroup {
        BodyDateRow("日期", at.toLocalDate().toString(), enabled) {
            DatePickerDialog(context, { _, y, m, d ->
                draft.at = LocalDate.of(y, m + 1, d).atTime(draft.at.toLocalTime())
            }, at.year, at.monthValue - 1, at.dayOfMonth).apply {
                datePicker.maxDate = System.currentTimeMillis()
            }.show()
        }
        BodyRule()
        BodyDateRow("时刻", at.toLocalTime().toString().take(5), enabled) {
            TimePickerDialog(context, { _, h, m ->
                draft.at = draft.at.toLocalDate().atTime(h, m)
            }, at.hour, at.minute, true).show()
        }
    }
    BodyGroup {
        val jin = draft.weight.jin
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // 窄屏大字时，把分段和标签移至数值上方，留出千克的两位小数。
            val stacked = maxWidth < 68.dp + with(LocalDensity.current) { 15.sp.toDp() * 10 }
            Column {
                BodyFormRow {
                    Label("体重", size = 13, color = Muted)
                    BodyChoice(listOf("斤", "千克"), if (jin) 0 else 1, enabled) {
                        draft.switchUnit(it == 0, onUnitChanged)
                    }
                    if (!stacked) WeightInput(draft, Modifier.weight(1f))
                }
                if (stacked) WeightInput(draft, Modifier.fillMaxWidth())
            }
        }
        BodyRule()
        BodyFormRow {
            Column(Modifier.weight(1.35f).padding(vertical = 4.dp)) {
                Label("体脂率（%）", size = 13, color = Muted)
                Label("只做记录，不参与计算", size = 11, color = Muted)
            }
            BodyInput(draft.value("bodyFat"), { draft.change("bodyFat", it) }, "体脂率（%）",
                Modifier.weight(1f), hint = "如 18.4", enabled = enabled)
        }
    }
    BodyGroup {
        Label("围度（cm）", Modifier.padding(top = 10.dp, bottom = 8.dp), size = 13, color = Muted)
        GirthInputs(draft)
    }
    BodyGroup {
        BodyFormRow {
            Label("备注", size = 13, color = Muted)
            BodyInput(draft.value("note"), { draft.change("note", it) }, "备注",
                Modifier.weight(1f), hint = "晨起空腹 / 练后称重…", numeric = false, enabled = enabled)
        }
    }
}

@Composable
private fun WeightInput(draft: BodyEntryDraft, modifier: Modifier) {
    val jin = draft.weight.jin
    BodyInput(draft.weight.text, { draft.change("weight", it) }, if (jin) "体重 斤" else "体重 千克",
        modifier, hint = if (jin) "如 145.0" else "如 72.50", enabled = !draft.saving.value)
}

@Composable
private fun GirthInputs(draft: BodyEntryDraft) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        // 先收窄格子留白，连标签和三位数都排不下时才改成单列。
        val pairWidth = (maxWidth - 8.dp) / 2
        val textWidth = with(LocalDensity.current) { 14.sp.toDp() * 5 }
        val columns = if (pairWidth >= textWidth + 10.dp) 2 else 1
        val tight = columns == 2 && pairWidth < textWidth + 26.dp
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            draft.girths.entries.chunked(columns).forEach { pair ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    pair.forEach { (key, label) ->
                        Row(Modifier.weight(1f).background(Tint, RoundedCornerShape(10.dp))
                            .padding(horizontal = if (tight) 4.dp else 10.dp).heightIn(min = 40.dp),
                            horizontalArrangement = Arrangement.spacedBy(if (tight) 2.dp else 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Label(label, size = 12, color = Muted)
                            BodyInput(draft.value(key), { draft.change(key, it) }, "$label cm",
                                Modifier.weight(1f), hint = "–", small = true, enabled = !draft.saving.value)
                        }
                    }
                }
            }
        }
    }
}
