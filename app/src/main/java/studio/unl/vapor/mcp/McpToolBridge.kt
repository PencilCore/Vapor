// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import android.content.Context
import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.ImageContent
import com.pencilcore.vapor.core.TextContent
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.mcp.McpCallResult
import com.pencilcore.vapor.mcp.McpClientContext
import com.pencilcore.vapor.mcp.McpServerHost
import com.pencilcore.vapor.mcp.McpToolDef
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.McpSecuritySettings
import studio.unl.vapor.VaporSettings
import studio.unl.vapor.overlay.AgentRunControl

/** 一条外部 MCP 调用审计记录（不含 token 与敏感原文）。 */
data class McpCallLog(
    val time: Long,
    val tool: String,
    val client: String,
    val durationMs: Long,
    val outcome: String,
    val ok: Boolean,
)

/** 最近 50 条 MCP 调用日志（内存环形缓冲，MCP 设置页展示）。 */
object McpAuditLog {
    private val _logs = MutableStateFlow<List<McpCallLog>>(emptyList())
    val logs: StateFlow<List<McpCallLog>> = _logs.asStateFlow()

    fun add(log: McpCallLog) {
        _logs.update { (listOf(log) + it).take(MAX_LOGS) }
    }

    fun clear() {
        _logs.value = emptyList()
    }

    private const val MAX_LOGS = 50
}

/**
 * Vapor MCP Server 的工具宿主实现：把 vapor-mcp 的协议层桥接到 Vapor 全局 ToolRegistry。
 * - listTools：已启用 ∩ 当前档位允许 ∩ excludedTools 之外；
 * - callTool：档位判定 → 用户接管 BUSY 检查 → 敏感页确认（standard）/ 风险提示（full）→ 注入合成 ConversationScope 执行
 *   → 结果映射 → 审计日志。
 */
