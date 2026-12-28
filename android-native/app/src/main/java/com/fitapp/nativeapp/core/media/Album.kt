package com.fitapp.nativeapp

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.material.ExperimentalMaterialApi
import androidx.compose.material.pullrefresh.PullRefreshIndicator
import androidx.compose.material.pullrefresh.pullRefresh
import androidx.compose.material.pullrefresh.rememberPullRefreshState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import coil.compose.AsyncImage
import kotlinx.coroutines.*
import java.io.File
import kotlin.math.abs

internal data class AlbumRow(
    val kind: String, val id: Long, val date: String = "", val meal: String = "", val motion: Boolean = false
) {
    init { require(kind == "diary" || kind == "diet"); require(id > 0) }
    val path get() = "/$kind/photos/$id"
    val title get() = listOf(date, if (kind == "diary") "日记" else mealNames[meal].orEmpty()).filter(String::isNotEmpty).joinToString(" · ")
}

internal fun albumPage(kind: String, entries: Arr): List<AlbumRow> = entries.objects().map {
    AlbumRow(kind, it.getLong("id"), if (kind == "diet") it.str("logDate") else it.str("createdAt").take(10),
        it.str("meal"), it.optBoolean("motion"))
}

internal fun albumGroupLabel(date: String, year: Int): String {
    val day = runCatching { java.time.LocalDate.parse(date) }.getOrNull()
        ?: return date.ifBlank { "日期未知" }
    val prefix = if (day.year == year) "" else "${day.year}年"
    return "$prefix${day.monthValue}月${day.dayOfMonth}日 周${WEEKDAYS[day.dayOfWeek.value - 1]}"
}

internal fun motionDurationLabel(durationUs: Long): String {
    val seconds = java.math.BigDecimal.valueOf(durationUs, 6)
        .setScale(2, java.math.RoundingMode.HALF_UP).toPlainString()
    return "$seconds 秒（${durationUs / 1000} 毫秒）"
}

private const val PAGE = 60

