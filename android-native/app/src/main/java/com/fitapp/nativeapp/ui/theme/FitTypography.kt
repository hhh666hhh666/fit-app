package com.fitapp.nativeapp

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Keep system glyphs for prose. The bundled Nunito subset falls back to Android for Chinese. */
internal object FitType {
    val body = TextStyle(
        fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
        fontSize = 15.sp, lineHeight = 21.sp, letterSpacing = 0.sp
    )
    val caption = body.copy(fontSize = 12.sp, lineHeight = 17.sp)
    val itemTitle = body.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold)
    val sectionTitle = body.copy(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold)
    val sheetTitle = body.copy(fontSize = 21.sp, lineHeight = 29.sp, fontWeight = FontWeight.Bold)

    // Use the same weight for a value and its unit, even when a large metric has to shrink.
    val number = body.copy(fontFamily = Digits, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
    val metric = number.copy(fontWeight = FontWeight.ExtraBold)
    val detailNumber = number.copy(fontSize = 11.5.sp, lineHeight = 16.sp)
    val smallNumber = number.copy(fontSize = 12.5.sp, lineHeight = 17.5.sp)

    val typography = Typography(
        bodyLarge = body, bodyMedium = body.copy(fontSize = 14.sp, lineHeight = 20.sp),
        bodySmall = caption, titleLarge = sheetTitle, titleMedium = sectionTitle, titleSmall = itemTitle
    )
}
