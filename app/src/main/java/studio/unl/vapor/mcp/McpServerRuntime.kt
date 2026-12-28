// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import android.content.Context
import com.pencilcore.vapor.mcp.McpServer
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.McpSecuritySettings
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.VaporSettings

/** 内置 MCP Server 的界面状态快照（端口 / 监听范围 / 局域网地址 / 错误）。 */
data class McpServerRuntimeState(
    val running: Boolean = false,
    val port: Int = 8765,
    val bindAddress: String = "0.0.0.0",
    val allowLan: Boolean = true,
    val lanUrls: List<String> = emptyList(),
    val lastError: String? = null,
    val accessLevel: String = McpSecuritySettings.LEVEL_OFF,
    val token: String = "",
)

/**
 * 进程级 MCP Server 运行时：
 * - 访问档位非 off 时监听（默认 0.0.0.0:8765，可切回仅 127.0.0.1），并拉起 [McpServerService] 前台保活；
 * - 档位 / 端口 / 监听范围 / token 变化时重启服务；切回 off 立即停服；
 * - 底层协议与工具调用由 vapor-mcp 的 [McpServer] 处理（Bearer 鉴权、全局串行）。
 */
object McpServerRuntime {
    private lateinit var appContext: Context
    private val lock = Any()
    private var server: McpServer? = null
    private var runningKey: String = ""
    private var approvalBroker: McpApprovalBroker? = null

    @Volatile
    private var latestSettings: VaporSettings = VaporSettings()

    private val _state = MutableStateFlow(McpServerRuntimeState())
    val state: StateFlow<McpServerRuntimeState> = _state.asStateFlow()

    fun install(context: Context) {
        appContext = context.applicationContext
        if (approvalBroker == null) approvalBroker = McpApprovalBroker(appContext)
    }

    /** 供 MainActivity 展示敏感页确认框。 */
    fun approvalBroker(): McpApprovalBroker? = approvalBroker

    /** 每次设置保存时调用：刷新配置并按需重启 / 停止监听。 */
    fun updateSettings(settings: VaporSettings) {
        latestSettings = settings
        val mcp = settings.mcp
        _state.update {
            it.copy(
                accessLevel = mcp.security.accessLevel,
                allowLan = mcp.allowLan,
                port = mcp.port,
                token = mcp.token,
            )
        }
        applyLocked(mcp.security.accessLevel, mcp.port, mcp.allowLan, mcp.token)
    }

    private fun applyLocked(level: String, port: Int, allowLan: Boolean, token: String) {
        synchronized(lock) {
            if (level == McpSecuritySettings.LEVEL_OFF) {
                stopServerLocked()
                _state.update { it.copy(running = false, lastError = null, lanUrls = emptyList()) }
                return
            }
            if (token.isBlank()) {
                stopServerLocked()
                _state.update { it.copy(running = false, lastError = "缺少访问 token") }
                return
            }
            val bind = if (allowLan) "0.0.0.0" else "127.0.0.1"
            val key = "$level|$port|$bind|$token"
            if (key == runningKey && server != null) return
            stopServerLocked()
            try {
                val bridge = McpToolBridge(
                    appContext = appContext,
                    vmProvider = { (appContext as? VaporApplication)?.chatViewModel() },
                    settingsProvider = { latestSettings },
                    approvalBroker = approvalBroker ?: McpApprovalBroker(appContext).also { approvalBroker = it },
                )
                val s = McpServer(
                    host = bridge,
                    token = token,
                    preferredPort = port,
                    bindAddress = bind,
                )
                val actualPort = s.start()
                server = s
                runningKey = key
                val urls = if (allowLan) lanAddresses().map { "http://$it:$actualPort/mcp" } else emptyList()
                _state.update {
                    it.copy(
                        running = true,
                        port = actualPort,
                        bindAddress = bind,
                        allowLan = allowLan,
                        lanUrls = urls,
                        lastError = null,
                        accessLevel = level,
                        token = token,
                    )
                }
                McpServerService.start(appContext)
            } catch (t: Throwable) {
                runningKey = ""
                server = null
                _state.update {
                    it.copy(
                        running = false,
                        lastError = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
                    )
                }
                McpServerService.stop(appContext)
            }
        }
    }

    private fun stopServerLocked() {
        runningKey = ""
        server?.let { runCatching { it.close() } }
        server = null
        McpServerService.stop(appContext)
    }

    /** 通知栏「停止」按钮：把访问档位切回 off（走设置保存链路）。 */
    fun stopByUser() {
        val app = appContext as? VaporApplication ?: return
        runCatching {
            val vm: ChatViewModel = app.chatViewModel()
            vm.updateSettings(
                vm.settings.copy(mcp = vm.settings.mcp.copy(security = vm.settings.mcp.security.copy(accessLevel = McpSecuritySettings.LEVEL_OFF))),
            )
        }
    }

    /** 枚举非回环 IPv4 地址（不依赖定位权限）。 */
    fun lanAddresses(): List<String> {
        val out = ArrayList<String>()
        runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback) continue
                for (addr in nif.inetAddresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        addr.hostAddress?.takeIf { it.isNotBlank() }?.let { out.add(it) }
                    }
                }
            }
        }
        return out.distinct().sorted()
    }

    /** 生成 32 字节随机 token（64 位 hex）；只在 UI 里显式展示 / 复制，不进日志。 */
    fun generateToken(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