@Composable
fun Album(app: FitApp, d: Destination) {
    val epoch = remember { app.epoch }
    if (epoch != app.epoch || app.stack.lastOrNull() != d) return
    if (d.route == "photo") {
        if (d.id <= 0 || d.arg !in listOf("diet", "diary")) {
            Page(app, "图片") { Label("图片引用已失效", color = Muted) }
            return
        }
        AlbumViewer(app, AlbumRow(d.arg, d.id), 0, 1, {}, app::back, app::back)
        return
    }

    var kind by rememberSaveable { mutableStateOf(if (d.arg == "diary") "diary" else "diet") }
    key(kind) {
        var rows by remember { mutableStateOf(emptyList<AlbumRow>()) }
        var selected by remember { mutableStateOf<AlbumRow?>(null) }
        var loading by remember { mutableStateOf(true) }
        var finished by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf(false) }
        var reload by remember { mutableIntStateOf(0) }
        var offset by remember { mutableIntStateOf(0) }
        val grid = rememberLazyListState()
        val pageScope = rememberCoroutineScope()

        LaunchedEffect(offset, reload) {
            loading = true
            failure = false
            try {
                val entries = albumPage(kind, app.get("/$kind/photos?offset=$offset&limit=$PAGE") as Arr)
                ensureActive()
                val old = if (offset == 0) emptyList() else rows
                rows = (old + entries).distinctBy { it.id }
                finished = entries.size < PAGE || rows.size == old.size
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure = true
            } finally { loading = false }
        }
        fun more() {
            if (!loading && !finished && !failure) {
                loading = true
                offset = rows.size
                reload++
            }
        }
        val row = selected
        if (row == null) {
            Column(Modifier.fillMaxSize()) {
                PageHeader("照片", true, app::back, bottomGap = 5.dp) {
                    HeaderSegments(listOf("餐照", "日记"), if (kind == "diet") 0 else 1) {
                        kind = if (it == 0) "diet" else "diary"
                    }
                }
                AlbumGrid(grid, loading, refreshing = loading && offset == 0 && reload > 0, refresh = {
                    pageScope.launch {
                        // 下拉已在顶部，避免再与刚结束的拖动争用滚动状态。
                        if (grid.firstVisibleItemIndex != 0 || grid.firstVisibleItemScrollOffset != 0)
                            grid.scrollToItem(0)
                        offset = 0
                        reload++
                    }
                }) {
                    rows.groupBy { it.date }.forEach { (date, entries) ->
                        item(key = "date-$date") {
                            val caption = albumGroupLabel(date, app.day.year)
                            Label(caption, Modifier.fillMaxWidth().padding(top = if (date == rows.first().date) 0.dp else 14.dp)
                                .background(Frost, FitRound.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)))
                                .padding(start = 18.dp, top = 13.dp, bottom = 11.dp), bold = true)
                        }
                        // Keep rows lazy even when a single day spans several pages.
                        val lines = entries.chunked(3)
                        itemsIndexed(lines, key = { _, line -> line.first().path }) { index, line ->
                            val last = index == lines.lastIndex
                            Row(Modifier.fillMaxWidth().then(if (last) Modifier.albumCardBottom() else Modifier.background(Frost))
                                .padding(start = 13.dp, end = 13.dp, bottom = if (last) 13.dp else 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                line.forEach { item ->
                                    key(item.path) {
                                        Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                            .background(Surface).clickable { selected = item }) {
                                            Photo(app, item.path + "/thumb", Modifier.fillMaxSize())
                                            if (item.motion) PhotoBadge("◎ 实况", Modifier.align(Alignment.TopStart))
                                            AlbumMealBadge(item.meal, Modifier.align(Alignment.BottomStart))
                                        }
                                    }
                                }
                                repeat(3 - line.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                    item {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            when {
                                loading -> Label("加载中…", color = Muted)
                                failure -> Chip("加载失败，点击重试") { reload++ }
                                rows.isEmpty() -> if (kind == "diet") {
                                    EmptyCard("还没有照片", "记录一餐时拍一张，就会出现在这里。")
                                } else {
                                    EmptyCard("还没有日记图片", "写日记时插一张图，就会出现在这里。")
                                }
                                !finished -> LaunchedEffect(rows.size) { more() }
                                else -> AlbumPhotoCount(rows.size)
                            }
                        }
                    }
                }
            }
        } else {
            val index = rows.indexOf(row)
            LaunchedEffect(index) { if (index >= rows.size - 2) more() }
            BackHandler { selected = null }
            key(row.path) {
                AlbumViewer(app, row, index, rows.size, { delta ->
                    rows.getOrNull(index + delta)?.let { selected = it }
                }, { selected = null }, {
                    rows = rows.filterNot { it.id == row.id }
                    selected = rows.getOrNull(index) ?: rows.lastOrNull()
                })
            }
        }
    }
}

// 沿用相册自己的首屏请求，避免刷新照片时清掉其他页面的缓存。读屏也可直接刷新。
@OptIn(ExperimentalMaterialApi::class)
@Composable
internal fun AlbumGrid(
    grid: LazyListState, loading: Boolean, refreshing: Boolean, refresh: () -> Unit,
    content: LazyListScope.() -> Unit
) {
    val pull = rememberPullRefreshState(refreshing, { if (!loading) refresh() })
    Box(Modifier.fillMaxSize().pullRefresh(pull, enabled = !loading)) {
        LazyColumn(state = grid, modifier = Modifier.fillMaxSize().semantics {
            if (!loading) customActions = listOf(CustomAccessibilityAction("刷新照片") { refresh(); true })
        }, contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 30.dp),
            content = content)
        PullRefreshIndicator(refreshing, pull, Modifier.align(Alignment.TopCenter),
            backgroundColor = Surface, contentColor = Accent)
    }
}

