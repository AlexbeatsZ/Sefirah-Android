package sefirah.worker

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** Root is used only for launching the bundled starter, which drops to shell before loading ART. */
internal object RootWorkerLauncher {
    data class Result(val launched: Boolean, val retryable: Boolean, val failure: String? = null)

    @RequiresApi(Build.VERSION_CODES.Q)
    fun launch(context: Context, token: String): Result {
        val starter = WorkerStarter.starterFile(context)
        if (!starter.isFile) return Result(false, false, "starter_missing")
        val command = listOf(
            starter.absolutePath,
            "--apk=${context.applicationInfo.sourceDir}",
            "--root-token=$token",
        ).joinToString(" ") { "'${it.replace("'", "'\\''")}'" }
        // Keep only a fixed marker from inside the authorized shell. Never retain su output,
        // the launch token or clipboard data in diagnostics. The helper has its own /dev/null FDs.
        val marker = File.createTempFile("root-launch-", ".status", context.cacheDir)
        try {
            val process = try {
                ProcessBuilder("su", "-c", "printf '$AUTHORIZED_MARKER\\n'; exec $command >/dev/null 2>&1")
                    .redirectErrorStream(true)
                    .redirectOutput(marker)
                    .start()
            } catch (e: IOException) {
                Log.i(TAG, "Root launcher unavailable", e)
                // No su process was created, so retrying cannot repeat an authorization prompt.
                return Result(false, true, "su_process_unavailable")
            }
            return try {
                process.outputStream.close()
                val exited = process.waitFor(25, TimeUnit.SECONDS)
                val authorized = marker.inputStream().use {
                    val bytes = ByteArray(4096)
                    val length = it.read(bytes).coerceAtLeast(0)
                    String(bytes, 0, length, Charsets.UTF_8).lineSequence()
                        .any { line -> line.trim() == AUTHORIZED_MARKER }
                }
                if (!exited) {
                    Log.w(TAG, "Root launcher timed out")
                    classify(exited = false, authorized = authorized)
                } else {
                    val code = process.exitValue()
                    if (code != 0) Log.w(TAG, "Root launcher exited with code $code")
                    classify(exited = true, authorized = authorized, exitCode = code)
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
        } finally {
            marker.delete()
        }
    }

    internal fun classify(exited: Boolean, authorized: Boolean, exitCode: Int? = null): Result = when {
        !exited -> Result(false, authorized, if (authorized) "launcher_timeout" else "authorization_timeout")
        !authorized -> Result(false, false, "authorization_not_confirmed")
        exitCode != 0 -> Result(false, true, "launcher_exit_$exitCode")
        else -> Result(true, true)
    }

    private const val TAG = "RootWorkerLauncher"
    private const val AUTHORIZED_MARKER = "SEFIRAH_ROOT_AUTHORIZED"
}
