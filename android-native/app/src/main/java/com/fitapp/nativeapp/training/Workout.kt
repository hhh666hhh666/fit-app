package com.fitapp.nativeapp

import java.util.Locale
import kotlin.math.roundToInt

internal val muscleNames = linkedMapOf(
    "chest" to "胸", "back" to "背", "leg" to "腿", "shoulder" to "肩",
    "arm" to "手臂", "core" to "核心", "cardio" to "有氧"
)

internal fun workoutMinutes(seconds: Int) = (seconds / 60.0).roundToInt()

internal fun workoutClock(seconds: Int): String = if (seconds >= 3600)
    String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
else String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60)

internal fun workoutDate(raw: String) = raw.replace('T', ' ').take(16)
internal fun volumeText(amount: Double) = String.format(Locale.US, "%,.0f", amount)
internal fun cycleLabel(number: Int?) = number?.let { ('A' + it - 1).toString() }.orEmpty()

// Normalize server numbers only. A draft may intentionally end in a decimal point or zero.
private fun String.apiWeight() = if (matches(Regex("""\d+\.0+"""))) substringBefore('.') else this

internal data class Lift(
    val weight: String = "", val reps: String = "", val floors: String = "",
    val done: Boolean = false, val at: Long? = null, val seconds: Int? = null, val pr: Boolean = false,
    val durationEdit: String? = null
) {
    fun reset() = copy(done = false, at = null, seconds = null, pr = false, durationEdit = null)

    fun display(stairs: Boolean): String = when {
        stairs -> if (floors.isEmpty()) "—" else "$floors 层"
        weight.isEmpty() && reps.isEmpty() -> "—"
        else -> (if (weight.toDoubleOrNull() == 0.0) "自重" else "${weight.ifEmpty { "–" }} kg") +
            " × ${reps.ifEmpty { "–" }}"
    }

    fun validate(stairs: Boolean, target: Boolean = false) {
        if (stairs) {
            if (!target || floors.isNotBlank()) require((floors.toIntOrNull() ?: -1) in
                (if (target) 1..51102 else 0..51102)) { "请填写有效层数" }
        } else {
            if (!target || weight.isNotBlank()) {
                val kg = weight.toDoubleOrNull()
                require(kg != null && kg.isFinite() && kg >= 0 && (!target || kg <= 999.99)) {
                    "请填写有效重量，自重填 0"
                }
            }
            if (!target || reps.isNotBlank()) require((reps.toIntOrNull() ?: 0) in
                (if (target) 1..100 else 1..Int.MAX_VALUE)) { "请填写有效次数" }
        }
        require(seconds == null || seconds >= 0) { "请填写有效用时" }
    }

    fun payload(stairs: Boolean, target: Boolean = false): Obj {
        validate(stairs, target)
        return if (target) json(
            "weight" to weight.toDoubleOrNull().takeUnless { stairs },
            "reps" to reps.toIntOrNull().takeUnless { stairs },
            "floors" to floors.toIntOrNull().takeIf { stairs }
        ) else json(
            "weight" to if (stairs) 0.0 else weight.toDouble(),
            "reps" to if (stairs) 1 else reps.toInt(),
            "floors" to floors.toIntOrNull().takeIf { stairs },
            "durationSec" to seconds
        )
    }

    fun snapshot() = json(
        "w" to weight, "r" to reps, "f" to floors, "done" to done, "doneAt" to at, "dur" to seconds
    )

    companion object {
        fun read(o: Obj) = Lift(o.str("w"), o.str("r"), o.str("f"), o.getBoolean("done"),
            o.str("doneAt").toLongOrNull(), o.str("dur").toIntOrNull())
        fun fromApi(o: Obj, done: Boolean = false) = Lift(o.str("weight").apiWeight(), o.str("reps"),
            o.str("floors"), done, seconds = o.str("durationSec").toIntOrNull(), pr = o.optBoolean("pr"))
    }
}

