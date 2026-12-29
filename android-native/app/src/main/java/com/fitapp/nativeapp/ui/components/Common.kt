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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.saveable.Saver

import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.pullrefresh.*
import androidx.compose.ui.text.input.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import kotlinx.coroutines.delay

@Composable fun Label(text:String,modifier:Modifier=Modifier,size:Int=15,color:Color=Ink,bold:Boolean=false) =
    Text(text, modifier, color, style = FitType.body, fontSize = size.sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal, lineHeight = (size * 1.36f).sp)

@Composable fun Num(text: String, modifier: Modifier = Modifier, size: Int = 15, color: Color = Ink) =
    Text(text, modifier, color, style = FitType.number, fontSize = size.sp, lineHeight = (size * 1.36f).sp)

@Composable internal fun DisplayNum(text: String, modifier: Modifier = Modifier, size: Int = 22, color: Color = Ink) =
    Text(text, modifier, color, style = FitType.metric, fontSize = size.sp, lineHeight = (size * 1.19f).sp)

@Composable fun Line(modifier:Modifier=Modifier,content:@Composable RowScope.()->Unit) =
    Row(modifier,Arrangement.spacedBy(8.dp),Alignment.CenterVertically,content)

fun Modifier.glassFrame(shape:Shape=FitRound,tint:Color=Frost,floating:Boolean=tint==FloatFrost) =
    glassShadow(shape, floating = floating)
        .drawWithCache {
            val edge = shape.createOutline(size, layoutDirection, this)
            val outline = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx())
            val glint = Brush.verticalGradient(
                listOf(Surface.copy(alpha = .95f), FrostEdge), endY = 2.dp.toPx()
            )
            onDrawWithContent {
                drawOutline(edge, FrostShadow.copy(alpha = .06f), style = outline)
                drawContent()
                drawOutline(edge, glint, style = outline)
            }
        }
        .clip(shape)
        .then(if (shape == FitRound && tint == Frost) Modifier.skyBehindGlass() else Modifier)
        .background(tint)

@Composable fun Glass(
    modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, verticalInset: Dp = 16.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(modifier.fillMaxWidth().glassFrame()
        .then(if(onClick==null) Modifier else Modifier.clickable(onClick=onClick))
        .padding(horizontal=CardInset,vertical=verticalInset),Arrangement.spacedBy(8.dp),content=content)
}

