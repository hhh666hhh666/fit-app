package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CameraAlt
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun PhotoSourceSheet(dismiss: () -> Unit, camera: () -> Unit, album: () -> Unit) {
    PhotoChoices("添加照片", dismiss, "拍照", Icons.Outlined.CameraAlt, camera, "从相册选择", album)
}

@Composable
internal fun DiaryPictureSheet(dismiss: () -> Unit, upload: () -> Unit, album: () -> Unit) {
    PhotoChoices("插入图片", dismiss, "上传新图", Icons.Outlined.FileUpload, upload, "从相册选", album)
}

@Composable
private fun PhotoChoices(
    title: String, dismiss: () -> Unit, first: String, icon: ImageVector, chooseFirst: () -> Unit,
    second: String, chooseSecond: () -> Unit
) {
    Sheet(title, dismiss, compactClose = true, slideClose = true) {
        val shape = RoundedCornerShape(19.dp)
        Column(Modifier.fillMaxWidth().padding(top = 6.dp)
            .glassShadow(shape, floating = false).clip(shape).background(Surface)) {
            PhotoSourceRow(first, icon, Accent, Wash, chooseFirst)
            HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), thickness = Dp.Hairline, color = LineColor)
            PhotoSourceRow(second, Icons.Outlined.Image, CountIconInk, CountIconTint, chooseSecond)
        }
    }
}

@Composable
private fun PhotoSourceRow(label: String, icon: ImageVector, ink: Color, tint: Color, select: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().pressFeedback(source, shrink = false)
            .clickable(source, indication = null, role = Role.Button, onClick = select)
            .heightIn(min = 59.dp).padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(36.dp).background(tint, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(22.dp), tint = ink)
        }
        Label(label, Modifier.weight(1f), size = 16, bold = true)
        FitIcon(Glyph.ChevronRight, Muted.copy(alpha = .65f), Modifier.size(18.dp))
    }
}
