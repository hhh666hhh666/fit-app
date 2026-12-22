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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.Icon
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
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
    val title get() = listOf(date, mealNames[meal].orEmpty()).filter(String::isNotEmpty).joinToString(" · ")
}

internal fun albumPage(kind: String, entries: Arr): List<AlbumRow> = entries.objects().map {
    AlbumRow(kind, it.getLong("id"), if (kind == "diet") it.str("logDate") else it.str("createdAt").take(10),
        it.str("meal"), it.optBoolean("motion"))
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
                PageHeader("照片", true, app::back) {
                    HeaderSegments(listOf("餐照", "日记"), if (kind == "diet") 0 else 1) {
                        kind = if (it == 0) "diet" else "diary"
                    }
                }
                LazyColumn(state = grid, modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = PageGutter, end = PageGutter, bottom = 30.dp)) {
                    rows.groupBy { it.date }.forEach { (date, entries) ->
                        item(key = "date-$date") {
                            val caption = runCatching {
                                val day = java.time.LocalDate.parse(date)
                                "${day.monthValue}月${day.dayOfMonth}日 周${WEEKDAYS[day.dayOfWeek.value-1]}"
                            }.getOrDefault(date.ifBlank { "日期未知" })
                            Label(caption, Modifier.fillMaxWidth().padding(top = 10.dp)
                                .background(Frost, FitRound.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)))
                                .padding(start = 16.dp, top = 13.dp, bottom = 8.dp), bold = true)
                        }
                        // Keep rows lazy even when a single day spans several pages.
                        val lines = entries.chunked(3)
                        itemsIndexed(lines, key = { _, line -> line.first().path }) { index, line ->
                            val last = index == lines.lastIndex
                            val shape = if (last) FitRound.copy(topStart = CornerSize(0.dp), topEnd = CornerSize(0.dp))
                                else RectangleShape
                            Row(Modifier.fillMaxWidth().background(Frost, shape)
                                .padding(start = 13.dp, end = 13.dp, bottom = if (last) 13.dp else 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                line.forEach { item ->
                                    key(item.path) {
                                        Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                            .background(Surface).clickable { selected = item }) {
                                            Photo(app, item.path + "/thumb", Modifier.fillMaxSize())
                                            if (item.motion) Badge("◎ 实况", Modifier.align(Alignment.TopStart))
                                            mealNames[item.meal]?.let { Badge(it, Modifier.align(Alignment.BottomStart)) }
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
                                else -> Chip("共 ${rows.size} 张 · 刷新") {
                                    pageScope.launch { grid.scrollToItem(0); offset = 0; reload++ }
                                }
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

@Composable
private fun Badge(text: String, modifier: Modifier) {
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
        if (icon == null) Label(text, color = ink, size = 13, bold = true)
        else Icon(icon, text, tint = ink)
    }
}

@Composable
private fun AlbumViewer(
    app: FitApp, row: AlbumRow, index: Int, size: Int, move: (Int) -> Unit,
    close: () -> Unit, deleted: () -> Unit
) {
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
    Box(Modifier.fillMaxSize().clip(RectangleShape).background(Viewer)) {
        when {
            playback && local != null && video != null ->
                AlbumPlayer(app, epoch, local.file, video.clip, muted, ::stop)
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
        // Media3 1.4 的进度条触控区高 48 dp，距底部 52 dp。留出整个触控区和 8 dp 间隔。
        val controlsInset = if (playback) 108.dp else 12.dp
        Column(Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = controlsInset),
            horizontalAlignment = Alignment.CenterHorizontally) {
            if (local?.motionError == true)
                Label("实况无法播放，仍可查看和保存封面所在的原件",
                    Modifier.background(ViewerControl).padding(8.dp), size = 13, color = ViewerInk)
            Line {
                if (size > 1 || row.title.isNotBlank()) {
                    Line(Modifier.weight(1f, fill = false).background(ViewerControl, CircleShape)
                        .padding(horizontal = 4.dp)) {
                        if (index > 0) ViewerAction("上一张", Icons.Rounded.ChevronLeft) { stop(); move(-1) }
                        val position = if (size > 1) "${index + 1} / $size" else ""
                        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 380 ||
                            androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
                        Label(if (compact && size > 1) position else listOf(row.title, position).filter { it.isNotBlank() }.joinToString("  "),
                            Modifier.weight(1f, fill = false).padding(6.dp), color = ViewerInk, size = 13)
                        if (index < size - 1) ViewerAction("下一张", Icons.Rounded.ChevronRight) { stop(); move(1) }
                    }
                }
                ViewerAction("详情") { stop(); dialog = "details" }
                ViewerAction(if (removing) "删除中…" else "删除", enabled = !removing) {
                    stop()
                    dialog = "delete"
                }
            }
        }
    }
    if (dialog == "details") AlbumDetails(app, row, local) { dialog = "" }
    if (dialog == "delete") Confirm("删除这张照片？",
        "会移到回收站，30 天内可恢复。引用该图片的日记将无法显示图片，已保存的设备副本不受影响。", { dialog = "" }) {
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

@Composable
private fun Zoomable(app: FitApp, file: File, move: (Int) -> Unit, close: () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var drag by remember { mutableFloatStateOf(0f) }
    val displacement by animateFloatAsState(drag, label = "照片位移")
    val navigate by rememberUpdatedState(move)
    val dismiss by rememberUpdatedState(close)
    var invalid by remember { mutableStateOf(false) }
    if (invalid) {
        Label("图片无法解码，可尝试保存原件", color = Surface)
        return
    }
    AsyncImage(model = file, contentDescription = "照片", imageLoader = app.images, contentScale = ContentScale.Fit,
        onError = { invalid = true }, modifier = Modifier.fillMaxSize()
            .pointerInput(file) {
                detectTapGestures(onDoubleTap = {
                    scale = if (scale == 1f) 2.5f else 1f
                    offset = Offset.Zero
                }, onTap = { dismiss() })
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
                            val next = (scale * event.calculateZoom()).coerceIn(1f, 6f)
                            val center = Offset(size.width / 2f, size.height / 2f)
                            val origin = event.calculateCentroid(useCurrent = false)
                            if (origin != Offset.Unspecified) {
                                val moved = (offset + center - origin) * (next / scale) + origin - center + pan
                                val limit = center * (next - 1)
                                offset = Offset(moved.x.coerceIn(-limit.x, limit.x), moved.y.coerceIn(-limit.y, limit.y))
                            }
                            scale = next
                        } else drag = motion.x * 0.6f
                        if (motion.getDistance() > viewConfiguration.touchSlop || event.changes.size > 1)
                            event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    drag = 0f
                    if (!zooming && abs(motion.x) > size.width * 0.16f && abs(motion.x) > abs(motion.y))
                        navigate(if (motion.x > 0) -1 else 1)
                    else if (!zooming && motion.y > size.height * 0.18f) dismiss()
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x + displacement
                translationY = offset.y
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
    Sheet("照片详情", close) {
        @Composable fun attribute(name: String, value: String?) {
            if (!value.isNullOrBlank()) Line {
                Label(name, Modifier.width(96.dp), 13, Muted)
                Label(value, Modifier.weight(1f), 14)
            }
        }
        val metadata = details ?: Obj()
        val upload = metadata.obj("uploadInfo")
        val bytes = metadata.optLong("sizeBytes", local?.file?.length() ?: 0L)
        if (failed) Chip("上传详情读取失败，点此重试") { attempt++ }
        else if (details == null) Label("正在获取上传详情…", color = Muted)
        Label("文件", bold = true)
        attribute("原文件名", upload.str("fileName"))
        attribute("保存格式", metadata.str("mime", local?.type.orEmpty()).substringAfter('/').uppercase())
        if (bytes > 0) attribute("保存大小", "$bytes 字节")
        if (local != null && local.width > 0 && local.height > 0) {
            attribute("分辨率", "${local.width} × ${local.height}")
            attribute("像素数", (local.width.toLong() * local.height).toString())
        }
        attribute("上传时间", metadata.str("createdAt").replace('T', ' ').take(19))
        local?.tracks?.let { tracks ->
            Label("实况", bold = true)
            attribute("视频大小", "${tracks.clip.length} 字节")
            attribute("视频编码", tracks.codec)
            attribute("分辨率", "${tracks.width} × ${tracks.height}")
            if (tracks.durationUs > 0) attribute("视频时长", "${tracks.durationUs / 1000} 毫秒")
            attribute("音轨", if (tracks.audio) "有" else "无")
        }
        if (upload.length() > 0) {
            Label("上传处理", bold = true)
            attribute("画质档位", mapOf("lossless" to "无损", "high" to "高", "medium" to "中", "low" to "低")[upload.str("quality")])
            attribute("实际处理", when (upload.str("action")) {
                "small" -> "小图直传"
                "lossless" -> "原图直传"
                "motionFallback" -> "保留实况原件"
                "noSaving" -> "压缩后无收益，原图直传"
                "jpeg" -> if (local?.tracks != null) "仅压缩封面" else "JPEG 压缩"
                else -> null
            })
            attribute("JPEG 质量", upload.str("jpegQuality"))
            if (upload.optDouble("thresholdMb") > 0) attribute("直传阈值", "${upload.str("thresholdMb")} MB")
            if (upload.optInt("originalWidth") > 0 && upload.optInt("originalHeight") > 0)
                attribute("原始分辨率", "${upload.str("originalWidth")} × ${upload.str("originalHeight")}")
            val source = upload.optLong("originalBytes")
            if (source > 0) {
                attribute("原始大小", "$source 字节")
                if (source > bytes && bytes > 0) attribute("节省空间", "${source - bytes} 字节")
            }
        } else if (details != null) Label("这张图片没有上传处理信息", color = Muted, size = 13)
        if (camera.values.any { it.isNotEmpty() } || upload.str("camera").isNotBlank() || upload.str("takenAt").isNotBlank()) {
            Label("拍摄信息 · EXIF", bold = true)
            listOf("takenAt" to "拍摄时间", "camera" to "设备", "lens" to "镜头", "exposure" to "曝光参数")
                .forEach { (key, title) -> attribute(title, upload.str(key, camera[key].orEmpty())) }
        }
    }
}
