package sefirah.worker

import org.junit.Assert.*
import org.junit.Test

class RootWorkerLauncherTest {
    @Test fun successfulExitWithoutAuthorizationIsNeverRetried() {
        val result = RootWorkerLauncher.classify(true, false, 0)
        assertFalse(result.launched)
        assertFalse(result.retryable)
        assertEquals("authorization_not_confirmed", result.failure)
    }

    @Test fun deniedOrUnansweredAuthorizationDoesNotRepeatThePrompt() {
        assertFalse(RootWorkerLauncher.classify(true, false, 1).retryable)
        val timeout = RootWorkerLauncher.classify(false, false)
        assertFalse(timeout.retryable)
        assertEquals("authorization_timeout", timeout.failure)
    }

    @Test fun confirmedAuthorizedLauncherFailureAndTimeoutCanRecover() {
        val failure = RootWorkerLauncher.classify(true, true, 7)
        assertFalse(failure.launched)
        assertTrue(failure.retryable)
        assertEquals("launcher_exit_7", failure.failure)
        val timeout = RootWorkerLauncher.classify(false, true)
        assertTrue(timeout.retryable)
        assertEquals("launcher_timeout", timeout.failure)
    }

    @Test fun authorizedSuccessfulLaunchCanWaitForWorkerRegistration() {
        val result = RootWorkerLauncher.classify(true, true, 0)
        assertTrue(result.launched)
        assertTrue(result.retryable)
        assertNull(result.failure)
    }
}