// 日期与各缩略图行独立懒加载。只绘制末行的下沿，避免接缝叠出横线或阴影。
private val albumBottomShape = FitRound.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp))
internal fun Modifier.albumCardBottom() = drawWithContent {
    val bleed = 40.dp.toPx()
    clipRect(-bleed, 0f, size.width + bleed, size.height + bleed) { this@drawWithContent.drawContent() }
}.glassShadow(albumBottomShape, floating = false).background(Frost, albumBottomShape)
    .drawWithContent {
        drawContent()
        val edge = albumBottomShape.createOutline(size, layoutDirection, this)
        clipRect(top = 1.dp.toPx()) {
            drawOutline(edge, FrostEdge, style = Stroke(1.dp.toPx()))
        }
    }

@Composable
internal fun AlbumPhotoCount(count: Int) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Num("共 $count 张", size = 13, color = Muted)
    }
}

@Composable
internal fun AlbumMealBadge(meal: String, modifier: Modifier) {
    val label = mealNames[meal] ?: return
    val index = mealNames.keys.indexOf(meal)
    Label(label, modifier.padding(4.dp).background(MealTints[index], CircleShape)
        .padding(horizontal = 7.dp, vertical = 2.5.dp), size = 11, color = MealInks[index])
}

@Composable
internal fun PhotoBadge(text: String, modifier: Modifier) {
    Label(text, modifier.padding(6.dp).clip(RoundedCornerShape(7.dp))
        .background(Ink.copy(alpha = 0.72f)).padding(horizontal = 6.dp, vertical = 3.dp), size = 11, color = Surface)
}

private data class AlbumLocal(
    val file: File, val type: String, val width: Int, val height: Int, val tracks: AlbumTracks?,
    val motionError: Boolean
)

private fun readAlbumFile(file: File, hint: Boolean): AlbumLocal {
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, info)
    val result = runCatching { inspectMotion(file)?.let { albumTracks(file, it) } }
    return AlbumLocal(file, info.outMimeType.orEmpty(), info.outWidth, info.outHeight, result.getOrNull(),
        result.isFailure || (hint && result.getOrNull() == null))
}

