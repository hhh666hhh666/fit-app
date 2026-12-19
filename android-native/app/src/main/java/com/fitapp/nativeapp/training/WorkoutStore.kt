package com.fitapp.nativeapp

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// 整场训练、结果待核实的提交与放弃队列共用一个按账号隔离的 Room 记录。
// 一次替换原子完成，退出页面时不再额外写入旧副本。
private const val WORKOUT_STATE = "training.v1"
private val workoutLock = Mutex()
private val uploadingTrash = Mutex()

internal data class TrainingState(
    val active: Workout? = null,
    val pending: Obj? = null,
    val abandoned: List<Obj> = emptyList(),
    val result: Long? = null,
    val comparison: Double? = null,
    val version: Long = 0L
) {
    fun encode() = json(
        "active" to active?.snapshot(), "pending" to pending, "abandoned" to abandoned,
        "result" to result, "comparison" to comparison, "version" to version
    ).toString()

    fun start(next: Workout, now: Long, expected: Long?): TrainingState {
        require(pending == null) { "先核实上次训练结果" }
        require(active?.startedAt == expected) { "训练已变化，请重新选择" }
        val queue = if (active == null) abandoned else abandoned + json(
            "abandonedAt" to now, "session" to active.snapshot().apply {
                remove("clockWarning")
                remove("previousVolume")
            }
        )
        val startedAt = maxOf(next.startedAt, (queue.maxOfOrNull { it.obj("session").getLong("startedAt") } ?: 0) + 1)
        return copy(active = next.copy(startedAt = startedAt), abandoned = queue, result = null, version = version + 1)
    }

    fun restore(raw: Obj, now: Long): TrainingState {
        require(active == null && pending == null) { "已有训练，请先完成" }
        val old = restoredWorkout(raw, now)
        return copy(active = old, result = null, comparison = null, version = version + 1,
            abandoned = abandoned.filterNot { it.obj("session").optLong("startedAt") == old.startedAt })
    }

    fun update(next: Workout): TrainingState {
        require(pending == null && active?.startedAt == next.startedAt) { "训练状态已变化，请重新进入" }
        return copy(active = next, version = version + 1)
    }

    fun freeze(now: Long): TrainingState {
        require(pending == null) { "提交结果待核实" }
        val body = requireNotNull(active).payload(now)
        return copy(pending = json("id" to UUID.randomUUID().toString(), "body" to body),
            version = version + 1)
    }

    fun settle(id: Long?) = copy(
        active = null, pending = null, result = id, comparison = active?.previousVolume, version = version + 1
    )

    companion object {
        fun decode(raw: String?): TrainingState {
            if (raw == null) return TrainingState()
            val obj = Obj(raw)
            return TrainingState(
                obj.optJSONObject("active")?.let { Workout.read(it) }, obj.optJSONObject("pending"),
                obj.arr("abandoned").objects(), obj.str("result").toLongOrNull(), obj.str("comparison").toDoubleOrNull(), obj.optLong("version")
            )
        }
    }
}

private suspend fun FitApp.readTraining() = TrainingState.decode(load(WORKOUT_STATE))

internal suspend fun FitApp.readWorkout() = workoutLock.withLock { readTraining() }

internal suspend fun FitApp.changeTraining(
    expectedVersion: Long? = null, starting: Boolean = false, map: (TrainingState) -> TrainingState
): TrainingState = workoutLock.withLock {
    val state = readTraining()
    require(expectedVersion == null || state.version == expectedVersion) { "训练已变化，请重新进入" }
    if (starting) check(load("trash.restoring") == null) { "正在恢复其他训练，请先核对回收站" }
    val updated = map(state)
    store(WORKOUT_STATE, updated.encode())
    setPref("activeWorkout", if (updated.active != null) "1" else "")
    updated
}

suspend fun hasWorkout(app: FitApp): Boolean = app.readWorkout().active != null

suspend fun recoverTraining(app: FitApp) {
    workoutLock.withLock {
        val active = app.readTraining().active
        app.setPref("activeWorkout", if (active == null) "" else "1")
    }
    flushWorkouts(app)
}

suspend fun restoreTraining(app: FitApp, raw: Obj) {
    workoutLock.withLock {
        val next = app.readTraining().restore(raw, System.currentTimeMillis())
        app.storeAll(mapOf(WORKOUT_STATE to next.encode(), "trash.received" to null, "trash.restoring" to null))
        app.setPref("activeWorkout", "1")
    }
}

suspend fun flushWorkouts(app: FitApp) = uploadingTrash.withLock {
    while (true) {
        val first = app.readWorkout().abandoned.firstOrNull() ?: break
        val start = first.obj("session").getLong("startedAt")
        try {
            app.post("/trash/sessions", first)
        } catch (c: CancellationException) {
            throw c
        } catch (_: Exception) {
            // 只有此接口按开始时间去重。保留原对象，联网后再补传。
            break
        }
        app.changeTraining { state ->
            state.copy(abandoned = state.abandoned.filterNot { it.obj("session").optLong("startedAt") == start })
        }
    }
}

internal suspend fun FitApp.submitFrozen(frozen: TrainingState): Long {
    val payload = requireNotNull(frozen.pending).getJSONObject("body")
    val response = try {
        post("/workouts", payload) as Obj
    } catch (err: ApiError) {
        // 只有明确拒绝才放开编辑。超时、断流、服务异常均交给用户核实。
        if (err.code in listOf(400, 401, 403, 404, 422)) {
            changeTraining(frozen.version) { it.copy(pending = null, version = it.version + 1) }
        }
        throw err
    }
    val id = response.getLong("id")
    require(id > 0)
    changeTraining(frozen.version) { it.settle(id) }
    return id
}
