package org.lineageos.pcterminal.store

import android.content.Context
import android.system.Os
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.lineageos.pcterminal.DaemonConnection
import org.lineageos.pcterminal.core.DaemonResult
import org.lineageos.pcterminal.core.Shell
import org.lineageos.pcterminal.core.flatpak.FlatpakScripts
import org.lineageos.pcterminal.core.flatpak.FlatpakTask
import org.lineageos.pcterminal.findDnsServers
import org.lineageos.pcterminal.findVpnNetwork

/** What a script printed and the status its exit mark gave (null: it was cut short). */
data class TaskOutput(val status: Int?, val output: String) {
    val isOk: Boolean get() = status == 0
}

/**
 * Runs the store's scripts in a container through pc-containerd: `start` with the current network first (as
 * PcWayland's LaunchActivity does: the container may be stopped or on an older network), then `exec` on a pty as
 * the task says, and reads the pty until the command ends. Blocks: call it off the main thread.
 */
class FlatpakRunner(private val context: Context) {
    /** [onOutput] gets the end of the output after every read. */
    fun run(container: String, task: FlatpakTask, onOutput: (String) -> Unit = {}): DaemonResult<TaskOutput> {
        val opened = DaemonConnection.withClient { client ->
            val started = client.start(container, findDnsServers(context), findVpnNetwork(context))
            if (started is DaemonResult.Failed) return@withClient DaemonResult.Failed<Shell<FileDescriptor>>(started.error)
            client.openShell(container, ROWS, COLS, asRoot = task.isRoot, argv = FlatpakScripts.argvOf(task.script))
        }
        val shell = (opened as? DaemonResult.Ok)?.value ?: return DaemonResult.Failed((opened as DaemonResult.Failed).error)
        val output = readAll(shell, onOutput)
        return DaemonResult.Ok(TaskOutput(FlatpakScripts.findExitStatus(output), FlatpakScripts.stripMark(output)))
    }

    private fun readAll(shell: Shell<FileDescriptor>, onOutput: (String) -> Unit): String {
        val output = StringBuilder()
        val buffer = ByteArray(BUFFER)
        try {
            FileInputStream(shell.pty).use { input ->
                while (true) {
                    val n = readSome(input, buffer)
                    if (n < 0) break
                    output.append(String(buffer, 0, n, Charsets.UTF_8))
                    if (output.length > MAX_OUTPUT) output.delete(0, output.length - MAX_OUTPUT)
                    onOutput(output.substring(maxOf(0, output.length - TAIL)))
                }
            }
        } finally {
            runCatching { Os.close(shell.pty) }
        }
        return output.toString()
    }

    // EIO is the end: the command ended and the terminal hung up.
    private fun readSome(input: FileInputStream, buffer: ByteArray): Int = try {
        input.read(buffer)
    } catch (e: InterruptedIOException) {
        throw e
    } catch (e: IOException) {
        -1
    }

    private companion object {
        const val BUFFER = 16 * 1024
        const val MAX_OUTPUT = 1024 * 1024

        /** What the progress callback gets: the end of the output, where the latest progress line is. */
        const val TAIL = 4096

        // Wide enough that flatpak's lines are not wrapped.
        const val ROWS = 50
        const val COLS = 200
    }
}