@Composable internal fun EmptyCard(title: String, hint: String) {
    Glass {
        Column(Modifier.fillMaxWidth().padding(vertical = 13.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Label(title, bold = true)
            Label(hint, size = 13, color = Muted)
        }
    }
}

@Composable internal fun Modifier.pressFeedback(
    source: MutableInteractionSource, shrink: Boolean
): Modifier {
    val pressed by source.collectIsPressedAsState()
    val fraction = animateFloatAsState(if (pressed) 1f else 0f,
        animationSpec = if (pressed) snap() else tween(150, easing = TabEase), label = "按压")
    return graphicsLayer {
        if (shrink) {
            scaleX = 1f - .04f * fraction.value
            scaleY = scaleX
        } else alpha = 1f - .3f * fraction.value
    }
}

@Composable fun Action(text:String,modifier:Modifier=Modifier,enabled:Boolean=true,onClick:()->Unit) =
    Action(text, modifier, enabled, 15, FontWeight.Bold, onClick)

@Composable internal fun Action(
    text: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    labelSize: Int, labelWeight: FontWeight, onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.pressFeedback(source, shrink = true).defaultMinSize(minHeight=ButtonHeight).alpha(if(enabled)1f else .48f)
        .actionShadow()
        .background(Ember,CircleShape).clip(CircleShape)
        .clickable(source, indication=null, enabled=enabled, role=androidx.compose.ui.semantics.Role.Button, onClick=onClick)
        .padding(horizontal=18.dp,vertical=10.dp),contentAlignment=Alignment.Center) {
        Text(text, color = Surface, style = FitType.body, fontSize = labelSize.sp,
            lineHeight = (labelSize * 1.36f).sp, fontWeight = labelWeight)
    }
}
/** Floating journal action. Keep the entire circle clickable and named while the label retracts. */
@Composable
internal fun FitFloatingAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false
) {
    val source = remember { MutableInteractionSource() }
    Row(
        modifier.pressFeedback(source, shrink = true)
            .heightIn(min = 52.dp)
            .shadow(9.dp, CircleShape, clip = false, ambientColor = Deep, spotColor = Deep)
            .background(Ember, CircleShape)
            .clip(CircleShape)
            .clickable(source, indication = null, role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, if (expanded) null else label, Modifier.size(24.dp), tint = Surface)
        AnimatedVisibility(
            visible = expanded,
            enter = expandHorizontally(tween(200, easing = TabEase), expandFrom = Alignment.Start) + fadeIn(),
            exit = shrinkHorizontally(tween(170, easing = TabEase), shrinkTowards = Alignment.Start) + fadeOut()
        ) {
            Label(label, Modifier.padding(start = 7.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
                color = Surface, bold = true)
        }
    }
}

/** Keep a 48 dp touch target even when the visible pill is smaller. */
@Composable
internal fun CompactAction(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val source = remember { MutableInteractionSource() }
    Box(
        modifier.heightIn(min = 48.dp).pressFeedback(source, shrink = true)
            .clickable(source, indication = null, enabled = enabled,
                role = androidx.compose.ui.semantics.Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(
            Modifier.alpha(if (enabled) 1f else .62f).actionShadow()
                .background(Ember, CircleShape).border(1.dp, Surface.copy(alpha = .24f), CircleShape)
                .padding(horizontal = if (icon == null) 16.dp else 14.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = Surface)
            Label(text, size = 14, color = Surface, bold = true)
        }
    }
}

@Composable fun Chip(text:String,selected:Boolean=false,modifier:Modifier=Modifier,onClick:()->Unit) {
    val source = remember { MutableInteractionSource() }
    Box(modifier.pressFeedback(source, shrink = false).clip(CircleShape).background(if(selected) Wash else Tint)
        .semantics { this.selected = selected }
        .clickable(source, indication=null, role=androidx.compose.ui.semantics.Role.Button, onClick=onClick)
        .padding(horizontal=12.dp,vertical=8.dp),contentAlignment=Alignment.Center) {
        Label(text,size=13,color=if(selected) Deep else Ink,bold=selected)
    }
}
@Composable internal fun compactForm() =
    LocalConfiguration.current.screenWidthDp < 360 || LocalDensity.current.fontScale > 1.15f

/** Toggle just the loaded page or eligible filter, leaving other selections intact. */
internal fun Set<Long>.toggleScope(scope: Set<Long>): Set<Long> =
    if (containsAll(scope)) this - scope else this + scope

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Modifier.librarySearchFocus(): Modifier {
    val focusManager = LocalFocusManager.current
    // 搜索框可能在窗口已获得焦点后才挂载，先读取实际值，再跟踪窗口切换。
    val view = LocalView.current
    var windowFocused by remember(view) { mutableStateOf(view.hasWindowFocus()) }
    DisposableEffect(view) {
        val observer = view.viewTreeObserver
        val listener = android.view.ViewTreeObserver.OnWindowFocusChangeListener { windowFocused = it }
        observer.addOnWindowFocusChangeListener(listener)
        windowFocused = view.hasWindowFocus()
        onDispose {
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
        }
    }
    val imeVisible = WindowInsets.isImeVisible
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var focused by remember { mutableStateOf(false) }
    val state by lifecycle.currentStateAsState()
    val active = focused && windowFocused && state.isAtLeast(Lifecycle.State.RESUMED)
    // 只在本次编辑已弹出键盘后处理收起。窗口切换和硬件键盘都不应抢走焦点。
    var sawIme by remember(active) { mutableStateOf(false) }
    LaunchedEffect(active, imeVisible) {
        if (!active) return@LaunchedEffect
        if (imeVisible) {
            sawIme = true
        } else if (sawIme && focused && view.hasWindowFocus() &&
            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            sawIme = false
            focusManager.clearFocus()
        }
    }
    return onFocusChanged { focused = it.isFocused }
}

@Composable
internal fun LibrarySearch(query: String, hint: String, change: (String) -> Unit) =
    LibrarySearch(query, hint, softHint = false, change = change)

@Composable
internal fun LibrarySearch(query: String, hint: String, softHint: Boolean, iconGap: Dp = 8.dp, change: (String) -> Unit) {
    val hintColor = if (softHint) LoginHint else Muted
    BasicTextField(query, change, Modifier.fillMaxWidth()
        .librarySearchFocus()
        .glassFrame(CircleShape)
        .padding(horizontal = 16.dp).heightIn(min = 46.dp), singleLine = true,
        textStyle = TextStyle(color = Ink, fontSize = 14.sp), cursorBrush = SolidColor(Accent),
        decorationBox = { input ->
            Row(horizontalArrangement = Arrangement.spacedBy(iconGap), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Search, null, Modifier.size(18.dp), tint = hintColor)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Label(hint, size = if (softHint) 15 else 14, color = hintColor)
                    input()
                }
                if (query.isNotEmpty()) Chip("清空") { change("") }
            }
        })
}