class McpToolBridge(
    private val appContext: Context,
    private val vmProvider: () -> ChatViewModel?,
    private val settingsProvider: () -> VaporSettings,
    val approvalBroker: McpApprovalBroker,
    private val taskTools: McpTaskTools = McpTaskTools(vmProvider),
) : McpServerHost {
    private val callSeq = AtomicLong(0)

    override fun serverName(): String = "vapor"

    override fun serverVersion(): String = "0.1.0"

    override fun instructions(): String =
        "Vapor Android device bridge (MCP Streamable HTTP). Tools are limited by the access level configured on the phone " +
            "(read_only / standard / full). In standard level, actions that hit payment / transfer / login / OTP / risk-control " +
            "pages require the phone user to approve within 60s; without approval the call returns NEED_USER_TAKEOVER. " +
            "Use the virtual-display `display` tool to operate apps in the background without taking over the user's main screen."

    override suspend fun listTools(): List<McpToolDef> {
        val settings = settingsProvider()
        val security = settings.mcp.security
        if (security.accessLevel == McpSecuritySettings.LEVEL_OFF) return emptyList()
        val out = ArrayList<McpToolDef>()
        val registry = vmProvider()?.toolRegistry
        if (registry != null) {
            registry.all()
                .filter { it.enabled && McpPermissionGate.visible(security.accessLevel, security.excludedTools, it.tool.name) }
                .forEach { reg ->
                    out.add(McpToolDef(reg.tool.name, reg.tool.description, reg.tool.parameters))
                }
        }
        if (security.accessLevel == McpSecuritySettings.LEVEL_FULL) {
            taskTools.defs()
                .filter { McpPermissionGate.visible(security.accessLevel, security.excludedTools, it.name) }
                .forEach { out.add(it) }
        }
        return out
    }

    override suspend fun callTool(name: String, arguments: JsonObject, context: McpClientContext): McpCallResult {
        val started = System.currentTimeMillis()
        val client = clientKey(context)
        val settings = settingsProvider()
        val security = settings.mcp.security

        fun finish(result: McpCallResult, outcome: String, tool: String = name, t0: Long = started): McpCallResult {
            runCatching {
                McpAuditLog.add(
                    McpCallLog(
                        time = started,
                        tool = tool,
                        client = client,
                        durationMs = (System.currentTimeMillis() - t0).coerceAtLeast(0),
                        outcome = outcome,
                        ok = !result.isError,
                    ),
                )
            }
            return result
        }

        // 1) 档位判定
        when (val d = McpPermissionGate.decide(security.accessLevel, security.excludedTools, name, arguments)) {
            is McpPermissionGate.Decision.Deny -> return finish(McpCallResult.text("PERMISSION_DENIED: ${d.reason}", isError = true), "denied")
            else -> Unit
        }

        // 2) vapor_task 系列（仅 full 档）
        if (name in McpPermissionGate.TASK_TOOLS) {
            val jsonText = taskTools.call(name, arguments)
            val isErr = jsonText.contains("\"status\":\"error\"") || jsonText.contains("\"status\":\"busy\"")
            return finish(McpCallResult.text(jsonText, isError = isErr), if (isErr) "task_error" else "ok")
        }

        // 3) 执行器与设备忙检查
        val vm = vmProvider() ?: return finish(McpCallResult.text("ERROR: Vapor is not ready yet", isError = true), "not_ready")
        val reg = vm.toolRegistry.registration(name)
        if (reg == null || !reg.enabled) {
            return finish(McpCallResult.text("PERMISSION_DENIED: tool $name is not available", isError = true), "denied")
        }
        if (isDeviceTool(name, reg.group) && AgentRunControl.state.value.takeover) {
            return finish(
                McpCallResult.text("BUSY: the phone user is currently controlling the virtual display; retry after they hand it back.", isError = true),
                "busy",
            )
        }

        // 4) 敏感页判定（display 交互动作）
        var warning: String? = null
        if (McpPermissionGate.isMutatingDisplayCall(name, arguments)) {
            val displayId = (arguments["id"] as? JsonPrimitive)?.contentOrNull
            val screenText = runCatching {
                withTimeoutOrNull(4_000L) {
                    VirtualDisplayManager.get(appContext).dumpUi(displayId).dump.text
                }
            }.getOrNull().orEmpty()
            val reason = McpPermissionGate.sensitivePageReason(screenText)
            if (reason != null) {
                when (security.accessLevel) {
                    McpSecuritySettings.LEVEL_STANDARD -> {
                        val approved = approvalBroker.request(
                            tool = name,
                            reason = reason,
                            detail = "动作：${(arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty()}",
                        )
                        if (!approved) {
                            return finish(
                                McpCallResult.text(
                                    "NEED_USER_TAKEOVER: 当前页面命中敏感类别（$reason），用户未在 60 秒内确认。请让用户在手机上接管完成这一步，然后再重试。",
                                    isError = true,
                                ),
                                "approval_denied",
                            )
                        }
                    }
                    McpSecuritySettings.LEVEL_FULL -> {
                        warning = "[warning] 当前页面命中敏感类别（$reason），已在完全档下继续执行，请谨慎操作。"
                    }
                }
            }
        }

        // 5) 执行（合成会话作用域，全局串行由 McpServer 的 Mutex 保证）
        val toolCallId = "mcp-${callSeq.incrementAndGet()}"
        val scopeId = "mcp:$client"
        val rawResult: AgentToolResult<*>? = try {
            withTimeoutOrNull(TOOL_TIMEOUT_MS) {
                withContext(Dispatchers.IO + ConversationScope(scopeId)) {
                    reg.tool.execute(toolCallId, arguments, null, null)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (t: Throwable) {
            return finish(McpCallResult.text("ERROR: ${t.message ?: t.javaClass.simpleName}", isError = true), "exception")
        }
        if (rawResult == null) {
            return finish(McpCallResult.text("TIMEOUT: tool $name did not finish within ${TOOL_TIMEOUT_MS / 1000}s", isError = true), "timeout")
        }

        // 6) 结果映射 + 脱敏
        val parts = ArrayList<JsonObject>()
        for (block in rawResult.content) {
            when (block) {
                is TextContent -> parts.add(McpCallResult.textPart(block.text))
                is ImageContent -> parts.add(McpCallResult.imagePart(block.data, block.mimeType))
                else -> parts.add(McpCallResult.textPart("[${block.type} content omitted]"))
            }
        }
        if (parts.isEmpty()) {
            val structured = rawResult.structuredContent
            parts.add(McpCallResult.textPart(structured?.toString() ?: ""))
        }
        warning?.let { parts.add(McpCallResult.textPart(it)) }
        val mapped = McpCallResult(
            content = parts,
            isError = rawResult.isError,
            structuredContent = rawResult.structuredContent,
        )
        return finish(mapped, if (mapped.isError) "tool_error" else "ok")
    }

    private fun clientKey(context: McpClientContext): String {
        val raw = context.remoteAddress?.takeIf { it.isNotBlank() }
            ?: context.userAgent?.takeIf { it.isNotBlank() }
            ?: "client"
        return raw.replace(Regex("[^A-Za-z0-9._:-]"), "_").take(32)
    }

    private fun isDeviceTool(name: String, group: String): Boolean =
        name == "display" || group == "display" || name in setOf(
            "open_app", "read_screen", "list_apps", "get_battery_status", "get_network_status", "get_storage_status",
        )

    companion object {
        const val TOOL_TIMEOUT_MS = 120_000L
    }
}