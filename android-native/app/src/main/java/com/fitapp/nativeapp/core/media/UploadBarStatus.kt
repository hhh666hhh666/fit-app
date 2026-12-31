package com.fitapp.nativeapp

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class UploadBarState {
    var minimized by mutableStateOf(false)
    // 保留本队列里的原始编号。取消、部分成功、重试排到末尾都不应让同一张照片改号。
    private val numbers = mutableMapOf<Long, Int>()
    fun number(task: Upload) = numbers.getOrPut(task.id) { numbers.size + 1 }
}

internal enum class UploadKind(val title: String, val note: String = title) {
    Meal("餐照上传"), Diary("日记图片", "完成后插入日记"), Avatar("头像上传", "完成后更新头像"),
    Food("食物图片", "完成后更新食物封面"), Ai("AI 识别"), Mixed("图片上传")
}

internal val Upload.kind: UploadKind
    get() = when {
        ai -> UploadKind.Ai
        path.startsWith("/diet/photos") -> UploadKind.Meal
        path == "/diary/photos" -> UploadKind.Diary
        group == "avatar" || path == "/account/avatars" -> UploadKind.Avatar
        group.startsWith("cover-") || path.startsWith("/foods/") -> UploadKind.Food
        else -> UploadKind.Mixed
    }

internal class UploadRow(val task: Upload, val number: Int) {
    private val uri = if (task.kind == UploadKind.Meal) Uri.parse(task.path) else null
    val date = uri?.getQueryParameter("date")?.takeLast(5)
    val meal = uri?.getQueryParameter("meal")
    val mealIndex = mealNames.keys.indexOf(meal)

    fun title(single: Boolean): String = when {
        task.failure.isNotEmpty() -> {
            val reason = when {
                task.uncertain -> "结果未确认"
                task.state == "识别中" -> "识别失败"
                task.state == "保存中" -> "保存失败"
                else -> "上传失败"
            }
            "${task.label} · $reason"
        }
        task.kind == UploadKind.Meal -> "${mealNames[meal] ?: task.label} · $number"
        task.kind == UploadKind.Diary && !single -> "日记图片 · $number"
        task.kind == UploadKind.Ai || task.kind == UploadKind.Mixed -> task.label
        single -> task.kind.note
        else -> task.kind.title
    }
}

internal val Upload.stage: String
    get() = when (state) {
        "等待" -> "排队中"
        "准备中" -> "准备照片"
        "上传中" -> "正在上传"
        "识别中" -> "AI 识别中"
        "保存中" -> "正在保存"
        else -> state
    }

internal enum class UploadTrack { Amount, Scan, None }

// 仅汇总可见状态。已成功的项退出明细，但仍计入本批总进度。
internal class UploadStatus(tasks: List<Upload>, minimized: Boolean) {
    val pending = tasks.filterNot { it.success }
    val done = pending.isEmpty()
    val expanded = !done && !minimized
    val failures = pending.count { it.failure.isNotEmpty() }
    val count = if (tasks.size > 1) "${tasks.size - pending.size}/${tasks.size}" else null
    val singleAi = pending.singleOrNull()?.takeIf { it.ai }
    private val uploading = pending.any { it.state == "上传中" && it.failure.isEmpty() }
    private val analyzing = pending.any { it.scanning }
    val kind = pending.ifEmpty { tasks }.map { it.kind }.distinct().singleOrNull() ?: UploadKind.Mixed

    // 单个 AI 任务在两种尺寸下都由顶栏显示进度。混合队列展开时按行区分上传与识别。
    val track = when {
        // 普通图片即使全部失败，仍保留批次进度。AI 失败后不再显示扫描动画或百分比。
        tasks.none { it.ai } -> UploadTrack.Amount
        failures == pending.size -> UploadTrack.None
        done -> UploadTrack.None
        singleAi != null -> when {
            singleAi.scanning -> UploadTrack.Scan
            uploading -> UploadTrack.Amount
            else -> UploadTrack.None
        }
        expanded -> UploadTrack.None
        uploading -> UploadTrack.Amount
        analyzing -> UploadTrack.Scan
        else -> UploadTrack.None
    }
    val title = when {
        done -> if (kind == UploadKind.Ai) "识别完成" else "上传完成"
        singleAi != null -> when {
            singleAi.uncertain -> "结果未确认"
            singleAi.failure.isNotEmpty() -> if (singleAi.state == "识别中") "识别失败" else "上传失败"
            singleAi.scanning -> "AI 正在识别"
            uploading -> "图片上传"
            else -> singleAi.stage
        }
        failures > 0 -> "$failures 张失败"
        pending.all { it.scanning } || track == UploadTrack.Scan -> "AI 正在识别"
        kind == UploadKind.Ai -> "图片上传"
        pending.all { it.state == "保存中" } -> "正在保存"
        else -> kind.title
    }

    // 原生只上报整数百分比，合并后向下截到小数点后两位。收到保存确认才允许到 100%。
    val percent = when {
        done -> 10000
        singleAi != null -> singleAi.percent.coerceIn(0, 99) * 100
        else -> tasks.sumOf {
            when {
                it.success -> 10000
                it.failure.isNotEmpty() -> 0
                else -> it.percent.coerceIn(0, 99) * 100
            }
        } / tasks.size
    }
}

internal fun uploadPercentText(value: Int) = if (value == 10000) "100%"
    else "${value / 100}.${(value % 100).toString().padStart(2, '0')}%"