@Composable
internal fun ViewerAction(
    text: String, icon: ImageVector? = null, enabled: Boolean = true, action: () -> Unit
) {
    Box(Modifier.defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
        .clip(CircleShape).background(ViewerControl)
        .clickable(enabled = enabled, role = Role.Button, onClick = action)
        .padding(horizontal = if (icon == null) 13.dp else 8.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        val ink = if (enabled) ViewerInk else ViewerInk.copy(alpha = .72f)
        when (icon) {
            null -> Label(text, color = ink, size = 13, bold = true)
            Icons.Rounded.Download -> AlbumDownloadIcon(text, ink)
            else -> Icon(icon, text, tint = ink)
        }
    }
}

@Composable
private fun AlbumDownloadIcon(label: String, ink: Color) {
    Canvas(Modifier.size(22.dp), contentDescription = label) {
        val u = size.minDimension / 24f
        val path = Path().apply {
            moveTo(12 * u, 4 * u)
            lineTo(12 * u, 15 * u)
            moveTo(7.5f * u, 10.5f * u)
            lineTo(12 * u, 15 * u)
            lineTo(16.5f * u, 10.5f * u)
            moveTo(5 * u, 15 * u)
            lineTo(5 * u, 20 * u)
            lineTo(19 * u, 20 * u)
            lineTo(19 * u, 15 * u)
        }
        drawPath(path, ink, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

@Composable
internal fun AlbumViewport(
    playback: Boolean,
    controls: @Composable ColumnScope.() -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    Box(Modifier.fillMaxSize().clip(RectangleShape).background(Viewer)) {
        content()
        // Media3 1.4 的进度条触控区高 48 dp，距底部 52 dp。留出整个触控区和 8 dp 间隔。
        val controlsInset = if (playback) 108.dp else 12.dp
        Column(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = controlsInset),
            horizontalAlignment = Alignment.CenterHorizontally, content = controls)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AlbumFooter(
    title: String,
    index: Int,
    size: Int,
    removing: Boolean,
    onMove: (Int) -> Unit,
    onDetails: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val hasPrev = index > 0
    val hasNext = index < size - 1
    val hasTitle = title.isNotBlank()
    val position = if (size > 1) "${index + 1} / $size" else ""
    val hasPosition = position.isNotEmpty()
    val hasInfo = hasTitle || hasPosition
    val deleteLabel = if (removing) "删除中…" else "删除"
    val labelLineHeight = (13 * 1.36f).sp
    val baseStyle = LocalTextStyle.current
    val labelStyle = baseStyle.merge(TextStyle(fontSize = 13.sp, lineHeight = labelLineHeight, fontWeight = FontWeight.Normal))
    val positionStyle = FitType.number.copy(fontSize = 13.sp, lineHeight = labelLineHeight)
    val actionStyle = baseStyle.merge(TextStyle(fontSize = 13.sp, lineHeight = labelLineHeight, fontWeight = FontWeight.Bold))
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val outerGap = 4.dp
    val positionGap = if (hasTitle && hasPosition) 10.dp else 0.dp
    val edgePadStart = if (hasPrev) 0.dp else 10.dp
    val edgePadEnd = if (hasNext) 0.dp else 10.dp

    fun measureWidth(text: String, style: TextStyle): Int =
        if (text.isEmpty()) 0 else textMeasurer.measure(text, style = style, maxLines = 1, softWrap = false).size.width

    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val singleRow = !constraints.hasBoundedWidth || with(density) {
            val minTapPx = 44.dp.roundToPx()
            val actionPadPx = 13.dp.roundToPx() * 2
            val detailsWidth = maxOf(minTapPx, measureWidth("详情", actionStyle) + actionPadPx)
            val deleteWidth = maxOf(minTapPx, measureWidth(deleteLabel, actionStyle) + actionPadPx)
            val pillWidth = if (!hasInfo) 0 else {
                val items = listOfNotNull(
                    if (hasPrev) minTapPx else null,
                    if (hasTitle) measureWidth(title, labelStyle) else null,
                    if (hasPosition) measureWidth(position, positionStyle) else null,
                    if (hasNext) minTapPx else null
                )
                edgePadStart.roundToPx() + edgePadEnd.roundToPx() + items.sum() + positionGap.roundToPx()
            }
            val outerCount = if (hasInfo) 3 else 2
            val totalWidth = pillWidth + detailsWidth + deleteWidth + (outerCount - 1) * outerGap.roundToPx()
            totalWidth <= constraints.maxWidth
        }

        if (singleRow) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(outerGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (hasInfo) {
                    Row(
                        Modifier
                            .heightIn(min = 44.dp)
                            .background(ViewerControl, CircleShape)
                            .padding(start = edgePadStart, end = edgePadEnd),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasPrev) ViewerAction("上一张", Icons.Rounded.ChevronLeft) { onMove(-1) }
                        if (hasTitle) Text(title, color = ViewerInk, style = labelStyle, maxLines = 1, softWrap = false)
                        if (hasTitle && hasPosition) Spacer(Modifier.width(positionGap))
                        if (hasPosition) Text(position, color = ViewerInk, style = positionStyle, maxLines = 1, softWrap = false)
                        if (hasNext) ViewerAction("下一张", Icons.Rounded.ChevronRight) { onMove(1) }
                    }
                }
                ViewerAction("详情", action = onDetails)
                ViewerAction(deleteLabel, enabled = !removing, action = onDelete)
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasInfo) {
                    Row(
                        Modifier
                            .background(ViewerControl, RoundedCornerShape(22.dp))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(positionGap, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (hasTitle) Text(title, Modifier.weight(1f, fill = false), color = ViewerInk,
                            style = labelStyle)
                        if (hasPosition) Text(position, color = ViewerInk, style = positionStyle)
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (hasPrev) ViewerAction("上一张", Icons.Rounded.ChevronLeft) { onMove(-1) }
                    ViewerAction("详情", action = onDetails)
                    ViewerAction(deleteLabel, enabled = !removing, action = onDelete)
                    if (hasNext) ViewerAction("下一张", Icons.Rounded.ChevronRight) { onMove(1) }
                }
            }
        }
    }
}

@Composable
internal fun AlbumViewer(
    app: FitApp, row: AlbumRow, index: Int, size: Int, move: (Int) -> Unit,
    close: () -> Unit, deleted: () -> Unit
) {
    val viewer = LocalViewerVisible.current
    DisposableEffect(viewer) {
        viewer?.value = true
        onDispose { viewer?.value = false }
    }
    val epoch = remember { app.epoch }
    var original by remember { mutableStateOf<AlbumLocal?>(null) }
    var playback by remember { mutableStateOf(false) }
    var muted by rememberSaveable { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    var failure by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf("") }
    var removing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(row.path, retry) {
        failure = false
        try {
            val file = app.picture(row.path)
            original = withContext(Dispatchers.IO) { readAlbumFile(file, row.motion) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failure = true }
    }
    val local = original
    val video = local?.tracks
    fun stop() { playback = false }
    BackHandler(playback) { stop() }
    AlbumViewport(playback, controls = {
        if (local?.motionError == true)
            Label("实况无法播放，仍可查看和保存封面所在的原件",
                Modifier.background(ViewerControl).padding(8.dp), size = 13, color = ViewerInk)
        AlbumFooter(
            title = row.title,
            index = index,
            size = size,
            removing = removing,
            onMove = { delta -> stop(); move(delta) },
            onDetails = { stop(); dialog = "details" },
            onDelete = { stop(); dialog = "delete" }
        )
    }) {
        when {
            playback && local != null && video != null ->
                AlbumPlayer(app, epoch, local.file, video.clip, muted, ::stop, { playback },
                    index > 0, index < size - 1, move)
            local != null -> Zoomable(app, local.file, move, close)
            failure -> {
                RemoteImage(app, row.path + "/thumb", Modifier.fillMaxSize(), fit = true)
                Box(Modifier.align(Alignment.Center)) {
                    ViewerAction("原件不可用，联网后重试") { retry++ }
                }
            }
            else -> Label("正在读取原件…", Modifier.align(Alignment.Center), color = ViewerInk)
        }
        Line(Modifier.align(Alignment.TopEnd).padding(12.dp)) {
            if (playback) ViewerAction(if (muted) "取消静音" else "静音",
                if (muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp) { muted = !muted }
            if (video != null) ViewerAction(if (playback) "停止" else "实况") { playback = !playback }
            if (local != null && local.type.isNotEmpty()) AlbumSave(app,
                AlbumExport(epoch, row.path, local.file, local.type, local.file.length()), ::stop)
            ViewerAction("关闭", Icons.Rounded.Close) { stop(); close() }
        }
    }
    if (dialog == "details") AlbumDetails(app, row, local) { dialog = "" }
    if (dialog == "delete") Confirm("删除这张照片？",
        "会移到回收站，30 天内可恢复。引用该图片的日记将无法显示图片，已保存的设备副本不受影响。", { dialog = "" }, "删除", true) {
        dialog = ""
        if (!removing) {
            removing = true
            app.run {
                try {
                    app.delete(row.path)
                    val directory = app.mediaDir
                    withContext(Dispatchers.IO) {
                        listOf(row.path, row.path + "/thumb").forEach { File(directory, fingerprint(it)).delete() }
                    }
                    if (scope.isActive && epoch == app.epoch) deleted()
                    app.toast("已移到回收站")
                } finally { removing = false }
            }
        }
    }
}

// Fit 留下的黑边不参与缩放平移范围。某个方向仍放得下整张图时，保持该方向居中。
internal fun photoPanLimit(width: Int, height: Int, image: Size, scale: Float): Offset {
    if (scale <= 1f || image.width <= 0f || image.height <= 0f) return Offset.Zero
    val fit = minOf(width / image.width, height / image.height)
    return Offset(
        (image.width * fit * scale - width).coerceAtLeast(0f) / 2f,
        (image.height * fit * scale - height).coerceAtLeast(0f) / 2f
    )
}

// 旧端以导航栏上方的整块窗口为中心。仅移动可用黑边，竖长照片不侵入状态栏。
internal fun photoCenterShift(width: Float, height: Float, image: Size, topInset: Float, scale: Float): Float {
    if (image.width <= 0f || image.height <= 0f) return 0f
    val fittedHeight = minOf(height, width * image.height / image.width)
    return -minOf(topInset, (height - fittedHeight * scale).coerceAtLeast(0f)) / 2f
}

@Composable
internal fun Zoomable(app: FitApp, file: File, move: (Int) -> Unit, close: () -> Unit) {
    val status = WindowInsets.statusBars
    val inViewer = LocalViewerVisible.current != null
    var imageSize by remember(file) { mutableStateOf(Size.Zero) }
    var scale by remember(file) { mutableFloatStateOf(1f) }
    var offset by remember(file) { mutableStateOf(Offset.Zero) }
    var drag by remember(file) { mutableFloatStateOf(0f) }
    val displacement by animateFloatAsState(drag, label = "照片位移")
    val navigate by rememberUpdatedState(move)
    val dismiss by rememberUpdatedState(close)
    var invalid by remember(file) { mutableStateOf(false) }
    if (invalid) {
        Label("图片无法解码，可尝试保存原件", color = Surface)
        return
    }
    AsyncImage(model = file, contentDescription = "照片", imageLoader = app.images, contentScale = ContentScale.Fit,
        onSuccess = { state ->
            val drawable = state.result.drawable
            imageSize = Size(drawable.intrinsicWidth.toFloat(), drawable.intrinsicHeight.toFloat())
        },
        onError = { invalid = true }, modifier = Modifier.fillMaxSize()
            .pointerInput(file) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale == 1f) 2.5f else 1f
                    offset = Offset.Zero
                })
            }
            .pointerInput(file) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    var motion = Offset.Zero
                    var zooming = scale > 1
                    do {
                        val event = awaitPointerEvent()
                        val pan = event.calculatePan()
                        motion += pan
                        zooming = zooming || event.changes.size > 1
                        if (zooming) {
                            val next = (scale * event.calculateZoom()).coerceIn(1f, 4f)
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val origin = event.calculateCentroid(useCurrent = false)
                            if (origin != Offset.Unspecified) {
                                val moved = (offset + center - origin) * (next / scale) + origin - center + pan
                                val limit = photoPanLimit(size.width, size.height, imageSize, next)
                                offset = Offset(moved.x.coerceIn(-limit.x, limit.x), moved.y.coerceIn(-limit.y, limit.y))
                            }
                            scale = next
                        } else drag = if (abs(motion.x) > abs(motion.y)) motion.x * 0.6f else 0f
                        if (motion.getDistance() > viewConfiguration.touchSlop || event.changes.size > 1)
                            event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    drag = 0f
                    if (!zooming && abs(motion.x) > 60.dp.toPx() && abs(motion.x) > abs(motion.y))
                        navigate(if (motion.x > 0) -1 else 1)
                    else if (!zooming && abs(motion.y) > 90.dp.toPx() && abs(motion.y) > abs(motion.x)) dismiss()
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                val limit = photoPanLimit(size.width.toInt(), size.height.toInt(), imageSize, scale)
                translationX = offset.x.coerceIn(-limit.x, limit.x) + displacement
                val top = if (inViewer) status.getTop(this).toFloat() else 0f
                translationY = offset.y.coerceIn(-limit.y, limit.y) +
                    photoCenterShift(size.width, size.height, imageSize, top, scale)
            })
}

@Composable
private fun AlbumDetails(app: FitApp, row: AlbumRow, local: AlbumLocal?, close: () -> Unit) {
    var details by remember { mutableStateOf<Obj?>(null) }
    var failed by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var camera by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(attempt) {
        failed = false
        try {
            details = app.get(row.path + "/details") as Obj
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) { failed = true }
    }
    LaunchedEffect(local) {
        if (local != null) camera = withContext(Dispatchers.IO) {
            runCatching {
                val meta = ExifInterface(local.file)
                mapOf(
                    "takenAt" to meta.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL).orEmpty(),
                    "camera" to meta.getAttribute(ExifInterface.TAG_MODEL).orEmpty(),
                    "lens" to meta.getAttribute(ExifInterface.TAG_LENS_MODEL).orEmpty(),
                    "exposure" to listOfNotNull(
                        meta.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" },
                        meta.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)?.let { "${it}s" },
                        meta.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)?.let { "ISO $it" }
                    ).joinToString(" · ")
                )
            }.getOrDefault(emptyMap())
        }
    }
    AlbumDetailsPanel(close) {
        val metadata = details
        if (failed) Chip("上传详情读取失败，点此重试") { attempt++ }
        else if (metadata == null) Label("正在获取上传详情…", color = Muted)
        else {
            val bytes = metadata.optLong("sizeBytes", local?.file?.length() ?: 0L)
            val dimensions = local?.takeIf { it.width > 0 && it.height > 0 }
            AlbumProperties(metadata, bytes, dimensions?.width, dimensions?.height, local?.type.orEmpty(),
                camera, local?.tracks != null) {
                    local?.tracks?.let { tracks ->
                        Label("实况照片", bold = true)
                        PhotoProperty("视频大小", "${tracks.clip.length} 字节")
                        PhotoProperty("视频编码", tracks.codec)
                        PhotoProperty("视频分辨率", "${tracks.width} × ${tracks.height}")
                        if (tracks.durationUs > 0) PhotoProperty("视频时长", motionDurationLabel(tracks.durationUs))
                        PhotoProperty("音轨", if (tracks.audio) "有" else "无")
                    }
            }
        }
    }
}

