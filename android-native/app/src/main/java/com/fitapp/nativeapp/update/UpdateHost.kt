package com.fitapp.nativeapp.update

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import com.fitapp.nativeapp.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.Locale

private fun amount(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MiB", bytes / (1024.0 * 1024))
}

@Composable
internal fun UpdateEntry(app: FitApp) {
    if (!BuildConfig.NATIVE_UPDATES_ENABLED) return
    Glass(verticalInset = 8.dp) {
        Line {
            val suffix = if (BuildConfig.BUILD_TYPE == "release") "" else " · 测试版"
            Label("当前 v${BuildConfig.VERSION_NAME}$suffix", Modifier.weight(1f), size = 14, color = Muted)
            CompactAction("检查更新") { app.updates.check(manual = true) }
        }
        if (app.pref("native.updates.review").isNotEmpty()) {
            Label("有操作的结果未确认。请先刷新对应页面并核对记录，以免重复提交。", size = 14, color = Muted)
            Chip("已核对上次操作") { app.setPref("native.updates.review", "") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UpdateHost(app: FitApp, host: Activity) {
    val flow = app.updates
    if (!flow.owns(host)) return
    val guard = app.installGuard
    val stage = flow.screen
    LaunchedEffect(guard.blocked, guard.message, stage) {
        if (!guard.blocked && flow.owns(host)) {
            flow.installedOrStopped()
            val message = guard.message
            if (message != null && flow.screen == null) {
                app.toast(message)
                guard.clearMessage()
            }
        }
    }
    if (guard.blocked || !app.ready || app.userId == 0L ||
        app.report != null || flow.dialogs > 0 || app.sheetHosts.isNotEmpty()) return
    if (flow.mayPrompt && !WindowInsets.isImeVisible && LocalWindowInfo.current.isWindowFocused) {
        LaunchedEffect(flow.pending, app.activityRevision) {
            // Let page transitions, the installed version's notes and pending UI events settle first.
            delay(600)
            flow.promptWhenSafe()
        }
    }
    if (stage != null) UpdateSheet(
        stage = stage,
        close = { flow.reset(); guard.clearMessage() },
        retry = { flow.check(manual = true) },
        download = flow::download,
        permission = { flow.permissionSettings(host) },
        install = flow::install
    )
}

@Composable
internal fun UpdateSheet(
    stage: UpdateScreen,
    close: () -> Unit,
    retry: () -> Unit,
    download: () -> Unit,
    permission: () -> Unit,
    install: () -> Unit
) {
    val title = when (stage) {
        UpdateScreen.Installing -> return
        UpdateScreen.Checking, is UpdateScreen.Result -> "检查更新"
        is UpdateScreen.Offer -> "发现新版本"
        is UpdateScreen.Download -> "正在下载更新"
        UpdateScreen.Verifying -> "正在校验更新"
        is UpdateScreen.Ready -> if (stage.permission) "允许此来源安装应用" else "更新已就绪"
        UpdateScreen.Preparing -> "正在核对本机任务"
    }
    Sheet(title, close) {
        when (stage) {
            is UpdateScreen.Result -> {
                Label(stage.text)
                if (stage.retry) Action("重新检查", Modifier.fillMaxWidth(), onClick = retry)
                else Action("知道了", Modifier.fillMaxWidth(), onClick = close)
            }
            is UpdateScreen.Offer -> {
                Version(stage.target)
                Label(stage.target.notes)
                Line {
                    Chip("稍后", onClick = close)
                    Action("下载更新", Modifier.weight(1f), onClick = download)
                }
            }
            is UpdateScreen.Download -> {
                val total = stage.target.apkBytes
                val bytes = stage.bytes.coerceIn(0L, total)
                val percent = 100 * bytes / total
                Line {
                    Label("${amount(bytes)} / ${amount(total)}", Modifier.weight(1f))
                    Num("$percent%", size = 16)
                }
                LinearProgressIndicator(progress = { bytes.toFloat() / total }, modifier = Modifier.fillMaxWidth(),
                    color = Ink, trackColor = Tint)
                Chip("取消下载", onClick = close)
            }
            is UpdateScreen.Ready -> {
                Version(stage.target)
                if (stage.permission) {
                    Label("系统需要你允许 fit-app 安装此来源的应用。只会安装已经核验的本应用更新，返回后仍需你确认。")
                    Action("打开系统设置", Modifier.fillMaxWidth(), onClick = permission)
                } else {
                    Label("安装期间将暂停编辑和同步。请先保存改动，并在系统安装器中确认。")
                    Action("安装更新", Modifier.fillMaxWidth(), onClick = install)
                }
                Chip("暂不安装", onClick = close)
            }
            else -> {
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ink, trackColor = Tint)
                Chip("取消", onClick = close)
            }
        }
    }
}

@Composable
private fun Version(target: UpdateManifest) {
    Label("v${target.versionName} · ${amount(target.apkBytes)}", bold = true)
}

@Composable
internal fun InstallRecoveryPage(app: FitApp, host: Activity) {
    val guard = app.installGuard
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(600)
        show = true
    }
    if (!show) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = Ink)
        }
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(PageGutter),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        InstallRecoveryControls(guard.message, guard.pending, guard::recheck, guard::cancel, host::finish)
        if (app.ready && app.userId != 0L) ReadOnlyRecords(app)
    }
}

@Composable
internal fun InstallRecoveryControls(
    message: String?, pending: Boolean, recheck: () -> Unit, cancel: () -> Unit, exit: () -> Unit
) {
    Label("正在核对安装状态", size = 24, bold = true)
    Glass {
        Label(message ?: "如有待确认的更新，请在系统安装器中完成或取消。核对期间，编辑、上传和自动补传已暂停。")
        Label("如果状态始终无法确认，可重启设备后重新核对，或联系维护者。请保留应用和本机数据。", size = 14, color = Muted)
        Action("重新核对", Modifier.fillMaxWidth(), onClick = recheck)
        if (pending) Chip("取消本次安装", onClick = cancel)
        Chip("退出", onClick = exit)
    }
}

@Composable
private fun ReadOnlyRecords(app: FitApp) {
    var summary by remember(app.epoch) { mutableStateOf<String?>(null) }
    LaunchedEffect(app.epoch) {
        summary = try {
            val training = app.readWorkout()
            val count = app.loadCounter()
            buildList {
                training.active?.let { add("${it.title} · 已完成 ${it.doneCount} 组") }
                if (training.pending != null) add("上次训练提交结果待核对")
                if (training.abandoned.isNotEmpty()) add("等待补传的训练 · ${training.abandoned.size} 场")
                if (count != null) add("边吃边数 · ${mealNames[count.meal].orEmpty()} · 已计数 ${count.counted.size} 种食物")
            }.ifEmpty { listOf("暂无进行中的训练或计数") }.joinToString("\n")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            "暂时无法读取本机记录"
        }
    }
    Glass {
        Label("本机记录 · 只读", bold = true)
        Label(summary ?: "正在读取…", size = 14, color = Muted)
    }
}
