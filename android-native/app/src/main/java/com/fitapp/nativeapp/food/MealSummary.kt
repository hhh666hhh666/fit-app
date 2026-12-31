package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun MealSummary(
    app: FitApp,
    items: List<Obj>,
    units: Map<Long, String>,
    main: Boolean,
    allowEdit: Boolean,
    onEdit: (Long) -> Unit,
    onSaveCombo: () -> Unit,
    selection: Set<Long>? = null,
    onSelectionChange: (Set<Long>?) -> Unit = {},
    editor: @Composable (Obj) -> Unit = {},
    footer: @Composable () -> Unit = {}
) {
    val canSelect = !main && selection == null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.fillMaxWidth().testTag("meal-summary").clip(FitRound).background(Surface)
            .padding(horizontal = 15.dp, vertical = 4.dp)) {
            Line(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 7.dp)) {
                if (selection == null) {
                    Text("这一餐", Modifier.weight(1f).alignByBaseline(), style = FitType.sectionTitle,
                        fontSize = 16.sp, color = Ink)
                    val calories = items.sumOf { it.optDouble("kcal", 0.0) }.foodNumber(0)
                    Num("合计 $calories 大卡", Modifier.alignByBaseline(), size = 14)
                } else {
                    Num("已选 ${selection.size} 项", Modifier.weight(1f))
                    if (allowEdit) Chip("取消") { onSelectionChange(null) }
                }
            }
            if (items.isEmpty()) {
                Text("还没有记录", Modifier.padding(top = 8.dp, bottom = 13.dp), style = FitType.body,
                    fontSize = 12.5.sp, color = Muted)
            } else if (canSelect && allowEdit) {
                Chip("批量改时刻", modifier = Modifier.padding(bottom = 6.dp)) { onSelectionChange(emptySet()) }
            }
            items.forEach { record ->
                val id = record.getLong("id")
                key(id) {
                    HorizontalDivider(thickness = .5.dp, color = LineColor)
                    val amount = recordedAmount(record, units[record.optLong("foodId")])
                    val time = if (main) "" else record.str("time")
                    val portion = if (time.isBlank()) amount else "$time · $amount"
                    val chosen = selection?.contains(id)
                    val click = Modifier.fillMaxWidth().testTag("meal-entry-$id")
                        .then(if (chosen != null) Modifier.semantics { selected = chosen } else Modifier)
                        .fitCombinedClick(
                            enabled = allowEdit,
                            onLongClickLabel = if (canSelect) "批量改时刻" else null,
                            onLongClick = if (canSelect) ({ onSelectionChange(setOf(id)) }) else null,
                            onClick = {
                                when {
                                    selection == null -> onEdit(id)
                                    id in selection -> onSelectionChange(selection - id)
                                    selection.size < MaxSnackSelection -> onSelectionChange(selection + id)
                                    else -> app.toast("一次最多改 $MaxSnackSelection 条")
                                }
                            }
                        )
                    Line(click) {
                        if (chosen != null) {
                            Box(Modifier.size(20.dp).border(1.dp, LineColor, CircleShape),
                                contentAlignment = Alignment.Center) {
                                if (chosen) Icon(Icons.Rounded.Check, null, Modifier.fillMaxSize()
                                    .background(Ink, CircleShape).padding(3.dp), tint = Surface)
                            }
                        }
                        MealEntryRow(app, record, portion, Modifier.weight(1f))
                    }
                    editor(record)
                }
            }
            if (selection != null && items.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().padding(bottom = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) { footer() }
            }
        }
        if (allowEdit && selection == null && items.any { it.optLong("foodId") > 0 }) {
            Row(Modifier.align(Alignment.CenterHorizontally).fitClick(PressStyle.Scale, role = Role.Button,
                onClick = onSaveCombo).background(Tint, CircleShape).padding(horizontal = 15.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                MealPlus(Modifier.size(11.dp), Ink, 1.4.dp)
                Label("把这一餐存为组合", size = 14)
            }
        }
    }
}
