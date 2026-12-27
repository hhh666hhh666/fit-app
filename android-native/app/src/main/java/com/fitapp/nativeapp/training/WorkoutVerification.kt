package com.fitapp.nativeapp

import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable

private const val VerificationPageSize = 20

private data class Candidate(val id: Long, val title: String, val whenAndDuration: String)

private fun candidate(item: Obj): Candidate {
    val id = (item.opt("id") as? Number)?.toString()?.toLongOrNull()
    require(id != null && id > 0) { "无法核实记录编号" }
    val created = item.getString("createdAt")
    localTimestamp(created)
    return Candidate(id, item.getString("title"),
        workoutDate(created) + " · " + workoutClock(item.getInt("durationSec")))
}

/** 翻页和重试仅发起读取。确认弹层只属于当前页，刷新后必须重新选择。 */
@Composable
internal fun WorkoutVerification(
    app: FitApp, read: suspend (String) -> Arr, verify: (Long?) -> Unit, pending: @Composable () -> Unit
) {
    key(app.userId, app.revision) {
        var offset by rememberSaveable { mutableIntStateOf(0) }
        var boundary by rememberSaveable { mutableLongStateOf(0L) }
        var newer by rememberSaveable { mutableStateOf(false) }
        val start = offset
        val expected = boundary
        val overlapIndex = if (newer) VerificationPageSize else 0
        fun turn(to: Int, overlap: Long) {
            newer = overlap != 0L && to < start
            offset = to
            boundary = overlap
        }
        key(start, expected, overlapIndex) {
            Page(app, "结果待核实", restoreList = true) {
                pending()
                Label("上次提交可能已经保存。请核对时间、动作和组数，再选择对应记录。", color = Muted)
                Line {
                    Chip("刷新记录") { app.refresh() }
                    Chip("查看完整日志") { app.tab("log") }
                }
                if (start > 0) Label("第 ${start / VerificationPageSize + 1} 页", color = Muted)
                // 跨月倒序，多读一条判定是否还有更早记录。下一页从这一条开始。
                TrainingLoad(app, start, {
                    read("/workouts?offset=$start&limit=${VerificationPageSize + 1}").objects().map(::candidate)
                }, failureLabel = "训练记录暂不可用", clearOnError = true) { rows ->
                    // 向前翻时，当前页首条应当是较新页的预读项。偏移漂移时不能把空页当作已查完。
                    val drifted = if (expected == 0L) start != 0 else rows.getOrNull(overlapIndex)?.id != expected
                    if (drifted) {
                        Label("训练列表已变化，请从第一页重新核对，避免遗漏或重复提交。", color = Danger)
                        Chip("从第一页重新核对") { turn(0, 0L) }
                        return@TrainingLoad
                    }
                    if (start > 0) Chip("查看较新记录") {
                        turn(start - VerificationPageSize, rows.first().id)
                    }
                    var associate by remember(rows) { mutableStateOf<Candidate?>(null) }
                    var repeat by remember(rows) { mutableStateOf(false) }
                    if (rows.isEmpty()) Label("还没有记录", color = Muted)
                    rows.take(VerificationPageSize).forEach { item ->
                        Glass {
                            Label(item.title, bold = true)
                            Label(item.whenAndDuration, color = Muted)
                            Line {
                                Chip("查看详情") { app.go("detail", item.id) }
                                Chip("是这条记录") { associate = item }
                            }
                        }
                    }
                    rows.getOrNull(VerificationPageSize)?.let { next ->
                        Chip("查看更早记录") { turn(start + VerificationPageSize, next.id) }
                    }
                    Chip("已核实没有记录，重新提交") { repeat = true }
                    associate?.let { chosen ->
                        Confirm("确认已保存？",
                            "将关联「${chosen.title}」\n${chosen.whenAndDuration}\n并关闭本机草稿，不再提交。",
                            { associate = null }) {
                            associate = null
                            verify(chosen.id)
                        }
                    }
                    if (repeat) Confirm("确定再次提交？", "若原请求已成功，这会造成重复记录。请先核对日志。",
                        { repeat = false }) { repeat = false; verify(null) }
                }
            }
        }
    }
}