// 让出大图顶端的 12 dp 边距、44 dp 工具按钮和下方间距，详情内容由 Sheet 独立滚动。
internal val AlbumToolClearance = 86.dp

@Composable
internal fun AlbumDetailsPanel(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Sheet("照片详情", close, compactClose = true, topClearance = AlbumToolClearance, content = content)
}

private fun photoBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1048576 -> "%.1f KB".format(java.util.Locale.ROOT, bytes / 1024.0)
    else -> "%.2f MB".format(java.util.Locale.ROOT, bytes / 1048576.0)
}

private fun sizeWithBytes(bytes: Long): String? = if (bytes <= 0) null else
    "${photoBytes(bytes)}（${"%,d".format(java.util.Locale.ROOT, bytes)} 字节）"

@Composable
private fun PhotoProperty(name: String, value: String?) {
    val display = value?.takeIf { it.isNotBlank() } ?: "未知"
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = name,
            modifier = Modifier.widthIn(max = 96.dp),
            color = Muted,
            fontSize = 13.sp,
            lineHeight = 19.sp
        )
        Text(
            text = display,
            modifier = Modifier.weight(1f),
            color = Ink,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = if (display == "未知") FontWeight.Bold else FontWeight.Medium,
            textAlign = TextAlign.End
        )
    }
}

