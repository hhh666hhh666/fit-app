package com.fitapp.nativeapp

// 只检查从回收站领取的原文。JSONObject.getInt/getBoolean 会静默转换小数、字符串等错误类型。
private fun Obj.integer(key: String, min: Long = 0L, max: Long = Long.MAX_VALUE): Long {
    val number = get(key)
    require(number is Number)
    return requireNotNull(number.toString().toLongOrNull()).also { require(it in min..max) }
}

private fun Obj.textField(key: String, optional: Boolean = false): String {
    if (optional && !has(key)) return ""
    val value = get(key)
    require(value is String)
    return value
}

internal fun restoredWorkout(raw: Obj, now: Long): Workout {
    val dropped = raw.integer("abandonedAt", min = 1L)
    val session = raw.getJSONObject("session")
    require(session.integer("v") == 1L) { "暂不支持此训练格式" }
    session.integer("startedAt", min = 1L)
    session.integer("current", max = Int.MAX_VALUE.toLong())
    require(session.textField("title").isNotBlank())
    session.textField("calories", optional = true)
    if (!session.isNull("planId")) session.integer("planId", min = 1L)
    if (session.has("pauses")) {
        val pauses = session.getJSONArray("pauses")
        repeat(pauses.length()) { index ->
            val p = pauses.getJSONObject(index)
            p.integer("from", min = 1L)
            if (!p.isNull("to")) p.integer("to", min = 1L)
            else require(index == pauses.length() - 1)
        }
    }
    val blocks = session.getJSONArray("blocks")
    repeat(blocks.length()) { i ->
        val block = blocks.getJSONObject(i)
        require(block.textField("name").isNotBlank())
        block.textField("muscle")
        block.textField("metric", optional = true)
        if (!block.isNull("exerciseId")) block.integer("exerciseId", min = 1L)
        if (!block.isNull("circuitNo")) block.integer("circuitNo", 1, 9)
        val sets = block.getJSONArray("sets")
        repeat(sets.length()) { j ->
            val row = sets.getJSONObject(j)
            row.textField("w")
            row.textField("r")
            row.textField("f", optional = true)
            require(row.get("done") is Boolean)
            if (!row.isNull("doneAt")) row.integer("doneAt", min = 1L)
            if (!row.isNull("dur")) row.integer("dur", max = Int.MAX_VALUE.toLong())
        }
    }
    val old = Workout.read(session)
    old.blocks.forEach { move ->
        move.sets.filter { it.done }.forEach { it.validate(move.stairs) }
    }
    return if (old.paused) old else old.copy(pauses = old.pauses + WorkoutPause(dropped, now))
}
