package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch

import androidx.compose.animation.core.CubicBezierEasing

val Ink=Color(0xff1d1d1f)
val Muted=Color(0xff6e6e73)
val Accent=Color(0xffd9521b)
val Deep=Color(0xffb8410f)
val Wash=Color(0xfffde8dc)
val Danger=Color(0xffc0392b)
val Surface=Color.White
val LineColor=Color(0x143c506e)
val Protein=Color(0xffe99a5e)
val Carb=Color(0xff86a9d9)
val Fat=Color(0xffe08f8f)
val Water=Color(0xff74bdb5)
val Sun=Color(0xffac7418)
val Teal=Color(0xff187b71)
val Frost=Color(0x9effffff)
val FloatFrost=Color(0xb8fafcfe)
val FrostEdge=Color(0xd9ffffff)
val FrostShadow=Color(0xff1e3250)
val Tint=Color(0x1f788caa)
val CanvasBottom=Color(0xfff6f9fc)
val PageGutter=20.dp
val CardInset=19.dp
val LoginSurface=Color(0xd9ffffff)
val LoginHint=Color(0xff87878c)
val SelectedTab=Color(0x19788caa)
val FormRound=RoundedCornerShape(16.dp)
val ButtonHeight=54.dp
val BarScrim=Brush.verticalGradient(
    0f to CanvasBottom.copy(alpha=0f), .42f to CanvasBottom.copy(alpha=.94f), .7f to CanvasBottom
)
val Sky=Color(0xffeff4f9)
val TabFrost=Sky.copy(alpha=.94f)
val SheetGrip=Color(0xffdce2ea)
internal val NutritionSheetSurface = Color(0xfff5f6f8)
internal val NutritionSheetAction = Color(0xffdf5219)
internal val NutritionSheetHint = Color(0xff9499a5)
val HomeRecordInk=Color(0xff87570a)
val CountIconTint=Color(0xffe6ecf6)
val CountIconInk=Color(0xff4b6694)
val CountDash=Color(0xffc7ccd4)
val DietLinkInk=Color(0xff3a3a3c)
val IntakeFill=Brush.horizontalGradient(listOf(Color(0xfff59a5b), Color(0xffe5602a)))
val Viewer=Color(0xff0a0b0d)
val ViewerControl=Color(0xff111214)
val ViewerInk=Color.White
val MealTints=listOf(0xfffdefe4,0xfffdf3dc,0xffeceaf6,0xfffbe7e7,0xffe2f2f0,0xffe6f4e1,0xfff1ebe4,0xfffdefe4).map(::Color)
val UrineSwatches=listOf(0xfff4f6f3,0xfff7efb4,0xfff2dc62,0xffe0b52c,0xffc98a1e,0xff8a5a2b,0xffd98a8f).map(::Color)
val MealInks=listOf(0xffc2581f,0xffb07a12,0xff6257a8,0xffb24b4b,0xff2f8178,0xff3d7a33,0xff86664a,0xffc2581f).map(::Color)
val Mist=Brush.verticalGradient(0f to Color(0xffe4ecf5), .42f to Sky, 1f to CanvasBottom)
val Comet = Color(0xffff7a3a)
val TabEase = CubicBezierEasing(.22f,.61f,.36f,1f)
val Ember=Brush.verticalGradient(listOf(Color(0xffe8642c),Color(0xffd24b15)))
val FitRound=RoundedCornerShape(25.dp)
val FitEase=CubicBezierEasing(.16f,1f,.3f,1f)
val Digits=FontFamily(Font(R.font.nunito_700,FontWeight.Bold),Font(R.font.nunito_800,FontWeight.ExtraBold))
val FitScheme=lightColorScheme(primary=Accent,onPrimary=Surface,surface=Surface,onSurface=Ink,
    background=Sky, onBackground=Ink, secondary=Deep, error=Danger, primaryContainer=Wash,onPrimaryContainer=Deep)

@Composable fun FitTheme(content:@Composable ()->Unit) {
    MaterialTheme(colorScheme=FitScheme, typography=FitType.typography) {
        val backdrop = remember { GlassBackdrop() }
        CompositionLocalProvider(LocalGlassBackdrop provides backdrop, LocalMotionEnabled provides motionEnabled()) {
            Box(Modifier.fillMaxSize().onSizeChanged { backdrop.viewport = it }.drawWithCache {
                val sky = skyPainter(size)
                onDrawBehind { sky() }
            }) { content() }
        }
    }
}

internal fun skyPainter(size: androidx.compose.ui.geometry.Size): DrawScope.() -> Unit {
    // The reference defines elliptical radii in 750 design units, fading to clear at 70%.
    val unit = size.width * .7f / 750f
    fun glow(x: Float, y: Float, rx: Float, ry: Float, color: Color): DrawScope.() -> Unit {
        val center = Offset(size.width * x, size.height * y)
        val radius = unit * rx
        val brush = Brush.radialGradient(listOf(color, color.copy(alpha = 0f)), center, radius)
        return {
            scale(1f, ry / rx, center) { drawCircle(brush, radius, center) }
        }
    }
    val sky = glow(.96f, .02f, 640f, 520f, Color(0xd9bad6f4))
    val blue = glow(-.06f, .42f, 600f, 480f, Color(0xe6cde0f6))
    val sunset = glow(1f, .74f, 560f, 440f, Color(0x73ffd6c0))
    return {
        drawRect(Mist)
        sunset()
        blue()
        sky()
    }
}