@Composable
internal fun AlbumProperties(
    metadata: Obj, bytes: Long, width: Int?, height: Int?, mime: String,
    camera: Map<String, String>, motion: Boolean, liveSection: @Composable () -> Unit
) {
    Column(Modifier.fillMaxWidth().padding(end = 10.dp), verticalArrangement = Arrangement.spacedBy(7.5.dp)) {
        AlbumPropertySections(metadata, bytes, width, height, mime, camera, motion, liveSection)
    }
}

@Composable
private fun PhotoSectionDivider() {
    HorizontalDivider(Modifier.padding(top = 6.dp, bottom = 1.dp), thickness = .5.dp, color = LineColor)
}

@Composable
private fun AlbumPropertySections(
    metadata: Obj, bytes: Long, width: Int?, height: Int?, mime: String,
    camera: Map<String, String>, motion: Boolean, liveSection: @Composable () -> Unit
) {
    val upload = metadata.obj("uploadInfo")
    val saved = if (width != null && height != null) "$width × $height" else null
    Label("文件", bold = true)
    PhotoProperty("原文件名", upload.str("fileName"))
    PhotoProperty("保存格式", metadata.str("mime", mime).substringAfter('/').uppercase())
    PhotoProperty("保存大小", sizeWithBytes(bytes))
    PhotoProperty("保存分辨率", saved)
    PhotoProperty("像素数", if (width != null && height != null)
        "%,d".format(java.util.Locale.ROOT, width.toLong() * height) else null)
    PhotoProperty("上传时间", metadata.str("createdAt").replace('T', ' ').take(19))
    if (motion) PhotoSectionDivider()
    liveSection()
    PhotoSectionDivider()
    Label("上传处理", bold = true)
    val action = upload.str("action")
    PhotoProperty("画质档位", mapOf("lossless" to "无损", "high" to "高", "medium" to "中", "low" to "低")[upload.str("quality")])
    PhotoProperty("实际处理", when (action) {
        "jpeg" -> if (motion) "仅压缩封面" else "JPEG 压缩"
        "small", "lossless", "motionFallback", "noSaving" -> "原图直传"
        else -> null
    })
    PhotoProperty("跳过压缩原因", when (action) {
        "small" -> if (upload.optDouble("thresholdMb") > 0) "未超过 ${upload.str("thresholdMb")} MB" else "小图直传"
        "lossless" -> "无损档"
        "motionFallback" -> "保护实况，保留原件"
        "noSaving" -> "压缩后体积未减小"
        "jpeg" -> "未跳过"
        else -> null
    })
    PhotoProperty("JPEG 参数", when {
        upload.optInt("jpegQuality") > 0 -> "%.2f".format(java.util.Locale.ROOT, upload.optInt("jpegQuality") / 100.0)
        action.isNotBlank() && action != "jpeg" -> "不适用"
        else -> null
    })
    if (upload.optDouble("thresholdMb") > 0) PhotoProperty("直传阈值", "${upload.str("thresholdMb")} MB")
    PhotoProperty("原始分辨率", when {
        upload.optInt("originalWidth") > 0 && upload.optInt("originalHeight") > 0 ->
            "${upload.str("originalWidth")} × ${upload.str("originalHeight")}"
        action in listOf("small", "lossless", "motionFallback", "noSaving") -> saved
        else -> null
    })
    val source = upload.optLong("originalBytes")
    PhotoProperty("原始大小", sizeWithBytes(source))
    PhotoProperty("节省空间", if (source > 0 && bytes > 0) {
        val delta = abs(source - bytes)
        val percent = "%.2f".format(java.util.Locale.ROOT, delta * 100.0 / source)
        (if (source < bytes) "增加 " else "") + "${photoBytes(delta)}（$percent%）"
    } else null)
    PhotoSectionDivider()
    Label("拍摄信息 · EXIF", bold = true)
    listOf("takenAt" to "拍摄时间", "camera" to "设备", "lens" to "镜头", "exposure" to "曝光参数")
        .forEach { (key, title) -> PhotoProperty(title, upload.str(key).ifBlank { camera[key].orEmpty() }) }
}
