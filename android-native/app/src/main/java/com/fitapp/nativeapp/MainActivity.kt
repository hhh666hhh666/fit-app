@file:OptIn(ExperimentalFoundationApi::class)
package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*

import androidx.compose.ui.graphics.drawscope.rotate
import android.os.Bundle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

import androidx.activity.ComponentActivity
import androidx.activity.compose.*
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.compose.animation.core.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.text.selection.SelectionContainer
import com.fitapp.nativeapp.update.InstallRecoveryPage
import com.fitapp.nativeapp.update.UpdateHost
import kotlinx.coroutines.delay

internal val LocalViewerVisible = staticCompositionLocalOf<MutableState<Boolean>?> { null }

@Composable
internal fun ComponentActivity.SystemBarFrame(content: @Composable BoxScope.() -> Unit) {
    val viewer = remember { mutableStateOf(false) }
    val status = WindowInsets.statusBars
    val controller = remember { androidx.core.view.WindowCompat.getInsetsController(window, window.decorView) }
    LaunchedEffect(viewer.value) {
        controller.isAppearanceLightStatusBars = !viewer.value
    }
    val navigation = if (android.os.Build.VERSION.SDK_INT < 30) {
        WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)
    } else WindowInsets(0)
    CompositionLocalProvider(LocalViewerVisible provides viewer, LocalSheetNavigation provides navigation) {
        Box(Modifier.fillMaxSize().drawBehind {
            if (viewer.value) drawRect(Viewer, size = androidx.compose.ui.geometry.Size(
                size.width, status.getTop(this).toFloat()
            ))
        }.systemBarsPadding().imePadding(), content = content)
    }
}

class MainActivity:ComponentActivity() {
    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        // 晴窗始终使用浅色背景，即使系统主题为深色也需要深色系统图标。
        val lightBar = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK)
        enableEdgeToEdge(statusBarStyle = lightBar, navigationBarStyle = lightBar)
        val app=(application as FitApplication).app
        setContent {
            FitTheme {
                LaunchedEffect(Unit){ while(true){app.tick(); delay(15000)} }
                SystemBarFrame {
                    key(app.epoch) {
                        when {
                            app.installGuard.blocked -> InstallRecoveryPage(app, this@MainActivity)
                            !app.ready -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                            app.locked -> Action("暂时无法读取登录信息，点此重试",Modifier.align(Alignment.Center)){app.restore()}
                            app.userId==0L -> Login(app)
                            else -> CompositionLocalProvider(LocalPanelApp provides app) { Root(app) }
                        }
                    }
                    if (BuildConfig.NATIVE_UPDATES_ENABLED) UpdateHost(app, this@MainActivity)
                    if (!app.installGuard.blocked) app.report?.let { details ->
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
    override fun onResume() {
        super.onResume()
        val app = (application as FitApplication).app
        app.tick()
        app.updates.resume(this)
    }
    override fun onPause() {
        (application as FitApplication).app.updates.pause(this)
        super.onPause()
    }
}

@Composable private fun Login(app:FitApp,model:LoginViewModel=viewModel()) {
    val state by model.state.collectAsStateWithLifecycle()
    LoginScreen(state,model::mode,model::name) { model.submit(app,it) }
}

internal const val AccessNotice = "本站统计页面访问与功能使用。管理员可查看完整 IP、登录和操作记录，访问明细和技术日志默认永久保存，可由管理员清理。"

@Composable private fun LoginField(
    label: String, value: String, hint: String, password: Boolean = false,
    enabled: Boolean, change: (String) -> Unit
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).background(LoginSurface, FormRound)
        .padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(label, Modifier.widthIn(min = 52.dp), size = 13, color = Muted)
        Spacer(Modifier.width(10.dp))
        BasicTextField(value, change, Modifier.weight(1f).semantics { contentDescription = label },
            enabled = enabled, singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
            cursorBrush = SolidColor(Accent), textStyle = LocalTextStyle.current.copy(color = Ink, fontSize = 15.sp),
            decorationBox = { input ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (value.isEmpty()) Text(hint, color = LoginHint, fontSize = 14.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    input()
                }
            })
    }
}

@Composable internal fun LoginScreen(state:LoginState,mode:(Boolean)->Unit,rename:(String)->Unit,submit:(String)->Unit) {
    val (register,name,waiting,error)=state
    var pass by remember(register) { mutableStateOf("") }
    val width = LocalConfiguration.current.screenWidthDp.dp
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())
        .padding(horizontal = 21.dp).padding(top = (width * .305f).coerceAtMost(122.dp), bottom = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(33.dp)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("fit-app",fontFamily=Digits,fontSize=41.sp,lineHeight=46.sp,fontWeight=FontWeight.ExtraBold,color=Ink)
            Label("把每一次训练记下来",size=15,color=Muted)
        }
        Column(Modifier.widthIn(max = 470.dp).fillMaxWidth().glassFrame()
            .padding(start = 19.dp, top = 17.dp, end = 19.dp, bottom = 19.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Box(Modifier.fillMaxWidth().padding(bottom = 4.dp).background(Surface,CircleShape).padding(3.dp)) {
                MovingSelection(if (register) 1 else 0, 2) { anchor ->
                    listOf("登录","注册").forEachIndexed { i,title ->
                        val active = register == (i == 1)
                        Box(Modifier.weight(1f).then(anchor(i)).clip(CircleShape)
                            .fitSelectable(active, enabled = !waiting, role = Role.Tab) { mode(i == 1) }
                            .heightIn(min = 37.dp).padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                            Label(title, size = 13, bold = active)
                        }
                    }
                }
            }
            LoginField("用户名",name,"字母、数字或下划线，3–32 位",enabled=!waiting,change=rename)
            LoginField("密码",pass,"至少 6 位",password=true,enabled=!waiting) { pass=it.take(64) }
            Action(if(waiting)"请稍候…" else if(register)"注册" else "登录",
                Modifier.fillMaxWidth().padding(top=10.dp).heightIn(min=54.dp),!waiting) { submit(pass) }
            if (error.isNotBlank()) Label(error, color = Danger, size = 13)
            Text(AccessNotice, color=Muted, fontSize=15.sp, lineHeight=23.sp)
        }
    }
}

