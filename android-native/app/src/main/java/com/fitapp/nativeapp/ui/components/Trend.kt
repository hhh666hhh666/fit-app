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
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch

import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.drawscope.Stroke
import kotlin.math.roundToInt

@Composable
fun Trend(values:List<Float>,modifier:Modifier=Modifier,color:Color=Accent,labels:List<String> =emptyList()) {
    if(values.isEmpty()){ Label("暂无记录",modifier,color=Muted); return }
    var span by remember(values){mutableFloatStateOf(values.size.coerceAtMost(30).toFloat())}
    var end by remember(values){mutableFloatStateOf(values.size.toFloat())}
    var cursor by remember(values){mutableIntStateOf(values.lastIndex)}
    val count=span.roundToInt().coerceIn(1,values.size)
    val right=end.roundToInt().coerceIn(count,values.size)
    val left=right-count
    val window=values.subList(left,right)
    val low=window.minOrNull() ?: 0f
    val range=(window.maxOrNull()!!-low)
    val at=cursor.coerceIn(left,right-1)
    Column(modifier.fillMaxWidth().heightIn(min=125.dp)) {
        Line { Label(labels.getOrNull(at) ?: "第 ${at+1} 项",size=12,color=Muted)
            Num(values[at].toString().removeSuffix(".0"),size=17)
            Spacer(Modifier.weight(1f));Label("双指缩放 · 拖动查看",size=11,color=Muted) }
        Canvas(Modifier.fillMaxWidth().weight(1f).padding(vertical=12.dp,horizontal=5.dp)
            .pointerInput(left,right){detectTapGestures { cursor=left+((count-1)*it.x/size.width).roundToInt() }}
            .pointerInput(values){ detectTransformGestures { center,pan,zoom,_ ->
                val pos=(center.x/size.width).coerceIn(0f,1f)
                val old=span
                span=(old/zoom).coerceIn(minOf(3,values.size).toFloat(),minOf(365,values.size).toFloat())
                end=(end+(span-old)*(1-pos)-pan.x*span/size.width).coerceIn(span,values.size.toFloat())
                cursor=(end-span+pos*(span-1)).roundToInt()
            } }) {
            repeat(4){ val y=size.height*it/3;drawLine(LineColor,Offset(0f,y),Offset(size.width,y),1.dp.toPx()) }
            fun point(i:Int)=Offset(if(count==1) size.width/2 else i*size.width/(count-1),
                if(range<=0f) size.height/2 else size.height*(1-(window[i]-low)/range))
            val path=Path()
            for(i in window.indices){val p=point(i); if(i==0)path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)}
            drawPath(path,color,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            path.lineTo(size.width,size.height);path.lineTo(0f,size.height);path.close()
            drawPath(path,Brush.verticalGradient(listOf(color.copy(.2f),Color.Transparent)))
            val p=point(at-left)
            drawLine(color.copy(.6f),Offset(p.x,0f),Offset(p.x,size.height),1.dp.toPx())
            drawCircle(Surface,6.dp.toPx(),p);drawCircle(color,4.dp.toPx(),p)
        }
        Line { Label(labels.getOrNull(left).orEmpty(),size=11,color=Muted)
            Spacer(Modifier.weight(1f));Label(labels.getOrNull(right-1).orEmpty(),size=11,color=Muted) }
    }
}
