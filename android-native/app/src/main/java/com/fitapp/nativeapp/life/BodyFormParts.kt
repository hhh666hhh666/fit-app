package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun BodyFormSheet(
    title: String, dismiss: () -> Unit, hint: String?, footer: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Sheet(title, dismiss, compactClose = true, slideClose = true, footer = {
        Box(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 18.dp)) { footer() }
    }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (hint != null) Label(hint, Modifier.padding(bottom = 5.dp), size = 14, color = Muted)
            content()
        }
    }
}

@Composable
internal fun BodyGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color.White, RoundedCornerShape(24.dp))
        .padding(horizontal = 14.dp, vertical = 2.dp), content = content)
}

@Composable
internal fun BodyRule() = HorizontalDivider(thickness = Dp.Hairline, color = LineColor)

@Composable
internal fun BodyFormRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically, content)
}

@Composable
internal fun BodyChoice(labels: List<String>, selected: Int, enabled: Boolean = true, change: (Int) -> Unit) {
    Box(Modifier.selectableGroup().border(.5.dp, LineColor, CircleShape).padding(2.dp)) {
        MovingSelection(selected, labels.size) { anchor ->
            labels.forEachIndexed { index, label ->
                val active = selected == index
                Label(label, anchor(index).fitSelectable(active, enabled = enabled, role = Role.RadioButton) { change(index) }
                    .padding(horizontal = 11.dp, vertical = 5.dp), size = 12,
                    color = if (active) Ink else Muted, bold = active)
            }
        }
    }
}

@Composable
internal fun BodyDateRow(label: String, value: String, enabled: Boolean = true, onClick: () -> Unit) {
    BodyFormRow(Modifier.fitClick(enabled = enabled, role = Role.Button, onClick = onClick)) {
        Label(label, Modifier.weight(1f), size = 13, color = Muted)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Num(value)
            FitIcon(Glyph.ChevronRight, Muted, Modifier.size(16.dp))
        }
    }
}

@Composable
internal fun BodyInput(
    value: String, change: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    hint: String = "", numeric: Boolean = true, small: Boolean = false, enabled: Boolean = true
) {
    val style = if (numeric) FitType.number else FitType.body
    BasicTextField(value, change, modifier.semantics { contentDescription = label },
        enabled = enabled, singleLine = true, cursorBrush = SolidColor(Accent),
        textStyle = style.copy(color = Ink, textAlign = TextAlign.End,
            fontSize = if (small || !numeric) 14.sp else 17.sp, lineHeight = 23.sp),
        keyboardOptions = KeyboardOptions(
            keyboardType = if (numeric) KeyboardType.Decimal else KeyboardType.Text,
            imeAction = ImeAction.Done
        ), decorationBox = { input ->
            Box(Modifier.fillMaxWidth().heightIn(min = if (small) 40.dp else 48.dp),
                contentAlignment = Alignment.CenterEnd) {
                if (value.isEmpty() && hint.isNotEmpty()) {
                    Text(hint, color = LoginHint, style = FitType.body, fontSize = 14.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                input()
            }
        })
}

@Composable
internal fun BodyTick(checked: Boolean) {
    val mark = if (checked) Modifier.background(Ink, CircleShape)
        else Modifier.border(.75.dp, Muted.copy(alpha = .4f), CircleShape)
    Box(Modifier.size(20.dp).then(mark), contentAlignment = Alignment.Center) {
        if (checked) Icon(Icons.Rounded.Check, null, Modifier.size(13.dp), tint = Color.White)
    }
}
