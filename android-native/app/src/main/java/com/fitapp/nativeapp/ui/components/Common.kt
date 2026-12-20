@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class,androidx.compose.material.ExperimentalMaterialApi::class)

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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.pullrefresh.*
import androidx.compose.ui.text.input.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import kotlinx.coroutines.delay

@Composable fun Label(text:String,modifier:Modifier=Modifier,size:Int=15,color:Color=Ink,bold:Boolean=false) =
    Text(text,modifier,color,fontSize=size.sp,fontWeight=if(bold) FontWeight.Bold else FontWeight.Normal,lineHeight=(size*1.36f).sp)

@Composable fun Num(text:String,modifier:Modifier=Modifier,size:Int=22,color:Color=Ink) =
    Text(text,modifier,color,fontSize=size.sp,fontFamily=Digits,fontWeight=FontWeight.ExtraBold,lineHeight=(size*1.19f).sp)

@Composable fun Line(modifier:Modifier=Modifier,content:@Composable RowScope.()->Unit) =
    Row(modifier,Arrangement.spacedBy(8.dp),Alignment.CenterVertically,content)

fun Modifier.glassFrame(shape:Shape=FitRound,tint:Color=Frost) =
    shadow(if (tint == FloatFrost) 16.dp else 10.dp, shape, clip = false,
        ambientColor = FrostShadow.copy(alpha = .16f),
        spotColor = FrostShadow.copy(alpha = if (tint == FloatFrost) .36f else .22f))
        .clip(shape).background(tint)
        .border(.75.dp, Brush.verticalGradient(listOf(Surface, FrostEdge)), shape)

@Composable fun Glass(modifier:Modifier=Modifier,onClick:(()->Unit)?=null,content:@Composable ColumnScope.()->Unit) {
    Column(modifier.fillMaxWidth().glassFrame()
        .then(if(onClick==null) Modifier else Modifier.clickable(onClick=onClick))
        .padding(horizontal=CardInset,vertical=16.dp),Arrangement.spacedBy(8.dp),content=content)
}

@Composable fun Action(text:String,modifier:Modifier=Modifier,enabled:Boolean=true,onClick:()->Unit) {
    Box(modifier.defaultMinSize(minHeight=ButtonHeight).alpha(if(enabled)1f else .48f)
        .shadow(6.dp,CircleShape,ambientColor=Accent,spotColor=Accent.copy(.4f))
        .background(Ember,CircleShape).clip(CircleShape)
        .clickable(enabled=enabled,role=androidx.compose.ui.semantics.Role.Button,onClick=onClick)
        .padding(horizontal=18.dp,vertical=10.dp),contentAlignment=Alignment.Center) {
        Label(text,color=Surface,bold=true)
    }
}
@Composable fun Chip(text:String,selected:Boolean=false,modifier:Modifier=Modifier,onClick:()->Unit) {
    Box(modifier.clip(CircleShape).background(if(selected) Wash else Tint)
        .semantics { this.selected = selected }
        .clickable(role=androidx.compose.ui.semantics.Role.Button,onClick=onClick).padding(horizontal=12.dp,vertical=8.dp),contentAlignment=Alignment.Center) {
        Label(text,size=13,color=if(selected) Deep else Ink,bold=selected)
    }
}
@Composable fun Field(value:String,onChange:(String)->Unit,hint:String="",modifier:Modifier=Modifier,
                      numeric:Boolean=false,singleLine:Boolean=true,password:Boolean=false) {
    val font=if(numeric) Digits else FontFamily.Default
    BasicTextField(value,onChange,modifier.defaultMinSize(minHeight=46.dp)
        .background(Surface,FormRound).padding(horizontal=14.dp,vertical=12.dp),
        singleLine=singleLine, cursorBrush=SolidColor(Accent),
        visualTransformation=if(password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions=KeyboardOptions(keyboardType=when {password->KeyboardType.Password;numeric->KeyboardType.Decimal;else->KeyboardType.Text}),
        textStyle=LocalTextStyle.current.copy(color=Ink,fontSize=16.sp,fontFamily=font,fontWeight=if(numeric) FontWeight.Bold else FontWeight.Normal),
        decorationBox={ inner -> Box(contentAlignment=Alignment.CenterStart) {
            if(value.isEmpty()) Label(hint,size=14,color=Muted)
            inner()
        }})
}

@Composable fun Refreshable(app:FitApp,content:@Composable ()->Unit) {
    var refreshing by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    val state=rememberPullRefreshState(refreshing,{
        refreshing=true; app.refresh()
        scope.launch { delay(650); refreshing=false }
    })
    Box(Modifier.fillMaxSize().pullRefresh(state)) {
        content()
        PullRefreshIndicator(refreshing,state,Modifier.align(Alignment.TopCenter),backgroundColor=Surface,contentColor=Accent)
    }
}

// A form may be created only after its data loads. Register its primary action
// for the lifetime of that composition, keeping the latest input in the callback.
private class PageFooter {
    var content by mutableStateOf<(@Composable () -> Unit)?>(null)
}

private val LocalPageFooter = staticCompositionLocalOf<PageFooter?> { null }

@Composable internal fun PageAction(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val footer = LocalPageFooter.current
    if (footer == null) {
        Action(text, Modifier.fillMaxWidth(), enabled, onClick)
        return
    }
    val current by rememberUpdatedState(onClick)
    DisposableEffect(footer, text, enabled) {
        footer.content = { Action(text, Modifier.fillMaxWidth(), enabled) { current() } }
        onDispose { footer.content = null }
    }
}

@Composable fun Page(app:FitApp,title:String,back:Boolean=true,actions:@Composable RowScope.()->Unit={},
                     onBack:()->Unit=app::back,footer:(@Composable ()->Unit)?=null,
                     dock:(@Composable ()->Unit)?=null,content:@Composable ColumnScope.()->Unit) {
    val slot = remember { PageFooter() }
    Column(Modifier.fillMaxSize()) {
        Line(Modifier.fillMaxWidth().padding(start=if(back) 9.dp else 25.dp,end=PageGutter,top=if(back) 16.dp else 27.dp,bottom=10.dp)) {
            if(back) IconButton(onClick=onBack) { Icon(Icons.Rounded.ChevronLeft,"返回",tint=Ink) }
            val heading=if(back && title.length>6) 21 else 31
            Text(title,Modifier.weight(1f),color=Ink,fontSize=heading.sp,fontWeight=FontWeight.Bold,
                maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            actions()
        }
        dock?.invoke()
        CompositionLocalProvider(LocalPageFooter provides if (footer == null) slot else null) {
            Box(Modifier.weight(1f)) { Refreshable(app) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    .padding(start=PageGutter,end=PageGutter,bottom=36.dp,top=4.dp),
                    verticalArrangement=Arrangement.spacedBy(14.dp),content=content)
            } }
        }
        val bottom = footer ?: slot.content
        if (bottom != null) Box(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=14.dp)
            .heightIn(min=ButtonHeight), propagateMinConstraints=true) { bottom() }
    }
}

