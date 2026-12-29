package com.fitapp.nativeapp

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

internal val UploadRound = RoundedCornerShape(26.dp)
internal val UploadEase = CubicBezierEasing(.22f, .86f, .25f, 1.03f)
internal val UploadFold = spring(dampingRatio = 1f, stiffness = 580f, visibilityThreshold = .001f)
internal val UploadIconTint = Color(0xfffeeee5)
internal val UploadDiaryInk = Color(0xff396baf)
internal val UploadDiaryTint = Color(0xffe7f1ff)
internal val UploadScanInk = Color(0xff216f67)
internal val UploadScanTint = Color(0xffdef4ef)
internal val UploadSuccessInk = Color(0xff317334)
