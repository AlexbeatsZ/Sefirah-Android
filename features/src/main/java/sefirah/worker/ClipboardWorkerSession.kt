package sefirah.worker

import kotlinx.coroutines.CompletableDeferred
import java.util.UUID

/** Access is guarded by WorkerManager's lock; each setting change invalidates outstanding launches. */
internal class ClipboardWorkerSession(
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    data class Mode(val enabled: Boolean, val preferRoot: Boolean)
    data class Launch(val mode: Mode, val token: String, val registered: CompletableDeferred<Unit>)

    @Volatile var mode = Mode(false, false)
        private set
    private var pending: Launch? = null
    private var attempts = 0
    private var blocked = false
    private var retryAt: Long? = null
    private var readySince: Long? = null

    fun update(enabled: Boolean, preferRoot: Boolean): Boolean {
        val next = Mode(enabled, enabled && preferRoot)
        if (mode == next) return false
        mode = next
        attempts = 0
        blocked = false
        retryAt = null
        readySince = null
        pending?.registered?.complete(Unit)
        pending = null
        return true
    }

    fun begin(current: Mode): Launch? {
        if (current !== mode || !current.enabled || !current.preferRoot || blocked ||
            attempts >= MAX_ATTEMPTS || pending != null || retryAt?.let { now() < it } == true) return null
        attempts++
        retryAt = null
        return Launch(current, UUID.randomUUID().toString(), CompletableDeferred()).also { pending = it }
    }

    fun accept(token: String): Boolean {
        val launch = pending ?: return false
        if (launch.mode !== mode || launch.token != token) return false
        pending = null
        launch.registered.complete(Unit)
        return true
    }

    fun finish(launch: Launch, registered: Boolean, retryable: Boolean = false) {
        if (pending === launch) pending = null
        if (mode !== launch.mode) return
        if (registered) {
            readySince = now()
        } else if (retryable) {
            scheduleRetry()
        } else {
            // A denied/unconfirmed authorization must not keep reopening the root prompt.
            blocked = true
            retryAt = null
        }
    }

    fun workerDied() {
        if (!mode.enabled || !mode.preferRoot) return
        if (readySince?.let { now() - it >= STABLE_WORKER_MS } == true) attempts = 0
        readySince = null
        scheduleRetry()
    }

    fun retryDelayMs(): Long? = retryAt?.takeIf {
        mode.enabled && mode.preferRoot && !blocked && attempts < MAX_ATTEMPTS
    }?.let { (it - now()).coerceAtLeast(0) }

    private fun scheduleRetry() {
        retryAt = if (!blocked && attempts < MAX_ATTEMPTS)
            now() + RETRY_DELAYS_MS[attempts.coerceAtLeast(1) - 1] else null
    }

    companion object {
        private const val MAX_ATTEMPTS = 4
        private const val STABLE_WORKER_MS = 60_000L
        private val RETRY_DELAYS_MS = longArrayOf(5_000, 15_000, 45_000)
    }
}
