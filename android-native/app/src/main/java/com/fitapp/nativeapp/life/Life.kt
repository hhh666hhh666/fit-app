package com.fitapp.nativeapp

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import java.time.*
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.ui.platform.LocalContext
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

internal val minuteFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:00")
internal fun String.toMinute(): LocalDateTime =
    runCatching { LocalDateTime.parse(replace(' ', 'T')).withSecond(0).withNano(0) }
        .getOrElse { LocalDateTime.now().withSecond(0).withNano(0) }

@Composable
private fun PickerChip(text: String, arrow: Boolean, open: () -> Unit) {
    if (!arrow) {
        Chip(text, onClick = open)
        return
    }
    Row(Modifier.fitClick(PressStyle.Scale, onClick = open).clip(CircleShape).background(Tint)
        .padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Num(text, size = 13)
        FitIcon(Glyph.ChevronRight, Muted.copy(alpha = .78f), Modifier.padding(start = 3.dp).size(13.dp))
    }
}

@Composable
internal fun DayChip(day: LocalDate, arrow: Boolean = false, onChange: (LocalDate) -> Unit) {
    val ctx = LocalContext.current
    PickerChip(day.toString(), arrow) {
        DatePickerDialog(ctx, { _, y, m, d -> onChange(LocalDate.of(y, m + 1, d)) },
            day.year, day.monthValue - 1, day.dayOfMonth).apply {
            datePicker.maxDate = System.currentTimeMillis()
        }.show()
    }
}

@Composable
internal fun DateLine(at: LocalDateTime, arrows: Boolean = false, change: (LocalDateTime) -> Unit) {
    val ctx = LocalContext.current
    Line {
        DayChip(at.toLocalDate(), arrows) { change(it.atTime(at.toLocalTime())) }
        PickerChip(at.toLocalTime().toString().take(5), arrows) {
            TimePickerDialog(ctx, { _, h, m -> change(at.toLocalDate().atTime(h, m)) },
                at.hour, at.minute, true).show()
        }
    }
}

@Composable
internal fun LifeOptions(content: @Composable RowScope.() -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.horizontalScroll(rememberScrollState()), content = content)
}

@Composable
internal fun LifeLoading() {
    LoadingListSection()
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(Modifier.size(18.dp), color = Muted, strokeWidth = 2.dp)
    }
}

