package com.fitapp.nativeapp.update

private const val LAST_SUCCESS = "native.updates.success"
private const val LAST_FAILURE = "native.updates.failure"
private const val SHOWN = "native.updates.shown"
internal const val DAY_MS = 24L * 60 * 60 * 1000

/** A quick rotation must not retry a still-running recovery or an unconfirmed write. */
internal class ForegroundReplay {
    private var recovered: Int? = null
    private var running: Int? = null

    suspend fun resume(epoch: Int, recover: suspend () -> Unit, flush: suspend () -> Unit) {
        if (running == epoch) return
        running = epoch
        try {
            if (recovered == epoch) flush()
            else {
                recover() // includes the first, server-deduplicated trash queue flush
                if (running == epoch) recovered = epoch
            }
        } finally {
            if (running == epoch) running = null
        }
    }
}

/** FitApp preferences already include the service and account. Final install checks never use this gate. */
internal class UpdateChecks(
    private val read: (String) -> String,
    private val save: (String, String) -> Unit,
    trustEpoch: Int,
) {
    // Preserve existing prompts in epoch 1. After a trust repair an old, anomalous
    // version code must not suppress the next verified offer. Request limits still apply.
    private val shownKey = if (trustEpoch == 1) SHOWN else "$SHOWN.$trustEpoch"
    class Request(val epoch: Int, var manual: Boolean)

    private var active: Request? = null

    fun begin(epoch: Int, manual: Boolean, now: Long): Request? {
        active?.takeIf { it.epoch == epoch }?.let {
            if (manual) it.manual = true
            return null
        }
        if (!manual && (recent(LAST_SUCCESS, now, DAY_MS) || recent(LAST_FAILURE, now, 30 * 60_000L))) {
            return null
        }
        return Request(epoch, manual).also { active = it }
    }

    private fun recent(key: String, now: Long, duration: Long): Boolean {
        val previous = read(key).toLongOrNull() ?: return false
        return previous > 0 && now - previous in 0 until duration
    }

    fun finish(request: Request, epoch: Int, success: Boolean, now: Long): Boolean {
        if (active !== request || epoch != request.epoch) return false
        active = null
        save(if (success) LAST_SUCCESS else LAST_FAILURE, now.toString())
        return true
    }

    fun cancel() { active = null }

    // A renewal changes the sequence and expiry but never the version code.
    fun unseen(code: Long) = code > (read(shownKey).toLongOrNull() ?: 0)

    fun shown(code: Long) {
        if (unseen(code)) save(shownKey, code.toString())
    }
}