internal data class Move(
    val id: Long?, val name: String, val muscle: String,
    val metric: String = "", val circuit: Int? = null,
    val sets: List<Lift> = listOf(Lift()), val goal: String = "",
    val last: String = "", val sourceIndex: Int? = null,
    val targetSets: Int? = null, val targetReps: Int? = null, val targetWeight: Double? = null
) {
    val stairs get() = metric == "floors"
    val cardio get() = muscle == "cardio" || muscle == "有氧" || stairs
    val muscleLabel get() = muscleNames[muscle] ?: muscle
    val completed get() = sets.count { it.done }

    fun targets(): String {
        if (sets.isEmpty()) return "未设目标"
        fun describe(values: List<String>, unit: String): String {
            if (values.all { it.isEmpty() }) return ""
            val one = values.distinct().size == 1
            if (one && unit == "kg" && values.first().toDoubleOrNull() == 0.0) return " · 自重"
            val text = if (one) values.first() else values.joinToString("/") { it.ifBlank { "–" } }
            return " · $text $unit"
        }
        return "目标 ${sets.size} 组" + when {
            stairs -> describe(sets.map { it.floors }, "层")
            cardio -> ""
            else -> describe(sets.map { it.reps }, "次") + describe(sets.map { it.weight }, "kg")
        }
    }

    fun asSessionMove() = copy(sets = sets.ifEmpty { listOf(Lift()) }, goal = targets(), sourceIndex = null,
        targetSets = sets.size.takeIf { it > 0 } ?: targetSets)
    fun toPlan() = json("exerciseId" to requireNotNull(id), "circuitNo" to circuit,
        "sets" to sets.map { it.payload(stairs, target = true) })
    fun snapshot() = json(
        "exerciseId" to id, "name" to name, "muscle" to muscleLabel, "metric" to metric, "last" to last,
        "goal" to goal, "targetSets" to targetSets, "targetReps" to targetReps, "targetWeight" to targetWeight,
        "circuitNo" to circuit, "sets" to sets.map { it.snapshot() }
    )

    companion object {
        fun exercise(o: Obj) = Move(o.getLong("id"), o.getString("name"), o.str("muscle"), o.str("metric"))
        fun plan(o: Obj): Move = Move(
            o.getLong("exerciseId"), o.getString("name"), o.str("muscle"), o.str("metric"),
            o.str("circuitNo").toIntOrNull(),
            o.arr("sets").objects().map {
                Lift.fromApi(it).copy(
                    weight = it.str("weight", o.str("targetWeight")).apiWeight(),
                    reps = it.str("reps", o.str("targetReps"))
                )
            },
            targetSets = o.str("targetSets").toIntOrNull(), targetReps = o.str("targetReps").toIntOrNull(),
            targetWeight = o.str("targetWeight").toDoubleOrNull()
        )
        fun history(o: Obj) = Move(
            o.str("exerciseId").toLongOrNull(), o.getString("name"),
            if (o.optBoolean("cardio")) "cardio" else "", o.str("metric"),
            sets = o.arr("sets").objects().map { Lift.fromApi(it, done = true) }
        )
        fun read(o: Obj): Move {
            val list = o.getJSONArray("sets")
            val muscle = o.str("muscle")
            return Move(
                o.str("exerciseId").toLongOrNull(), o.getString("name"),
                muscleNames.entries.find { it.value == muscle }?.key ?: muscle, o.str("metric"),
                o.str("circuitNo").toIntOrNull(), List(list.length()) { Lift.read(list.getJSONObject(it)) },
                o.str("goal"), o.str("last"), targetSets = o.str("targetSets").toIntOrNull(),
                targetReps = o.str("targetReps").toIntOrNull(), targetWeight = o.str("targetWeight").toDoubleOrNull()
            ).also { require(it.sets.isNotEmpty() && (it.circuit == null || it.circuit in 1..9)) }
        }
    }
}

