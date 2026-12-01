package sefirah.worker

import org.junit.Assert.*
import org.junit.Test

class ClipboardWorkerSessionTest {
    @Test fun rootRequiresAnActiveOptIn() {
        val session = ClipboardWorkerSession()
        assertNull(session.begin(session.mode))
        session.update(true, false)
        assertNull(session.begin(session.mode))
        session.update(false, true)
        assertFalse(session.mode.preferRoot)
        assertNull(session.begin(session.mode))
    }

    @Test fun disablingWhileAuthorizationIsOpenRejectsTheLateWorker() {
        val session = rootSession()
        val launch = session.begin(session.mode)!!
        session.update(false, false)
        assertTrue(launch.registered.isCompleted)
        assertFalse(session.accept(launch.token))
        session.finish(launch, false)
        assertNull(session.begin(session.mode))
    }

    @Test fun oldCompletionCannotDisableANewerLaunch() {
        val session = rootSession()
        val old = session.begin(session.mode)!!
        session.update(false, false)
        session.update(true, true)
        val next = session.begin(session.mode)!!
        session.finish(old, false)
        assertFalse(session.accept(old.token))
        assertTrue(session.accept(next.token))
        session.finish(next, true)
        assertNotNull(session.begin(session.mode))
    }

    @Test fun grantFailureFallsBackWithoutRepeatedPrompts() {
        val session = rootSession()
        val launch = session.begin(session.mode)!!
        session.finish(launch, false)
        assertNull(session.begin(session.mode))
        assertFalse(session.accept(launch.token))
        assertFalse(session.update(true, true))
        assertNull(session.begin(session.mode))
        session.update(true, false)
        session.update(true, true)
        assertNotNull(session.begin(session.mode))
    }

    @Test fun tokenIsSingleUseAndAWrongTokenDoesNotConsumeIt() {
        val session = rootSession()
        val launch = session.begin(session.mode)!!
        assertNull(session.begin(session.mode))
        assertFalse(session.accept("unrelated"))
        assertTrue(session.accept(launch.token))
        assertTrue(launch.registered.isCompleted)
        assertFalse(session.accept(launch.token))
    }

    @Test fun transientStartupFailuresBackOffAndStopAfterFourAttempts() {
        var now = 0L
        val session = ClipboardWorkerSession { now }.apply { update(true, true) }
        for (wait in listOf(5_000L, 15_000L, 45_000L)) {
            val launch = session.begin(session.mode)!!
            session.finish(launch, false, retryable = true)
            assertFalse(session.accept(launch.token))
            assertEquals(wait, session.retryDelayMs())
            assertNull(session.begin(session.mode))
            now += wait - 1
            assertNull(session.begin(session.mode))
            now++
        }
        val last = session.begin(session.mode)!!
        session.finish(last, false, retryable = true)
        assertNull(session.retryDelayMs())
        now += 1_000_000
        assertNull(session.begin(session.mode))
    }

    @Test fun successfulRetryUsesANewSingleUseToken() {
        var now = 0L
        val session = ClipboardWorkerSession { now }.apply { update(true, true) }
        val first = session.begin(session.mode)!!
        session.finish(first, false, retryable = true)
        now = 5_000
        val retry = session.begin(session.mode)!!
        assertNotEquals(first.token, retry.token)
        assertFalse(session.accept(first.token))
        assertTrue(session.accept(retry.token))
        session.finish(retry, true)
        assertNull(session.retryDelayMs())
    }

    @Test fun denialAfterTransientFailureCancelsAllAutomaticRetries() {
        var now = 0L
        val session = ClipboardWorkerSession { now }.apply { update(true, true) }
        val first = session.begin(session.mode)!!
        session.finish(first, false, retryable = true)
        now = 5_000
        session.finish(session.begin(session.mode)!!, false)
        assertNull(session.retryDelayMs())
        now += 1_000_000
        assertNull(session.begin(session.mode))
    }

    @Test fun optOutDuringBackoffCancelsRetryAndRejectsOldToken() {
        val session = rootSession()
        val first = session.begin(session.mode)!!
        session.finish(first, false, retryable = true)
        session.update(true, false)
        assertNull(session.retryDelayMs())
        assertNull(session.begin(session.mode))
        assertFalse(session.accept(first.token))
    }

    @Test fun rapidWorkerCrashesAreBoundedButStableWorkersGetAFreshBudget() {
        var now = 0L
        val session = ClipboardWorkerSession { now }.apply { update(true, true) }
        repeat(4) {
            val launch = session.begin(session.mode)!!
            assertTrue(session.accept(launch.token))
            session.finish(launch, true)
            if (it < 3) {
                session.workerDied()
                assertNull(session.begin(session.mode))
                now += session.retryDelayMs()!!
            }
        }
        // The fourth worker survives a minute. Its death must not latch root off forever.
        now += 60_000
        session.workerDied()
        assertEquals(5_000L, session.retryDelayMs())
        now += 5_000
        val recovered = session.begin(session.mode)!!
        assertTrue(session.accept(recovered.token))
        session.finish(recovered, true)
        repeat(4) {
            session.workerDied()
            val wait = session.retryDelayMs()
            if (it < 3) {
                assertNotNull(wait)
                now += wait!!
                val next = session.begin(session.mode)!!
                assertTrue(session.accept(next.token))
                session.finish(next, true)
            } else {
                assertNull(wait)
                assertNull(session.begin(session.mode))
            }
        }
    }

    @Test fun staleTransientFailureCannotScheduleARetryInANewerSession() {
        val session = rootSession()
        val first = session.begin(session.mode)!!
        session.update(false, false)
        session.update(true, true)
        val next = session.begin(session.mode)!!
        session.finish(first, false, retryable = true)
        assertNull(session.retryDelayMs())
        assertTrue(session.accept(next.token))
    }

    private fun rootSession() = ClipboardWorkerSession().apply { update(true, true) }
}