@Composable internal fun Segments(labels:List<String>,selected:Int,modifier:Modifier=Modifier,change:(Int)->Unit) {
    Row(modifier.glassFrame(CircleShape).padding(4.dp)) {
        labels.forEachIndexed { index,label ->
            val active=selected==index
            val item=if(modifier==Modifier) Modifier else Modifier.weight(1f)
            Box(item.clip(CircleShape).background(if(active) Tint else Color.Transparent)
                .clickable { change(index) }.padding(vertical=8.dp,horizontal=12.dp),contentAlignment=Alignment.Center) {
                Label(label,size=13,bold=active)
            }
        }
    }
}

@Composable fun Sheet(title:String,onDismiss:()->Unit,footer:(@Composable () -> Unit)? = null,content:@Composable ColumnScope.()->Unit) {
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp),containerColor=Sky,scrimColor=Ink.copy(alpha=.32f)) {
        SheetUploads()
        val limit = LocalConfiguration.current.screenHeightDp.dp * (if (footer == null) .93f else .78f)
        Column(Modifier.fillMaxWidth().heightIn(max=limit).navigationBarsPadding().imePadding()
            .padding(horizontal=PageGutter)) {
            Line(Modifier.fillMaxWidth()) {
                Label(title,Modifier.weight(1f),20,bold=true)
                IconButton(onClick=onDismiss){Icon(Icons.Rounded.Close,"关闭",tint=Muted)}
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill=false).verticalScroll(rememberScrollState())
                .padding(bottom=if(footer==null) 24.dp else 12.dp), Arrangement.spacedBy(12.dp)) {
                CompositionLocalProvider(LocalPageFooter provides null) { content() }
            }
            footer?.invoke()
        }
    }
}

@Composable fun Confirm(title:String,message:String,onDismiss:()->Unit,onConfirm:()->Unit) {
    AlertDialog(onDismissRequest=onDismiss,title={Label(title,size=20,bold=true)},
        text={Label(message)},confirmButton={TextButton(onClick=onConfirm){Label("确认",color=Deep,bold=true)}},
        dismissButton={TextButton(onClick=onDismiss){Label("取消",color=Muted)}})
}
