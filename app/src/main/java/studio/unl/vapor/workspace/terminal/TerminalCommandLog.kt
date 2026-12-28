// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import com.pencilcore.vapor.android.TerminalExecOutcome
import java.util.UUID

/**
 * One command executed through the terminal tool driver.
 *
 * `status` follows [TerminalExecOutcome.status]: running / exited / failed / timed_out /
 * cancelled / error. `stdout` and `stderr` hold the captured output for the terminal page list.
 */
internal data class TerminalCommandRecord(
    val id: String,
    val command: String,
    val sessionId: String?,
    val status: String,
    val exitCode: Int? = null,
    val stdout: String = "",
    val stderr: String = "",
    val message: String = "",
    val startedAt: Long,
    val finishedAt: Long? = null,
)

/**
 * In-memory log of terminal-tool commands for the workspace terminal page.
 *
 * Engine writes happen on IO threads; the list is held in Compose snapshot state so the terminal
 * panel recomposes on start/finish. Records are kept for the lifetime of the workspace session.
 */
internal class TerminalCommandLog {
    private val recordsState = mutableStateOf<List<TerminalCommandRecord>>(emptyList())
    val records: List<TerminalCommandRecord> get() = recordsState.value

    @Synchronized
    fun start(command: String, sessionId: String?): String {
        val id = "cmd_" + UUID.randomUUID().toString().replace("-", "").take(8)
        val record = TerminalCommandRecord(
            id = id,
            command = command,
            sessionId = sessionId,
            status = "running",
            startedAt = System.currentTimeMillis(),
        )
        recordsState.value = recordsState.value + record
        return id
    }

    @Synchronized
    fun finish(id: String, outcome: TerminalExecOutcome) {
        val finishedAt = System.currentTimeMillis()
        recordsState.value = recordsState.value.map { record ->
            if (record.id != id) return@map record
            record.copy(
                status = outcome.status,
                exitCode = outcome.exitCode,
                stdout = outcome.stdout,
                stderr = outcome.stderr,
                message = outcome.message,
                finishedAt = finishedAt,
            )
        }
    }
}
