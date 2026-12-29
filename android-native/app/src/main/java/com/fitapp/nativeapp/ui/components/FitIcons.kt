package com.fitapp.nativeapp

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser

// 24-unit paths from the project's FtIcon at the RFC 0004 visual baseline.
internal enum class Glyph(val path:String) {
    Home("M4 10.5 12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-5.5h-5V20H5a1 1 0 0 1-1-1z"),
    Log("M9 6h11M9 12h11M9 18h11M4.5 6h.01M4.5 12h.01M4.5 18h.01"),
    Stats("M5 20v-8M12 20V5M19 20v-5"),
    Person("M16 8a4 4 0 1 1-8 0 4 4 0 1 1 8 0z M4.5 20c1.4-3.4 4.3-5 7.5-5s6.1 1.6 7.5 5"),
    Barbell("M6.5 6.5v11M17.5 6.5v11M3.5 9.5v5M20.5 9.5v5M6.5 12h11"),
    Play("M8.5 5.8v12.4a.8.8 0 0 0 1.2.7l9.6-6.2a.8.8 0 0 0 0-1.4L9.7 5.1a.8.8 0 0 0-1.2.7z"),
    Breakfast("M3 18h18M7 18a5 5 0 0 1 10 0M12 5v3M5.6 9.6 7 11M18.4 9.6 17 11"),
    Lunch("M16 12a4 4 0 1 1-8 0 4 4 0 1 1 8 0z M12 3v2M12 19v2M3 12h2M19 12h2M5.6 5.6 7 7M17 17l1.4 1.4M5.6 18.4 7 17M17 7l1.4-1.4"),
    Dinner("M19.5 14.5A7.5 7.5 0 1 1 9.5 4.5a6 6 0 0 0 10 10z"),
    Snack("M20 12.5A8.5 8.5 0 1 1 11.5 4a3 3 0 0 0 3.5 3.5 3 3 0 0 0 5 5z M8.5 10h.01M12.5 15.5h.01M8 15h.01M16 14.5h.01M11.5 11.5h.01"),
    Water("M12 3.5c3.5 4 6 7.2 6 10.5a6 6 0 0 1-12 0c0-3.3 2.5-6.5 6-10.5z"),
    Weight("M8 4h8a4.5 4.5 0 0 1 4.5 4.5v7A4.5 4.5 0 0 1 16 20H8a4.5 4.5 0 0 1-4.5-4.5v-7A4.5 4.5 0 0 1 8 4z M7.05 11.05a7 7 0 0 1 9.9 0l-2.83 2.83a3 3 0 0 0-4.24 0z M12 16.5l1.6-3.6"),
    Adjust("M3 7h4M11 7h10M7 7a2 2 0 1 1 4 0 2 2 0 1 1-4 0 M3 17h10M17 17h4M13 17a2 2 0 1 1 4 0 2 2 0 1 1-4 0"),
    Tally("M5 5v14M10 5v14M15 5v14M20 5v14M3 17L22 7"),
    Paper("M5 9a3 4 0 1 0 6 0 3 4 0 1 0-6 0z M8 5h8a3 4 0 0 1 3 4v11l-2-1.2-2 1.2-2-1.2-2 1.2V13H8 M8 9h.01"),
    Picture("M5 3h14a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2z M5 20l9-9 7 7 M9.5 8.5a1 1 0 1 1-2 0 1 1 0 1 1 2 0z"),
    ChevronRight("M9.5 6l6 6-6 6")
}

@Composable internal fun FitIcon(icon:Glyph,color:Color,modifier:Modifier,selected:Boolean=false) {
    val path=remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier) {
        scale(size.minDimension/24,Offset.Zero) {
            val width=when {
                selected && icon==Glyph.Stats -> 3f
                selected -> 2.4f
                icon==Glyph.Barbell -> 2.2f
                else -> 1.8f
            }
            val fill=icon==Glyph.Play || selected && icon in listOf(Glyph.Home,Glyph.Person)
            drawPath(path,color,style=if(fill) Fill else Stroke(width,cap=StrokeCap.Round,join=StrokeJoin.Round))
        }
    }
}

internal val TabShape=GenericShape { size,_ ->
    val r=size.height/2
    val c=size.width/2
    val u=size.height/62f
    moveTo(r,0f)
    lineTo(c-43.27f*u,0f)
    cubicTo(c-39*u,0f,c-36*u,3*u,c-35.4f*u,6.55f*u)
    cubicTo(c-28*u,46*u,c+28*u,46*u,c+35.4f*u,6.55f*u)
    cubicTo(c+36*u,3*u,c+39*u,0f,c+43.27f*u,0f)
    lineTo(size.width-r,0f)
    arcTo(Rect(size.width-2*r,0f,size.width,2*r),-90f,180f,false)
    lineTo(r,2*r)
    arcTo(Rect(0f,0f,2*r,2*r),90f,180f,false)
    close()
}
