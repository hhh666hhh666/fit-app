package com.fitapp.nativeapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private const val DiaryPhotoPage = 24

internal fun AlbumRow.markdown() = photoMarkdown(if (kind == "diet") "meal" else "diary", id)

internal fun List<String>.toggleDiaryPhoto(photo: String): List<String> =
    if (photo in this) this - photo else this + photo

/** Keep the two tabs and their scroll positions independent. The insertion order spans both tabs. */
@Composable
internal fun AlbumSheet(
    app: FitApp, dismiss: () -> Unit, insert: (String) -> Unit,
    fetch: suspend (String, Int) -> List<AlbumRow> = { kind, offset ->
        albumPage(kind, app.get("/$kind/photos?limit=${DiaryPhotoPage + 1}&offset=$offset") as Arr)
    }
) {
    val epoch = app.epoch
    var kind by rememberSaveable(epoch) { mutableStateOf("diet") }
    var chosen by rememberSaveable(epoch) { mutableStateOf(emptyList<String>()) }
    val mealGrid = rememberLazyGridState()
    val diaryGrid = rememberLazyGridState()
    // A tapped image adds no text until the user confirms the whole batch.
    val meals = remember(epoch) { DiaryPictures() }
    val diary = remember(epoch) { DiaryPictures() }
    val page = if (kind == "diet") meals else diary
    Sheet("从相册选", dismiss, footer = {
        Action(if (chosen.isEmpty()) "插入图片" else "插入 ${chosen.size} 张",
            Modifier.fillMaxWidth().padding(bottom = 10.dp), chosen.isNotEmpty()) {
            if (epoch == app.epoch && chosen.isNotEmpty()) insert(chosen.joinToString("\n"))
        }
    }) {
        HeaderSegments(listOf("餐照", "日记"), if (kind == "diet") 0 else 1) {
            kind = if (it == 0) "diet" else "diary"
        }
        key(kind) {
            val tab = kind
            val items = page.rows
            val grid = if (tab == "diet") mealGrid else diaryGrid
            LazyVerticalGrid(columns = GridCells.Fixed(3), state = grid,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().heightIn(max = LocalConfiguration.current.screenHeightDp.dp * .48f)) {
                items(items, key = { it.path }) { entry ->
                    val mark = entry.markdown()
                    val order = chosen.indexOf(mark) + 1
                    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                        .semantics { contentDescription = if (tab == "diet") "餐照" else "日记图片" }
                        .toggleable(value = order > 0, role = Role.Checkbox) {
                            chosen = chosen.toggleDiaryPhoto(mark)
                        }) {
                        Photo(app, entry.path + "/thumb", Modifier.fillMaxSize())
                        if (entry.motion) PhotoBadge("◎ 实况", Modifier.align(Alignment.BottomStart))
                        if (order > 0) Label(order.toString(),
                            Modifier.align(Alignment.TopEnd).padding(5.dp).background(Accent, CircleShape)
                                .padding(horizontal = 8.dp, vertical = 4.dp), color = Surface, bold = true, size = 13)
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        when {
                            page.failed -> Chip("加载失败，点击重试") { page.failed = false }
                            page.more -> {
                                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                                LaunchedEffect(page.offset, app.revision) {
                                    try {
                                        val batch = fetch(tab, page.offset)
                                        ensureActive()
                                        if (epoch == app.epoch) page.append(batch)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        page.failed = true
                                    }
                                }
                            }
                            items.isEmpty() -> Label("还没有图片", color = Muted)
                            else -> Label("共 ${items.size} 张", color = Muted, size = 13)
                        }
                    }
                }
            }
        }
    }
}

internal class DiaryPictures {
    var rows by mutableStateOf(emptyList<AlbumRow>())
        private set
    var more by mutableStateOf(true)
        private set
    var offset by mutableIntStateOf(0)
        private set
    var failed by mutableStateOf(false)

    fun append(batch: List<AlbumRow>) {
        val part = batch.take(DiaryPhotoPage)
        val updated = (rows + part).distinctBy { it.path }
        more = batch.size > DiaryPhotoPage && updated.size > rows.size
        offset += part.size
        rows = updated
    }
}