/** 撤销只插回删除的输入，不覆盖用户在其他组上继续录入的内容。 */
internal data class RemovedSet(val index: Int, val lift: Lift, val completedBefore: Int) {
    fun restore(move: Move): Move {
        // 回收站可能恢复出非连续完成的组，未经操作时应精确还原原来的顺序。
        val afterDone = if (move.completed > completedBefore) move.sets.indexOfLast { it.done } + 1 else 0
        val position = index.coerceIn(afterDone, move.sets.size)
        return move.copy(sets = move.sets.toMutableList().apply { add(position, lift) })
    }
}

internal fun <T> List<T>.changing(index: Int, item: T) = toMutableList().also { it[index] = item }.toList()

internal fun List<Move>.renumber(): List<Move> {
    val numbers = mutableMapOf<Int, Int>()
    return map { move -> move.copy(circuit = move.circuit?.let { numbers.getOrPut(it) { numbers.size + 1 } }) }
}

internal data class WorkoutPause(val from: Long, val to: Long? = null)

internal data class Workout(
    val title: String, val startedAt: Long, val blocks: List<Move>,
    val planId: Long? = null, val current: Int = 0,
    val kcal: String = "", val pauses: List<WorkoutPause> = emptyList(),
    val clockWarning: Boolean = false, val previousVolume: Double? = null
) {
    val block get() = blocks[current]
    val paused get() = pauses.lastOrNull()?.let { it.to == null } == true
    val doneCount get() = blocks.sumOf { it.completed }
    val lastTime get() = maxOf(startedAt, blocks.maxOfOrNull { b -> b.sets.maxOfOrNull { it.at ?: 0 } ?: 0 } ?: 0,
        pauses.lastOrNull()?.let { it.to ?: it.from } ?: 0)
    val volume get() = blocks.filterNot { it.cardio }.sumOf { b ->
        b.sets.filter { it.done }.sumOf { (it.weight.toDoubleOrNull() ?: 0.0) * (it.reps.toIntOrNull() ?: 0) }
    }
    val floors get() = blocks.filter { it.stairs }.sumOf { b ->
        b.sets.filter { it.done }.sumOf { it.floors.toIntOrNull() ?: 0 }
    }

    fun pauseAt(now: Long) = copy(pauses = if (paused)
        pauses.dropLast(1) + pauses.last().copy(to = now) else pauses + WorkoutPause(now))

    private fun elapsed(from: Long, now: Long): Long {
        val paused = pauses.sumOf { p ->
            (minOf(now, p.to ?: now) - maxOf(from, p.from)).coerceAtLeast(0L)
        }
        return (now - from - paused).coerceAtLeast(0L)
    }
    fun seconds(now: Long) = (elapsed(startedAt, now) / 1000).toInt()

    // 轮次优先，再按动作出现顺序。组数少的动作在后续轮次自动跳过。
    private fun pending(index: Int): Sequence<Pair<Int, Int>> = sequence {
        val no = blocks[index].circuit
        val group = blocks.indices.filter { i -> i == index || no != null && blocks[i].circuit == no }
        for (round in 0 until group.maxOf { blocks[it].sets.size }) {
            for (i in group) if (blocks[i].sets.getOrNull(round)?.done == false) yield(i to round)
        }
    }

    val allSetsDone get() = doneCount > 0 && blocks.all { it.sets.all(Lift::done) }

    fun next(index: Int = current): Pair<Int, Int>? = pending(index).firstOrNull()

    fun circuitHint(index: Int = current): String? {
        val move = blocks[index]
        val number = move.circuit ?: return null
        val prefix = "循环 ${cycleLabel(number)} · "
        val remaining = pending(index).take(2).toList()
        fun describe(step: Pair<Int, Int>) = "${blocks[step.first].name} 第 ${step.second + 1} 组"
        val first = remaining.firstOrNull()
        if (first != null && first.first != index) return prefix + "轮到 ${describe(first)}"
        val rounds = blocks.filter { it.circuit == number }.maxOf { it.sets.size }
        val round = first?.let { it.second + 1 } ?: move.sets.size
        val tail = remaining.getOrNull(1)?.let { "下一组 ${describe(it)}" } ?: "循环已走完"
        return prefix + "第 $round/$rounds 轮 · $tail"
    }

    fun replace(move: Move) = copy(blocks = blocks.changing(current, move))
    fun complete(index: Int, now: Long): Workout {
        require(!paused && next() == (current to index)) { "请按顺序完成" }
        val lift = block.sets[index]
        lift.validate(block.stairs)
        val last = blocks.maxOfOrNull { move -> move.sets.maxOfOrNull { it.at ?: 0L } ?: 0L } ?: 0L
        val duration = (elapsed(maxOf(startedAt, last), now) / 1000.0).roundToInt()
        val done = lift.copy(done = true, at = now, seconds = duration)
        val saved = replace(block.copy(sets = block.sets.changing(index, done)))
        val nextMove = saved.next()?.first ?: (1..blocks.size).firstNotNullOfOrNull { step ->
            saved.next((current + step) % blocks.size)?.first
        }
        return saved.copy(current = nextMove ?: current)
    }

    fun undo(index: Int): Workout {
        require(!paused && block.sets[index].done)
        return replace(block.copy(sets = block.sets.mapIndexed { i, row -> if (i >= index) row.reset() else row }))
    }

    fun edit(newTitle: String, moves: List<Move>): Workout {
        require(!paused && newTitle.isNotBlank() && moves.isNotEmpty()) { "请填写名称并保留一个动作" }
        val retained = moves.associateBy { it.sourceIndex }
        blocks.forEachIndexed { i, old ->
            val completed = old.sets.filter { it.done }
            require(completed.isEmpty() || retained[i]?.sets?.filter { it.done } == completed) { "已完成的组不能移除" }
        }
        val newIndex = moves.indexOfFirst { it.sourceIndex == current }
        return copy(title = newTitle.trim(), current = if (newIndex >= 0) newIndex else minOf(current, moves.lastIndex),
            blocks = moves.renumber().map { move ->
                require(move.sets.isNotEmpty()) { "每个动作至少保留一组" }
                val source = move.sourceIndex?.let { blocks[it] }
                if (source != null && source.sets == move.sets) source.copy(circuit = move.circuit)
                else move.asSessionMove()
            })
    }

    fun snapshot() = json("v" to 1, "startedAt" to startedAt, "planId" to planId,
        "title" to title, "blocks" to blocks.map { it.snapshot() }, "current" to current,
        "pauses" to pauses.map { json("from" to it.from, "to" to it.to) },
        "calories" to kcal, "clockWarning" to clockWarning, "previousVolume" to previousVolume)

    fun payload(now: Long): Obj {
        require(doneCount > 0) { "没有已完成组" }
        val calories = kcal.toIntOrNull()
        require(kcal.isBlank() || calories != null && calories in 0..99999) { "请检查本次消耗" }
        return json("title" to title.trim(), "planId" to planId, "durationSec" to seconds(now),
            "calories" to calories, "blocks" to blocks.filter { it.completed > 0 }.map { b ->
                json("exerciseId" to b.id, "name" to b.name,
                    "sets" to b.sets.filter { it.done }.map { it.payload(b.stairs) })
            })
    }

    companion object {
        fun read(o: Obj): Workout {
            require(o.getInt("v") == 1) { "暂不支持此训练格式" }
            val list = o.getJSONArray("blocks")
            val blocks = List(list.length()) { Move.read(list.getJSONObject(it)) }
            val current = o.getInt("current")
            val pauses = if (o.has("pauses")) o.getJSONArray("pauses") else Arr()
            return Workout(o.getString("title"), o.getLong("startedAt"), blocks,
                o.str("planId").toLongOrNull(), current, o.str("calories"),
                List(pauses.length()) { i ->
                    val p = pauses.getJSONObject(i)
                    WorkoutPause(p.getLong("from"), p.str("to").toLongOrNull())
                }, o.optBoolean("clockWarning"), o.str("previousVolume").toDoubleOrNull()).also {
                require(current in blocks.indices && it.startedAt > 0) { "训练快照无效" }
            }
        }
    }
}
