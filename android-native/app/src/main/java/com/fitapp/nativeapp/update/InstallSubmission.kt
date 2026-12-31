package com.fitapp.nativeapp.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import java.util.concurrent.atomic.AtomicReference

/** One submission per install. Only the decision crosses threads. Main owns the
 * writer and confirmation permission. Restored sessions have no right to submit. */
internal class InstallSubmission(private var writer: Job? = null) {
    private enum class Decision { PREPARING, AUTHORIZED, REVOKED, SUBMIT }
    private val decision = AtomicReference(if (writer != null) Decision.PREPARING else Decision.REVOKED)

    val writing get() = writer != null
    var permission: (() -> Boolean)? = null
        private set
    var cancelRequested = false
        private set

    fun pause(): Boolean {
        // Once the confirmation page is launched it owns the user's decision.
        if (!writing && permission == null) return false
        cancel()
        return true
    }

    fun cancel() {
        val revoked = decision.compareAndSet(Decision.PREPARING, Decision.REVOKED) ||
            decision.compareAndSet(Decision.AUTHORIZED, Decision.REVOKED)
        permission = null
        cancelRequested = true
        // If submit won, only request abandonment and reconciliation. Do not
        // interrupt the Binder call or report a completed cancellation.
        if (revoked) writer?.cancel()
    }

    fun writerFinished(success: Boolean) {
        writer = null
        if (!success) cancel()
    }

    fun takePermission(): (() -> Boolean)? = permission.also { permission = null }

    suspend fun authorize(
        checkpoint: () -> Unit,
        revalidate: suspend () -> Unit,
        markCommitting: suspend () -> Unit,
        canConfirm: () -> Boolean,
    ) {
        checkpoint()
        revalidate()
        checkpoint()
        markCommitting()
        checkpoint()
        if (!decision.compareAndSet(Decision.PREPARING, Decision.AUTHORIZED)) throw CancellationException()
        permission = canConfirm
    }

    fun commit(operation: () -> Unit) {
        // The same atomic transition orders Main's cancellation and IO's single
        // commit. No suspension or further cancellation check after winning.
        if (!decision.compareAndSet(Decision.AUTHORIZED, Decision.SUBMIT)) throw CancellationException()
        operation()
    }
}
