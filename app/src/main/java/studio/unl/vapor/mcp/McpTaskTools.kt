// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import com.pencilcore.vapor.mcp.McpToolDef
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.PlannedTaskTurnResult

/**
 * full 档专属的 vapor_task 系列工具：
 * - vapor_task：把一条自然语言任务交给 Vapor 自己的 Agent 循环，在独立会话「MCP 任务 · <摘要>」里执行；
 * - vapor_task_status：查询任务状态 / 取最终回复；
 * - vapor_task_cancel：取消运行中的任务。
 * 同一时刻只允许 1 个外部任务在跑（再提交返回 BUSY）；超时未完成返回 running + task_id，可续查。
 */
class McpTaskTools(private val vmProvider: () -> ChatViewModel?) {
    private class TaskRecord(
        val id: String,
        val task: String,
        val createdAt: Long,
        @Volatile var conversationId: String = "",
        @Volatile var status: String = STATUS_RUNNING,
        @Volatile var reply: String = "",
        @Volatile var error: String? = null,
        @Volatile var steps: Int = 0,
        @Volatile var cancelRequested: Boolean = false,
    )

    private val lock = Any()
    private val records = LinkedHashMap<String, TaskRecord>()
    private var activeId: String? = null

    fun defs(): List<McpToolDef> = listOf(
        McpToolDef(
            name = VAPOR_TASK,
            description = "Hand a natural-language task to Vapor's own on-device Agent loop. " +
                "It runs in a visible Vapor conversation titled 'MCP 任务 · <summary>' (user can inspect/continue it), " +
                "may operate virtual displays and other tools allowed by the current access level. " +
                "Returns {status, task_id, conversation_id, reply, steps, error?}; if still running after timeout_ms, " +
                "status is 'running' and you can poll with vapor_task_status or stop it with vapor_task_cancel. " +
                "Only one external task can run at a time.",
            inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("task", buildJsonObject {
                        put("type", "string")
                        put("description", "The task for Vapor to complete, in natural language.")
                    })
                    put("timeout_ms", buildJsonObject {
                        put("type", "integer")
                        put("description", "How long to wait before returning status=running. Default 60000, max 300000.")
                    })
                    put("new_conversation", buildJsonObject {
                        put("type", "boolean")
                        put("description", "Always true in this version: each task gets its own conversation.")
                    })
                })
                put("required", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("task"))))
            },
        ),
        McpToolDef(
            name = VAPOR_TASK_STATUS,
            description = "Check the status / final reply of a vapor_task started earlier. " +
                "Returns {status, task_id, conversation_id, reply, steps, error?}. When finished, reading status returns the final redacted reply.",
            inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("task_id", buildJsonObject {
                        put("type", "string")
                        put("description", "The task_id returned by vapor_task.")
                    })
                })
                put("required", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("task_id"))))
            },
        ),
        McpToolDef(
            name = VAPOR_TASK_CANCEL,
            description = "Cancel a running vapor_task. Returns {status, task_id}.",
            inputSchema = buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject {
                    put("task_id", buildJsonObject {
                        put("type", "string")
                        put("description", "The task_id returned by vapor_task.")
                    })
                })
                put("required", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("task_id"))))
            },
        ),
    )

    suspend fun call(name: String, args: JsonObject, defaultTimeoutMs: Long = 60_000L): String = when (name) {
        VAPOR_TASK -> startTask(args, defaultTimeoutMs)
        VAPOR_TASK_STATUS -> statusTask(args)
        VAPOR_TASK_CANCEL -> cancelTask(args)
        else -> errorJson("unknown task tool")
    }

    private suspend fun startTask(args: JsonObject, defaultTimeoutMs: Long): String {
        val task = (args["task"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (task.isEmpty()) return errorJson("task is required")
        val requestedTimeout = (args["timeout_ms"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: defaultTimeoutMs
        val timeoutMs = requestedTimeout.coerceIn(1_000L, MAX_TIMEOUT_MS)
        val vm = vmProvider() ?: return errorJson("Vapor is not ready yet")
        val rec: TaskRecord
        synchronized(lock) {
            val running = activeId?.let { records[it] }?.takeIf { it.status == STATUS_RUNNING }
            if (running != null) {
                return buildJsonObject {
                    put("status", "busy")
                    put("task_id", running.id)
                    put("conversation_id", running.conversationId)
                    put("error", "another vapor_task is running (task_id=${running.id}); wait for it or call vapor_task_cancel first")
                }.toString()
            }
            rec = TaskRecord(
                id = "task-" + UUID.randomUUID().toString().take(8),
                task = task,
                createdAt = System.currentTimeMillis(),
            )
            records[rec.id] = rec
            activeId = rec.id
            while (records.size > MAX_RECORDS) {
                val oldest = records.entries.firstOrNull { it.value.id != activeId } ?: break
                records.remove(oldest.key)
            }
        }
        val ready = CompletableDeferred<Pair<String, String?>>()
        val finished = CompletableDeferred<PlannedTaskTurnResult>()
        vm.startMcpTaskTurn(
            taskTitle = task,
            prompt = task,
            onReady = { convId, error ->
                runCatching { ready.complete(convId to error) }
            },
            onFinished = { result ->
                rec.cancelRequested.let { cancelled ->
                    rec.status = when {
                        cancelled -> STATUS_CANCELLED
                        result.failed -> STATUS_FAILED
                        else -> STATUS_DONE
                    }
                }
                rec.reply = result.text
                rec.error = result.error
                rec.steps = runCatching { vm.mcpTaskSteps(result.conversationId) }.getOrDefault(0)
                if (result.conversationId.isNotBlank()) rec.conversationId = result.conversationId
                synchronized(lock) { if (activeId == rec.id) activeId = null }
                runCatching { finished.complete(result) }
            },
        )
        val readyOutcome = withTimeoutOrNull(15_000L) { ready.await() }
            ?: return errorJson("Vapor did not acknowledge the task in time")
        val (convId, startError) = readyOutcome
        if (startError != null) {
            synchronized(lock) { if (activeId == rec.id) activeId = null }
            rec.status = STATUS_FAILED
            rec.error = startError
            return recordJson(rec)
        }
        rec.conversationId = convId
        val result = withTimeoutOrNull(timeoutMs) { finished.await() }
        if (result == null) {
            // 超时未完成：返回 running，任务在后台继续跑，后续用 vapor_task_status 取结果。
            return recordJson(rec, includeReply = false)
        }
        return recordJson(rec)
    }

    private fun statusTask(args: JsonObject): String {
        val id = (args["task_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return errorJson("task_id is required")
        val rec = synchronized(lock) { records[id] } ?: return errorJson("unknown task_id: $id")
        return recordJson(rec)
    }

    private fun cancelTask(args: JsonObject): String {
        val id = (args["task_id"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        if (id.isEmpty()) return errorJson("task_id is required")
        val rec = synchronized(lock) { records[id] } ?: return errorJson("unknown task_id: $id")
        if (rec.status != STATUS_RUNNING) {
            return buildJsonObject {
                put("status", rec.status)
                put("task_id", rec.id)
            }.toString()
        }
        rec.cancelRequested = true
        val vm = vmProvider()
        if (rec.conversationId.isNotBlank()) runCatching { vm?.abortConversation(rec.conversationId) }
        rec.status = STATUS_CANCELLED
        synchronized(lock) { if (activeId == rec.id) activeId = null }
        return buildJsonObject {
            put("status", STATUS_CANCELLED)
            put("task_id", rec.id)
            put("conversation_id", rec.conversationId)
        }.toString()
    }

    private fun recordJson(rec: TaskRecord, includeReply: Boolean = true): String = buildJsonObject {
        put("status", rec.status)
        put("task_id", rec.id)
        put("conversation_id", rec.conversationId)
        if (includeReply) {
            put("reply", if (rec.reply.length > MAX_REPLY_CHARS) rec.reply.take(MAX_REPLY_CHARS) + "…" else rec.reply)
            rec.error?.let { put("error", it) }
        }
        put("steps", rec.steps)
    }.toString()

    private fun errorJson(message: String): String = buildJsonObject {
        put("status", "error")
        put("error", message)
    }.toString()

    companion object {
        const val VAPOR_TASK = "vapor_task"
        const val VAPOR_TASK_STATUS = "vapor_task_status"
        const val VAPOR_TASK_CANCEL = "vapor_task_cancel"
        const val MAX_TIMEOUT_MS = 300_000L
        private const val MAX_RECORDS = 50
        private const val MAX_REPLY_CHARS = 20_000

        const val STATUS_RUNNING = "running"
        const val STATUS_DONE = "completed"
        const val STATUS_FAILED = "failed"
        const val STATUS_CANCELLED = "cancelled"
    }
}