@Composable fun Field(value:String,onChange:(String)->Unit,hint:String="",modifier:Modifier=Modifier,
                      numeric:Boolean=false,singleLine:Boolean=true,password:Boolean=false, enabled:Boolean=true, bold:Boolean=false) {
    val font=if(numeric) Digits else FontFamily.Default
    val inset=if (numeric && compactForm()) 7.dp else 14.dp
    BasicTextField(value,onChange,modifier.defaultMinSize(minHeight=46.dp)
        .background(Surface,FormRound).padding(horizontal=inset,vertical=12.dp),
        enabled=enabled, singleLine=singleLine, cursorBrush=SolidColor(Accent),
        visualTransformation=if(password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions=KeyboardOptions(keyboardType=when {password->KeyboardType.Password;numeric->KeyboardType.Decimal;else->KeyboardType.Text}),
        textStyle=LocalTextStyle.current.copy(color=Ink,fontSize=16.sp,fontFamily=font,fontWeight=if(numeric || bold) FontWeight.Bold else FontWeight.Normal),
        decorationBox={ inner -> Box(contentAlignment=Alignment.CenterStart) {
            if(value.isEmpty()) Text(hint, fontSize=14.sp, color=Muted,
                maxLines=if(singleLine) 1 else Int.MAX_VALUE,
                overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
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
    PageBottom { Action(text, Modifier.fillMaxWidth(), enabled, onClick) }
}

@Composable
internal fun PageBottom(content: @Composable () -> Unit) {
    val footer = LocalPageFooter.current
    if (footer == null) {
        content()
        return
    }
    val current by rememberUpdatedState(content)
    DisposableEffect(footer) {
        val render: @Composable () -> Unit = { current() }
        footer.content = render
        onDispose { if (footer.content === render) footer.content = null }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelectionControls(
    count: Int, all: Boolean, toggle: () -> Unit, cancel: () -> Unit,
    actions: @Composable () -> Unit
) {
    FlowRow(Modifier.fillMaxWidth().glassFrame(FitRound, FloatFrost).padding(8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Label("已选 $count 项", Modifier.padding(vertical = 8.dp), size = 13, bold = true)
        Chip(if (all) "取消全选" else "全选", onClick = toggle)
        actions()
        Chip("取消", onClick = cancel)
    }
}

// Keep the title readable when date selectors or larger fonts need a second line.
@Composable internal fun PageHeader(
    title: String, back: Boolean, onBack: () -> Unit, bottomGap: Dp = 10.dp,
    titleWeight: FontWeight = FontWeight.Bold, insetBack: Boolean = false,
    actions: @Composable RowScope.() -> Unit
) {
    Layout(
        modifier = Modifier.fillMaxWidth().padding(
            start = if (back) 9.dp else 25.dp, end = PageGutter,
            top = if (back) 16.dp else 27.dp, bottom = bottomGap
        ),
        content = {
            Box {
                if (back) IconButton(onClick = onBack) {
                    Icon(Icons.Rounded.ChevronLeft, "返回",
                        modifier = if (insetBack) Modifier.offset(x = 4.dp).size(27.dp) else Modifier, tint = Ink)
                }
            }
            Text(title, color = Ink, fontSize = if (back && title.length >= 10) 21.sp else 31.sp,
                fontWeight = titleWeight, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            Line(content = actions)
        }
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val gap = 8.dp.roundToPx()
        val nav = children[0].measure(loose)
        val start = if (back) nav.width + gap else 0
        val heading = children[1].measure(loose.copy(maxWidth = (loose.maxWidth - start).coerceAtLeast(0)))
        val tools = children[2].measure(loose)
        val stack = tools.width > 0 && start + heading.width + gap + tools.width > loose.maxWidth
        val top = maxOf(nav.height, heading.height, if (stack) 0 else tools.height)
        layout(loose.maxWidth, top + if (stack) gap + tools.height else 0) {
            nav.placeRelative(0, (top - nav.height) / 2)
            heading.placeRelative(start, (top - heading.height) / 2)
            tools.placeRelative(loose.maxWidth - tools.width, if (stack) top + gap else (top - tools.height) / 2)
        }
    }
}

// A loading placeholder can clamp a restored ScrollState to zero before the list arrives.
private class ListPosition(val target: Int = 0) {
    val scroll = ScrollState(0)
    var loading by mutableIntStateOf(0)
    var restoring = target > 0

    companion object {
        val saver = Saver<ListPosition, Int>(
            save = { if (it.restoring && it.scroll.value == 0) it.target else it.scroll.value },
            restore = { ListPosition(it) }
        )
    }
}

private val LocalListPosition = staticCompositionLocalOf<ListPosition?> { null }

@Composable
internal fun currentListScroll(): ScrollState? = LocalListPosition.current?.scroll

@Composable internal fun LoadingListSection() {
    val position = LocalListPosition.current ?: return
    DisposableEffect(position) {
        position.loading++
        onDispose { position.loading-- }
    }
}

@Composable
internal fun LoadMoreAtBottom(onLoad: () -> Unit) {
    val scroll = LocalListPosition.current?.scroll
    val threshold = with(LocalDensity.current) { 56.dp.roundToPx() }
    val reached by remember(scroll, threshold) {
        derivedStateOf { scroll != null && scroll.value > 0 && scroll.maxValue - scroll.value <= threshold }
    }
    if (reached) LaunchedEffect(Unit) { onLoad() }
    Chip("加载更多", modifier = Modifier.fillMaxWidth(), onClick = onLoad)
}

@Composable internal fun RestorableList(content: @Composable (ScrollState) -> Unit) {
    val position = rememberSaveable(saver = ListPosition.saver) { ListPosition() }
    val scroll = position.scroll
    CompositionLocalProvider(LocalListPosition provides position) { content(scroll) }
    LaunchedEffect(position) {
        if (!position.restoring) return@LaunchedEffect
        snapshotFlow { position.loading == 0 || scroll.value != 0 || scroll.isScrollInProgress }.first { it }
        // Measure the final content, even when a deletion made it shorter than before.
        withFrameNanos { }
        position.restoring = false
        if (scroll.value == 0 && !scroll.isScrollInProgress) scroll.scrollTo(position.target)
    }
}

// Root reserves 108 dp for controls. The last 36 dp of the 120 dp scrim are opaque.
// Let rows paint into the fading strip, while keeping the same hit area and scroll range.
private val TabFade = 72.dp
private object TabViewport : Shape {
    override fun createOutline(
        size: androidx.compose.ui.geometry.Size,
        layoutDirection: androidx.compose.ui.unit.LayoutDirection,
        density: androidx.compose.ui.unit.Density
    ): Outline = Outline.Rectangle(
        androidx.compose.ui.geometry.Rect(0f, 0f, size.width, size.height + with(density) { TabFade.toPx() })
    )
}

internal fun Modifier.tabScroll(scroll: ScrollState): Modifier {
    // Clip the semantic viewport at the last actionable row. The custom outline
    // extends only painting into the scrim, keeping focused controls above it.
    return clip(TabViewport).layout { measurable, constraints ->
        val extra = TabFade.roundToPx()
        val child = measurable.measure(constraints.offset(vertical = extra))
        layout(child.width, child.height - extra) { child.placeRelative(0, 0) }
    }.verticalScroll(scroll).padding(bottom = TabFade)
}

@Composable fun Page(app:FitApp,title:String,back:Boolean=true,actions:@Composable RowScope.()->Unit={},
                     onBack:()->Unit=app::back,footer:(@Composable ()->Unit)?=null,
                     dock:(@Composable ()->Unit)?=null,showHeader:Boolean=true,headerGap:Dp=10.dp,restoreList:Boolean=false,
                     contentBottom:Dp=36.dp, tabPage:Boolean=false, titleWeight:FontWeight=FontWeight.Bold,
                     insetBack:Boolean=false, content:@Composable ColumnScope.()->Unit) {
    val slot = remember { PageFooter() }
    Column(Modifier.fillMaxSize()) {
        if (showHeader) PageHeader(title, back, onBack, headerGap, titleWeight, insetBack, actions)
        dock?.invoke()
        CompositionLocalProvider(LocalPageFooter provides if (footer == null) slot else null) {
            Box(Modifier.weight(1f)) { Refreshable(app) {
                @Composable fun body(scroll: ScrollState) {
                    val viewport = Modifier.fillMaxSize()
                    Column((if (tabPage) viewport.tabScroll(scroll) else viewport.verticalScroll(scroll))
                        .padding(start=PageGutter,end=PageGutter,bottom=contentBottom,top=4.dp),
                        verticalArrangement=Arrangement.spacedBy(14.dp),content=content)
                }
                if (restoreList) RestorableList { body(it) } else body(rememberScrollState())
            } }
        }
        val bottom = footer ?: slot.content
        if (bottom != null) Box(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=14.dp)
            .heightIn(min=ButtonHeight), propagateMinConstraints=true) { bottom() }
    }
}

@Composable internal fun HeaderSegments(labels: List<String>, selected: Int, change: (Int) -> Unit) {
    Box(Modifier.heightIn(min = 60.dp), contentAlignment = Alignment.Center) {
        Segments(labels, selected, contrastSelection = true, slim = true, change = change)
    }
}

@Composable internal fun Segments(labels:List<String>,selected:Int,modifier:Modifier=Modifier,
                                  ripple:Boolean=true,contrastSelection:Boolean=false,
                                  slim: Boolean = false, change:(Int)->Unit) {
    val frame = if (slim) Modifier.padding(vertical = 5.dp)
        .shadow(3.dp, CircleShape, ambientColor = FrostShadow, spotColor = FrostShadow)
        .background(FloatFrost, CircleShape)
    else Modifier.glassFrame(CircleShape)
    Row(modifier.then(frame).padding(4.dp)) {
        labels.forEachIndexed { index,label ->
            val active=selected==index
            val item=if(modifier==Modifier) Modifier else Modifier.weight(1f)
            Box(item.clip(CircleShape).background(if(active) Tint else Color.Transparent)
                .semantics { this.selected = active }
                .then(if (ripple) Modifier.clickable { change(index) }
                    else Modifier.clickable(remember { MutableInteractionSource() }, indication = null,
                        role = androidx.compose.ui.semantics.Role.Tab) { change(index) })
                .padding(vertical = if (slim) 5.dp else 8.dp,
                    horizontal = if (contrastSelection && labels.size == 2) 16.dp else 12.dp),
                contentAlignment=Alignment.Center) {
                Label(label, size=13, bold=active, color=if (contrastSelection && !active) Muted else Ink)
            }
        }
    }
}

// M3 1.2.1 的 windowInsets 作用在遮罩外，Android 13+ 还会先为输入法缩短整扇弹窗。
// 只限制拖动面板（含手柄）的最大高度，让展开锚点按实际尺寸计算。短面板不加顶部空白。
internal fun Modifier.limitSheetHeight(safe: WindowInsets, topClearance: Dp = 0.dp) = layout { measurable, constraints ->
    val height = if (constraints.hasBoundedHeight) {
        val available = (constraints.maxHeight - safe.getTop(this)).coerceAtLeast(0)
        // Leave the viewer controls visible, without consuming most of a short landscape window.
        val reserved = topClearance.roundToPx().coerceIn(0, available / 3)
        (available - reserved).coerceAtLeast(constraints.minHeight)
    } else constraints.maxHeight
    val panel = measurable.measure(constraints.copy(maxHeight = height))
    layout(panel.width, panel.height) { panel.placeRelative(0, 0) }
}

@Composable fun Sheet(
    title: String, onDismiss: () -> Unit, footer: (@Composable () -> Unit)? = null,
    header: (@Composable RowScope.() -> Unit)? = null, compactClose: Boolean = false,
    topClearance: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(onDismissRequest=onDismiss,sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        modifier = Modifier.limitSheetHeight(WindowInsets.safeDrawing, topClearance),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
        shape=RoundedCornerShape(topStart=28.dp,topEnd=28.dp),containerColor=CanvasBottom,scrimColor=Ink.copy(alpha=.32f),
        dragHandle = {
            Box(Modifier.padding(vertical = 9.dp).size(38.dp, 4.dp)
                .background(if (compactClose) SheetGrip else Tint, CircleShape))
        }) {
        SheetUploads()
        val limit = LocalConfiguration.current.screenHeightDp.dp * when {
            header != null -> .845f
            footer != null -> .78f
            else -> .93f
        }
        Column(Modifier.fillMaxWidth().heightIn(max=limit).navigationBarsPadding().imePadding()
            .padding(horizontal=PageGutter)) {
            Line(Modifier.fillMaxWidth()) {
                if (header == null) Label(title, Modifier.weight(1f), 20, bold = true) else header()
                if (compactClose) {
                    // Keep the full tap area inside the sheet. Only the visible disc follows the title line.
                    Box(Modifier.size(48.dp).align(if (header == null) Alignment.CenterVertically else Alignment.Top)
                        .fitClick(press = PressStyle.Scale, role = androidx.compose.ui.semantics.Role.Button,
                            onClick = onDismiss),
                        contentAlignment = if (header == null) Alignment.CenterEnd else Alignment.TopEnd) {
                        Box(Modifier.size(30.dp).background(Tint, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Close, "关闭", Modifier.size(18.dp), tint = Muted)
                        }
                    }
                } else IconButton(onClick = onDismiss) {
                    Box(Modifier.size(34.dp).background(Tint, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, "关闭", Modifier.size(19.dp), tint = Ink)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().weight(1f, fill=false).verticalScroll(rememberScrollState())
                .padding(bottom=if(footer==null) 24.dp else 12.dp), Arrangement.spacedBy(12.dp)) {
                CompositionLocalProvider(LocalPageFooter provides null) { content() }
            }
            footer?.invoke()
        }
    }
}

@Composable fun Confirm(
    title: String, message: String, onDismiss: () -> Unit,
    confirmText: String = "确认", destructive: Boolean = false, dismissText: String = "取消",
    onDismissAction: () -> Unit = onDismiss, emphasizeDismiss: Boolean = false,
    onConfirm: () -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(.32f) }
        Column(Modifier.padding(horizontal = 29.dp, vertical = 16.dp).widthIn(max = 420.dp)
            .fillMaxWidth().background(CanvasBottom, FitRound).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 18.sp,
                    lineHeight = 25.sp, textAlign = TextAlign.Center)
                Text(message, color = Muted, fontSize = 15.sp, lineHeight = 23.sp,
                    textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(10.dp))
            Line(Modifier.fillMaxWidth()) {
                val button = Modifier.weight(1f).heightIn(min = 48.dp).border(1.dp, LineColor, CircleShape)
                TextButton(onClick = onDismissAction, modifier = button) {
                    Text(dismissText, color = Ink, style = FitType.body,
                        fontWeight = if (emphasizeDismiss) FontWeight.SemiBold else FontWeight.Normal)
                }
                TextButton(onClick = onConfirm, modifier = button) {
                    Label(confirmText, color = if (destructive) Danger else Deep, bold = true)
                }
            }
        }
    }
}