internal val mainTabs=listOf("home","log","stats","profile")

@Composable private fun Root(app:FitApp) {
    val holder=rememberSaveableStateHolder()
    val current=app.stack.last()
    // 底栏中钮只叠加一个选择面板，整页过渡仍指向来源页，避免移除并重建其数据和滚动状态。
    val parent = app.stack.getOrNull(app.stack.lastIndex - 1)
    val source = parent?.takeIf { current.route == "start" && it.route in mainTabs }
    val page = source ?: current
    BackHandler(app.stack.size>1 || current.route!="home") { app.back() }
    val activeIds=app.stack.map { it.instance }
    val retained=remember { mutableSetOf<Long>() }
    val focus = LocalFocusManager.current
    LaunchedEffect(current) {
        // 在退场页的输入框仍挂载时释放焦点，避免输入法在过渡结束后查询旧光标坐标。
        focus.clearFocus(force = true)
        retained.add(current.instance)
        delay(450)
        retained.filter { it !in activeIds && it>0 }.forEach { holder.removeState(it.toString()); retained.remove(it) }
    }
    Box(Modifier.fillMaxSize()) {
        NavigationPages(page, covered = source != null, retainHome = true, parent = parent, bar = { route, active ->
            Spacer(Modifier.fillMaxWidth().height(120.dp).background(BarScrim))
            BottomBar(app, route, Modifier.align(Alignment.BottomCenter), active)
        }) { d ->
            val primary=d.route in mainTabs
            val key=if(primary)d.route else d.instance.toString()
            Box(Modifier.fillMaxSize().padding(bottom=if(primary)108.dp else 0.dp)) {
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
        if (source != null) {
            holder.SaveableStateProvider(current.instance.toString()) {
                TrainingEntry(app, current.id)
            }
        }
        if(current.route=="home") AutoChanges(app)
        if(app.sheetHosts.isEmpty()) UploadPanel(app)
    }
}

// 正文按四个页面滑动，底栏按五列滑动。用列坐标保持换向时的当前位置，宽度变化时直接重新对齐。
@Composable
internal fun Modifier.bottomTabIndicator(current: String): Modifier {
    val index = mainTabs.indexOf(current)
    val target = if (index < 2) index.toFloat() else index + 1f
    val column = if (LocalMotionEnabled.current) animateFloatAsState(
        targetValue = target,
        animationSpec = tween(FitMotion.Tab, easing = TabEase),
        label = "底栏选中胶囊"
    ) else null
    return drawBehind {
        val slot = size.width / 5
        val center = slot * ((column?.value ?: target) + .5f)
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - center else center
        val width = minOf(58.dp.toPx(), slot)
        val height = 50.dp.toPx()
        drawRoundRect(Tint, Offset(x - width / 2, (size.height - height) / 2),
            Size(width, height), CornerRadius(minOf(width, height) / 2))
    }
}

@Composable
internal fun BottomTabRow(current: String, modifier: Modifier, onSelect: (String) -> Unit) {
    val labels = listOf("首页", "日志", "统计", "我的")
    val icons = listOf(Glyph.Home, Glyph.Log, Glyph.Stats, Glyph.Person)
    Row(modifier.bottomTabIndicator(current), verticalAlignment = Alignment.CenterVertically) {
        mainTabs.forEachIndexed { i, key ->
            if (i == 2) Spacer(Modifier.weight(1f))
            BottomTab(labels[i], icons[i], current == key, Modifier.weight(1f)) { onSelect(key) }
        }
    }
}

@Composable
private fun BottomTab(label: String, icon: Glyph, selected: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val color = if (selected) Ink else Muted
    // 点击区占满整列。按压时只收缩图标和文字，选中底色留在原位。
    Box(
        modifier.fillMaxHeight().selectable(
            selected = selected, role = Role.Tab, interactionSource = source, indication = null,
            onClick = { if (!selected) onSelect() }
        ),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.size(58.dp, 50.dp).pressFeedback(source, shrink = true),
            Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
            Alignment.CenterHorizontally
        ) {
            FitIcon(icon, color, Modifier.size(22.dp), selected)
            Label(label, size = 11, color = color, bold = selected)
        }
    }
}

@Composable private fun BottomBar(app:FitApp,current:String,modifier:Modifier,interactive:Boolean) {
    val active=app.pref("activeWorkout")=="1"
    var ask by remember(active, current, app.epoch) { mutableStateOf(false) }
    if (ask && interactive) WorkoutQuickActions(app) { ask = false }
    val fx=app.pref("resumeFx","meteor")
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val animate = active && fx != "off" && interactive && !ask && LocalMotionEnabled.current &&
        lifecycle.isAtLeast(Lifecycle.State.RESUMED) && LocalWindowInfo.current.isWindowFocused
    Box(modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=14.dp).height(96.dp)) {
        BottomTabRow(current, Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(62.dp)
            .glassFrame(TabShape, TabFrost, floating = true).padding(horizontal = 6.dp)) {
            if (interactive && app.stack.lastOrNull()?.route.orEmpty() in mainTabs) app.tab(it)
        }
        val glow = fx == "glow"
        val press = remember { MutableInteractionSource() }
        val angle = if (animate) rememberInfiniteTransition(label="训练")
            .animateFloat(0f, 360f, infiniteRepeatable(tween(if (glow) 4000 else 5000, easing=LinearEasing)),
                label="光轨") else null
        Box(Modifier.align(Alignment.TopCenter).size(68.dp).drawWithCache {
            val clear = Comet.copy(alpha = 0f)
            val orbit = if (glow) Brush.sweepGradient(
                0f to clear, .12f to Comet, .32f to clear, .5f to clear,
                .62f to Comet, .82f to clear, 1f to clear
            ) else Brush.sweepGradient(0f to clear, .7f to clear, 1f to Comet)
            val radius = size.minDimension / 2 - 1.25.dp.toPx()
            val ring = androidx.compose.ui.graphics.drawscope.Stroke(2.5.dp.toPx())
            val halo = androidx.compose.ui.graphics.drawscope.Stroke(5.dp.toPx())
            val head = Offset(size.width / 2 + radius, size.height / 2)
            val light = Brush.radialGradient(listOf(Accent.copy(alpha = .65f), clear), head, 7.dp.toPx())
            onDrawBehind {
                if (angle != null) rotate(angle.value - 90f) {
                    drawCircle(Accent.copy(alpha = .14f), radius, style = ring)
                    if (glow) drawCircle(orbit, radius, alpha = .22f, style = halo)
                    drawCircle(orbit, radius, alpha = if (glow) .78f else 1f, style = ring)
                    if (!glow) {
                        drawCircle(light, 7.dp.toPx(), head)
                        drawCircle(Comet, 2.5.dp.toPx(), head)
                    }
                }
            }
        }.padding(4.dp).pressFeedback(press, shrink = true).actionShadow()
            .clip(CircleShape).background(Ember).semantics { contentDescription=if(active)"继续训练" else "开始训练" }
            .combinedClickable(
                interactionSource = press, indication = null,
                onLongClick = {
                    if (interactive && app.stack.lastOrNull()?.route == current) {
                        if (active) ask = true else app.go("start")
                    }
                },
                onClick = {
                    if (interactive && app.stack.lastOrNull()?.route == current) app.go(if (active) "session" else "start")
                }
            ),
            contentAlignment=Alignment.Center) {
            FitIcon(if(active) Glyph.Play else Glyph.Barbell,Surface,Modifier.size(28.dp))
        }
    }
}
