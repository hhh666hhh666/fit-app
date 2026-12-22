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

private fun trendLabel(value:Float,unit:String) =
    value.toString().toBigDecimal().stripTrailingZeros().toPlainString()+unit

@Composable
fun Trend(
    values: List<Float>, modifier: Modifier = Modifier, color: Color = Accent,
    labels: List<String> = emptyList(), unit: String = "", target: Float? = null, zeroBased: Boolean = false
) {
    if(values.none { it.isFinite() }){ Label("暂无记录",modifier,color=Muted); return }
    var span by remember(values){mutableFloatStateOf(values.size.coerceAtMost(30).toFloat())}
    var end by remember(values){mutableFloatStateOf(values.size.toFloat())}
    var cursor by remember(values){mutableIntStateOf(values.lastIndex)}
    val count by remember(values) { derivedStateOf { span.roundToInt().coerceIn(1,values.size) } }
    val right by remember(values) { derivedStateOf { end.roundToInt().coerceIn(count,values.size) } }
    val left=right-count
    val window=values.subList(left,right)
    val points=window.indices.filter { window[it].isFinite() }
    val goal = target?.takeIf { it.isFinite() && it > 0 }
    val low = if (zeroBased) 0f else points.minOfOrNull { window[it] } ?: 0f
    val peak = points.maxOfOrNull { window[it] } ?: low
    val high = if (zeroBased) kotlin.math.ceil(maxOf(peak, goal ?: 0f) * 1.15f).coerceAtLeast(1f) else peak
    val range=high-low
    fun selected() = cursor.coerceIn(left,right-1)
    fun point(i: Int, width: Float, height: Float) = Offset(
        if (count == 1) width / 2 else i * width / (count - 1),
        if (range <= 0f) height / 2 else height * (1 - (window[i] - low) / range)
    )
    Column(modifier.fillMaxWidth().heightIn(min=125.dp)) {
        Line(Modifier.graphicsLayer()) {
            val at = selected()
            Label(labels.getOrNull(at) ?: "第 ${at+1} 项",size=12,color=Muted)
            Num(if(values[at].isFinite()) trendLabel(values[at],unit) else "—",size=17)
            Spacer(Modifier.weight(1f));Label("双指缩放 · 拖动查看",size=11,color=Muted) }
        Row(Modifier.fillMaxWidth().weight(1f)) {
            if(points.isNotEmpty()) {
                Column(Modifier.fillMaxHeight().padding(vertical=4.dp),
                    verticalArrangement=if(high==low) Arrangement.Center else Arrangement.SpaceBetween,
                    horizontalAlignment=Alignment.End) {
                    Label(trendLabel(high,unit),size=11,color=Muted)
                    if(high!=low) Label(trendLabel(low,unit),size=11,color=Muted)
                }
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical=12.dp,horizontal=5.dp)
                .pointerInput(left,right){detectTapGestures { cursor=left+((count-1)*it.x/size.width).roundToInt() }}
                .pointerInput(values){ detectTransformGestures { center,pan,zoom,_ ->
                    val pos=(center.x/size.width).coerceIn(0f,1f)
                    val old=span
                    span=(old/zoom).coerceIn(minOf(3,values.size).toFloat(),minOf(365,values.size).toFloat())
                    end=(end+(span-old)*(1-pos)-pan.x*span/size.width).coerceIn(span,values.size.toFloat())
                    cursor=(end-span+pos*(span-1)).roundToInt()
                } }
                // 游标移动只更新读数和指示线，窗口不变时复用内层的折线与渐变。
                .graphicsLayer()
                .drawWithContent {
                    drawContent()
                    if (points.isEmpty()) return@drawWithContent
                    val at = selected()
                    val p = point(at - left, size.width, size.height)
                    drawLine(color.copy(.6f), Offset(p.x, 0f), Offset(p.x, size.height), 1.dp.toPx())
                    if (values[at].isFinite()) {
                        drawCircle(Surface, 6.dp.toPx(), p)
                        drawCircle(color, 4.dp.toPx(), p)
                    }
                }
                .graphicsLayer()) {
                val lines=if(range>0f) 4 else 1
                repeat(lines) {
                    val y=if(lines==1) size.height/2 else size.height*it/(lines-1)
                    drawLine(LineColor,Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                }
                if (goal != null && goal > low && goal < high) {
                    val y = size.height * (1f - (goal - low) / range)
                    val dash = 6.dp.toPx()
                    drawLine(Muted, Offset(0f, y), Offset(size.width, y), 1.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(dash, dash)))
                }
                fun position(i: Int) = point(i, size.width, size.height)
                val path=Path()
                if(points.isEmpty()) return@Canvas
                for(i in points){val p=position(i); if(i==points.first())path.moveTo(p.x,p.y) else path.lineTo(p.x,p.y)}
                drawPath(path,color,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
                path.lineTo(position(points.last()).x,size.height)
                path.lineTo(position(points.first()).x,size.height)
                path.close()
                if(points.size<32) for(i in points) drawCircle(color,2.dp.toPx(),position(i))
                drawPath(path,Brush.verticalGradient(listOf(color.copy(.2f),Color.Transparent)))
            }
        }
        Line { Label(labels.getOrNull(left).orEmpty(),size=11,color=Muted)
            Spacer(Modifier.weight(1f));Label(labels.getOrNull(right-1).orEmpty(),size=11,color=Muted) }
    }
}
