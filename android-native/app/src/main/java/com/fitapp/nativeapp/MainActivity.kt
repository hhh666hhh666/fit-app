@file:OptIn(ExperimentalFoundationApi::class)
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

import androidx.compose.ui.graphics.drawscope.rotate
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException

class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app=(application as FitApplication).app
        setContent {
            FitTheme {
                LaunchedEffect(Unit){ while(true){app.tick(); delay(15000)} }
                Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                    key(app.epoch) {
                        when {
                            !app.ready -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                            app.locked -> Action("暂时无法读取登录信息，点此重试",Modifier.align(Alignment.Center)){app.restore()}
                            app.userId==0L -> Login(app)
                            else -> Root(app)
                        }
                    }
                    app.report?.let { details ->
                        val clipboard=LocalClipboardManager.current
                        var open by remember { mutableStateOf(false) }
                        Sheet("请求未确认",{app.report=null}){
                            Label("请先刷新并核对操作结果，再决定是否重试。")
                            Chip("诊断详情",open){open=!open}
                            if(open) SelectionContainer { Label(details,size=13) }
                            Action("复制诊断摘要") { clipboard.setText(AnnotatedString(details)); app.report=null }
                        }
                    }
                }
            }
        }
    }
    override fun onResume() { super.onResume(); (application as FitApplication).app.let { app -> app.tick(); if(app.userId>0) app.run { flushWorkouts(app) } } }
}

@Composable private fun Login(app:FitApp) {
    var register by rememberSaveable {mutableStateOf(false)}
    var name by rememberSaveable {mutableStateOf("")}
    var pass by remember {mutableStateOf("")}
    var waiting by remember {mutableStateOf(false)}
    var error by remember {mutableStateOf("")}
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement=Arrangement.spacedBy(20.dp)) {
        Spacer(Modifier.height(64.dp))
        Column {
            Text("fit-app",fontFamily=Digits,fontSize=42.sp,fontWeight=FontWeight.ExtraBold,color=Ink)
            Label("把每一次训练记下来",color=Muted)
        }
        Glass {
            Line(Modifier.fillMaxWidth().background(Tint,CircleShape).padding(3.dp)){
                listOf("登录","注册").forEachIndexed { i,title ->
                    val selected=register==(i==1)
                    Box(Modifier.weight(1f).clip(CircleShape).background(if(selected)Surface else Color.Transparent)
                        .clickable(!waiting){register=i==1;error=""}.padding(10.dp),contentAlignment=Alignment.Center){
                        Label(title,bold=selected)
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Label("用户名",bold=true)
            Field(name,{name=it.take(32)},"字母、数字或下划线，3–32 位",Modifier.fillMaxWidth())
            Label("密码",bold=true)
            Field(pass,{pass=it.take(64)},"至少 6 位",Modifier.fillMaxWidth(),password=true)
            if(error.isNotBlank()) Label(error,color=Danger,size=13)
            Spacer(Modifier.height(6.dp))
            Action(if(waiting)"请稍候…" else if(register)"注册" else "登录",Modifier.fillMaxWidth(),!waiting) {
                if(name.trim().isBlank() || pass.length<6){error="请填写用户名和至少 6 位密码";return@Action}
                waiting=true;error=""
                app.run {
                    try {
                        val result=app.post(if(register)"/auth/register" else "/auth/login",
                            json("username" to name.trim(),"password" to pass)) as Obj
                        app.login(result)
                    } catch(e:Exception){error=(e as? ApiError)?.message ?: "登录未完成，请稍后重试"}
                    finally { waiting=false }
                }
            }
        }
    }
}

private val tabs=listOf("home","log","stats","profile")
@Composable private fun Root(app:FitApp) {
    val holder=rememberSaveableStateHolder()
    val current=app.stack.last()
    BackHandler(app.stack.size>1 || current.route!="home") { app.back() }
    val activeIds=app.stack.map { it.instance }
    val retained=remember { mutableSetOf<Long>() }
    LaunchedEffect(current) {
        retained.add(current.instance)
        delay(450)
        retained.filter { it !in activeIds && it>0 }.forEach { holder.removeState(it.toString()); retained.remove(it) }
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(current,transitionSpec={
            val from=tabs.indexOf(initialState.route)
            val to=tabs.indexOf(targetState.route)
            val sign=if((from>=0 && to>=0 && to<from) || (from<0 && targetState.instance<initialState.instance)) -1 else 1
            slideInHorizontally(tween(275,easing=FitEase)){sign*it} togetherWith
                slideOutHorizontally(tween(275,easing=FitEase)){-sign*it}
        },label="页面") { d ->
            val primary=d.route in tabs
            val key=if(primary)d.route else d.instance.toString()
            Box(Modifier.fillMaxSize().padding(bottom=if(primary)88.dp else 0.dp)) {
                holder.SaveableStateProvider(key) {
                    when(d.route) {
                        "home" -> Home(app)
                        "profile" -> Profile(app)
                        "album","photo" -> Album(app,d)
                        "diet","foods","food-detail","food-edit","eat-count","recognition-log",
                        "recognition-log/detail","recognition-log/stats" -> FoodScreen(app,d.route,d.id,d.arg)
                        "body","bowel","diary","diary-entry","settings","trash","account","agent","changelog" ->
                            LifeScreen(app,d.route,d.id,d.arg)
                        else -> TrainingScreen(app,d.route,d.id,d.arg)
                    }
                }
            }
        }
        if(current.route in tabs) BottomBar(app,current.route,Modifier.align(Alignment.BottomCenter))
        if(current.route=="home") AutoChanges(app)
        UploadPanel(app)
    }
}

@Composable private fun BottomBar(app:FitApp,current:String,modifier:Modifier) {
    val active=app.pref("activeWorkout")=="1"
    val fx=app.pref("resumeFx","meteor")
    Row(modifier.padding(horizontal=16.dp,vertical=10.dp).fillMaxWidth().glassFrame(CircleShape,Surface.copy(.9f))
        .height(68.dp).padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
        tabs.forEachIndexed { i,key ->
            if(i==2) {
                val angle=if(active && fx!="off") rememberInfiniteTransition(label="训练")
                    .animateFloat(0f,360f,infiniteRepeatable(tween(2200,easing=LinearEasing)),label="光轨").value else 0f
                Box(Modifier.size(64.dp).drawBehind {
                    if(active && fx!="off") rotate(angle) {
                        drawArc(Brush.sweepGradient(listOf(Color.Transparent,if(fx=="glow")Protein else Accent)),0f,359f,false,
                            style=androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                    }
                }.padding(5.dp).clip(CircleShape).background(Ember).combinedClickable(
                    onLongClick={app.go("start")},onClick={app.go(if(active)"session" else "start")} ),
                    contentAlignment=Alignment.Center) {
                    Icon(if(active)Icons.Rounded.PlayArrow else Icons.Rounded.Add,
                        if(active)"继续训练" else "开始训练",Modifier.size(32.dp),tint=Surface)
                }
            }
            val selected=current==key
            val color=if(selected) Deep else Muted
            Column(Modifier.weight(1f).fillMaxHeight().clickable {if(!selected) app.tab(key)},
                Arrangement.Center,Alignment.CenterHorizontally){
                Icon(listOf(Icons.Rounded.Home,Icons.Rounded.EventNote,Icons.Rounded.BarChart,Icons.Rounded.Person)[i],
                    null,Modifier.size(23.dp),tint=color)
                Label(listOf("首页","日志","统计","我的")[i],size=11,color=color,bold=selected)
            }
        }
    }
}
