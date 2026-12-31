package com.fitapp.nativeapp

import android.app.Activity
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import kotlinx.coroutines.*
import java.io.File
import java.io.InputStream
import java.io.OutputStream

internal data class AlbumExport(
    val epoch: Int, val path: String, val file: File, val type: String, val bytes: Long
) {
    val name: String
        get() {
            val ext = when (type) {
                "image/jpeg" -> "jpg"
                "image/png" -> "png"
                "image/webp" -> "webp"
                "image/gif" -> "gif"
                "image/heif" -> "heif"
                "image/heic" -> "heic"
                "image/avif" -> "avif"
                else -> error("暂不支持这种图片格式")
            }
            return "Fit-${System.currentTimeMillis()}.$ext"
        }

    fun matches(owner: Int, target: String) = owner == epoch && path == target && bytes > 0 && file.length() == bytes
}

/** A request may expire while a provider is writing. Never publish a partial copy. */
internal fun copyAlbumFile(input: InputStream, output: OutputStream, length: Long, verify: () -> Unit) {
    val buffer = ByteArray(64 * 1024)
    var written = 0L
    while (true) {
        verify()
        val count = input.read(buffer)
        if (count == -1) break
        check(count > 0 && written <= length - count)
        output.write(buffer, 0, count)
        written += count
    }
    output.flush()
    check(written > 0 && written == length)
    verify()
}

private suspend fun FitApp.exportPhoto(request: AlbumExport, target: Uri?, active: () -> Boolean) {
    val resolver = context.contentResolver
    val state = currentCoroutineContext()
    fun verify() {
        state.ensureActive()
        if (!active() || epoch != request.epoch) throw CancellationException()
    }
    var pending = target
    var committed = false
    try {
        withContext(Dispatchers.IO) {
            verify()
            check(request.bytes == request.file.length() && request.bytes > 0)
            if (Build.VERSION.SDK_INT >= 29) {
                val fields = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, request.name)
                    put(MediaStore.Images.Media.MIME_TYPE, request.type)
                    put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Fit")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                pending = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, fields)
            }
            val uri = checkNotNull(pending)
            check(uri.scheme == ContentResolver.SCHEME_CONTENT)
            verify()
            request.file.inputStream().use { input ->
                checkNotNull(resolver.openOutputStream(uri, "wt")).use { output ->
                    copyAlbumFile(input, output, request.bytes, ::verify)
                }
            }
            verify()
            if (Build.VERSION.SDK_INT >= 29) {
                val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
                check(resolver.update(uri, publish, null, null) == 1)
            }
            committed = true
        }
        toast("已保存到设备")
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        toast("保存失败，请检查可用空间和文件权限")
    } finally {
        pending?.takeUnless { committed }?.let { uri ->
            withContext(NonCancellable) {
                val removed = withContext(Dispatchers.IO) {
                    runCatching {
                        if (Build.VERSION.SDK_INT >= 29) resolver.delete(uri, null, null) > 0
                        else DocumentsContract.deleteDocument(resolver, uri)
                    }.getOrDefault(false)
                }
                if (!removed) toast("未能清理未完成的文件，请检查目标位置")
            }
        }
    }
}

@Composable
internal fun AlbumSave(app: FitApp, request: AlbumExport, stop: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    var awaiting by remember { mutableStateOf<AlbumExport?>(null) }
    var writing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(request)
    fun save(selected: AlbumExport, uri: Uri?) {
        if (writing) return
        writing = true
        scope.launch {
            try {
                app.exportPhoto(selected, uri) { selected == current && selected.matches(app.epoch, current.path) }
            } finally {
                writing = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val selected = awaiting
        awaiting = null
        if (result.resultCode == Activity.RESULT_OK && selected != null) {
            val uri = result.data?.data
            if (uri?.scheme == ContentResolver.SCHEME_CONTENT) save(selected, uri)
            else app.toast("没有可写入的文件")
        }
    }
    ViewerAction(if (writing) "保存中…" else "保存照片", Icons.Rounded.Download,
        enabled = !writing && awaiting == null) {
        stop()
        confirming = true
    }
    if (confirming) Confirm("保存原件到设备？",
        "照片可能包含位置、拍摄信息和实况声音。设备副本可被有权限的其他应用读取。", { confirming = false }) {
        confirming = false
        if (request.matches(app.epoch, current.path) && awaiting == null && !writing) {
            if (Build.VERSION.SDK_INT >= 29) save(request, null)
            else try {
                awaiting = request
                picker.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = request.type
                    putExtra(Intent.EXTRA_TITLE, request.name)
                })
            } catch (_: Exception) {
                awaiting = null
                app.toast("无法打开系统文件选择器")
            }
        } else app.toast("原件不可用，请重新打开照片")
    }
}