/** Keep the last page visible during refresh but never after switching users or filters. */
@Composable
internal fun <T : Any> LoadLife(
    app: FitApp, key: Any, request: suspend () -> T, retryLabel: String = "重试",
    fallback: (@Composable () -> Unit)? = null, show: @Composable (T) -> Unit
) {
    val owner = app.userId
    val epoch = app.epoch
    val revision = app.revision
    var value by remember(owner, epoch, key) { mutableStateOf<T?>(null) }
    var error by remember(owner, epoch, key) { mutableStateOf<String?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(owner, epoch, key, revision, retry) {
        error = null
        try {
            val response = request()
            ensureActive()
            if (app.userId == owner && app.epoch == epoch && revision == app.revision) value = response
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ensureActive()
            if (app.userId != owner || app.epoch != epoch || revision != app.revision) return@LaunchedEffect
            error = (e as? ApiError)?.message ?: "暂时无法读取，请重试"
        }
    }
    error?.let {
        Line {
            Label(it, Modifier.weight(1f), color = Danger)
            Chip(retryLabel) { retry++ }
        }
    }
    if (value == null && error == null) LifeLoading()
    if (value == null) fallback?.invoke()
    value?.let { show(it) }
}

/** Restore the loaded window after returning from details. Failed appends retain previous rows. */
@Composable
internal fun PagedRecords(
    app: FitApp, filter: Any, size: Int, fetch: suspend (Int) -> List<Obj>,
    onRefreshFailure: () -> Unit = {},
    onWindowLoaded: (hasMore: Boolean) -> Unit = {},
    content: @Composable (List<Obj>) -> Unit
) {
    val owner = app.userId
    val epoch = app.epoch
    val revision = app.revision
    var requested by rememberSaveable(owner, epoch, filter) { mutableIntStateOf(1) }
    var rows by remember(owner, epoch, filter) { mutableStateOf<List<Obj>?>(null) }
    var loaded by remember(owner, epoch, filter, revision) { mutableIntStateOf(0) }
    var more by remember(owner, epoch, filter) { mutableStateOf(false) }
    var error by remember(owner, epoch, filter, revision) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val loading = loaded < requested && !error
    val refreshing = loading && loaded == 0 && rows != null
    if (refreshing) LoadingListSection()
    LaunchedEffect(owner, epoch, filter, revision, requested, retry) {
        error = false
        try {
            var result = if (loaded == 0) emptyList() else rows.orEmpty()
            var hasNext = if (loaded < requested) true else more
            var page = loaded
            while (page < requested && hasNext) {
                val batch = fetch(page * size)
                ensureActive()
                if (owner != app.userId || epoch != app.epoch || revision != app.revision) return@LaunchedEffect
                result = (result + batch.take(size)).distinctBy { it.getLong("id") }
                hasNext = batch.size > size
                page++
            }
            rows = result
            more = hasNext
            loaded = page
            onWindowLoaded(hasNext)
            if (!hasNext && page < requested) requested = page
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ensureActive()
            if (owner != app.userId || epoch != app.epoch || revision != app.revision) return@LaunchedEffect
            // A failed append leaves the current revision intact. A failed reload may
            // otherwise expose deleted records and keep their batch actions enabled.
            if (loaded == 0) {
                rows = null
                more = false
                onRefreshFailure()
            }
            error = true
        }
    }
    rows?.let { content(it) }
    when {
        error -> Chip("加载失败，点此重试") { retry++ }
        // A pull already has an indicator. Keep the current footer until the whole window arrives.
        loading && !refreshing -> LifeLoading()
        more -> LoadMoreAtBottom { if (requested == loaded && more) requested++ }
    }
}

@Composable
internal fun Pages(index: Int, more: Boolean, jump: (Int) -> Unit) {
    if (index == 0 && !more) return
    Line {
        if (index > 0) Chip("上一页") { jump(index - 1) }
        Label("第 ${index + 1} 页", Modifier.weight(1f), color = Muted)
        if (more) Chip("下一页") { jump(index + 1) }
    }
}

@Composable
internal fun SaveAction(
    app: FitApp, title: String = "保存", enabled: Boolean = true,
    inHeader: Boolean = false, save: suspend () -> Unit
) {
    SaveAction(app::run, remember { mutableStateOf(false) }, title, enabled, inHeader, save)
}

@Composable
internal fun SaveAction(
    runSave: (suspend () -> Unit) -> Unit, saving: MutableState<Boolean>,
    title: String, enabled: Boolean, inHeader: Boolean, save: suspend () -> Unit
) {
    var busy by saving
    val text = if (busy) "处理中…" else title
    val submit: () -> Unit = {
        if (enabled && !busy) {
            busy = true
            runSave {
                try { save() } finally { busy = false }
            }
        }
    }
    if (inHeader) CompactAction(text, icon = Icons.Rounded.Check, enabled = enabled && !busy, onClick = submit)
    else Action(text, Modifier.fillMaxWidth(), enabled && !busy, onClick = submit)
}

@Composable
fun LifeScreen(app: FitApp, route: String, id: Long, arg: String) {
    when (route) {
        "body" -> BodyPage(app, arg)
        "bowel" -> BowelPage(app, arg)
        "diary" -> DiaryList(app)
        "diary-entry" -> DiaryEntry(app, id)
        "account" -> AccountPage(app)
        "settings" -> SettingsPage(app)
        "trash" -> TrashPage(app)
        "agent" -> AgentPage(app)
        "changelog" -> ChangesPage(app)
    }
}
