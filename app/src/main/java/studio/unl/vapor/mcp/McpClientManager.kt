// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import android.os.Handler
import android.os.Looper
import com.pencilcore.vapor.mcp.McpClient
import com.pencilcore.vapor.mcp.McpNames
import com.pencilcore.vapor.mcp.McpRemoteTool
import com.pencilcore.vapor.orchestrator.ToolExposure
import com.pencilcore.vapor.orchestrator.ToolRegistry
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.McpServerConfig
import studio.unl.vapor.McpSettings

/** MCP Client 里一个外部 server 的界面快照。 */
data class McpServerUiState(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    /** idle | connecting | ready | error | disabled */
    val phase: String,
    val toolCount: Int = 0,
    val tools: List<McpRemoteTool> = emptyList(),
    val error: String? = null,
    val lastSyncAt: Long = 0L,
) {
    val isReady: Boolean get() = phase == PHASE_READY
    val isConnecting: Boolean get() = phase == PHASE_CONNECTING

    companion object {
        const val PHASE_IDLE = "idle"
        const val PHASE_CONNECTING = "connecting"
        const val PHASE_READY = "ready"
        const val PHASE_ERROR = "error"
        const val PHASE_DISABLED = "disabled"
    }
}

/**
 * 全局 MCP Client 管理器：
 * - 按 [McpSettings.servers] 维护每个外部 MCP Server 的 [McpClient]；
 * - 懒连接：设置保存 / 开关切换 / 手动刷新时在 IO 线程 initialize + tools/list；
 * - 把远程工具以 `mcp__<server>__<tool>` 注册进全局 [ToolRegistry]（组 [MCP_TOOL_GROUP]，默认 DEFERRED + sensitive）；
 * - 配置删除 / 禁用 / 总开关关闭时注销对应工具。
 */
class McpClientManager(
    private val registry: ToolRegistry,
    private val onChanged: () -> Unit,
    /** 用户在编排页对单个工具的手动开关覆盖（null = 没改过，默认开）。 */
    private val toolEnabledOverride: (String) -> Boolean? = { null },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val generation = AtomicLong(0)

    private var settings: McpSettings = McpSettings()
    private val configs = LinkedHashMap<String, McpServerConfig>()
    private val clients = LinkedHashMap<String, McpClient>()
    private val clientConfigs = LinkedHashMap<String, McpServerConfig>()
    private val generations = HashMap<String, Long>()
    private val tools = LinkedHashMap<String, List<McpRemoteTool>>()
    private val statuses = LinkedHashMap<String, McpServerUiState>()
    private val registeredNames = LinkedHashSet<String>()

    private val _states = MutableStateFlow<List<McpServerUiState>>(emptyList())
    val states: StateFlow<List<McpServerUiState>> = _states.asStateFlow()

    /** 同步外部 MCP 配置（幂等，可在主线程调用）。 */
    fun sync(mcp: McpSettings, forceRefresh: Boolean = false) {
        val normalized = mcp.normalized()
        val connectIds = ArrayList<String>()
        synchronized(lock) {
            val previous = settings
            settings = normalized
            val serverIds = normalized.servers.map { it.id }.toSet()
            // 删除的 server：关连接、清状态。
            configs.keys.filter { it !in serverIds }.forEach { id ->
                dropServerLocked(id)
                statuses.remove(id)
                generations.remove(id)
            }
            configs.clear()
            normalized.servers.forEach { configs[it.id] = it }

            normalized.servers.forEach { config ->
                val old = clientConfigs[config.id]
                val changed = old != null && (old.url != config.url || old.headers != config.headers)
                val status = statuses[config.id]
                if (!normalized.enabled) {
                    dropClientLocked(config.id)
                    tools.remove(config.id)
                    statuses[config.id] = baseStatus(config, McpServerUiState.PHASE_DISABLED)
                    return@forEach
                }
                if (!config.enabled) {
                    dropClientLocked(config.id)
                    tools.remove(config.id)
                    statuses[config.id] = baseStatus(config, McpServerUiState.PHASE_DISABLED)
                    return@forEach
                }
                val needsConnect = forceRefresh || changed || clients[config.id] == null ||
                    status == null || status.phase == McpServerUiState.PHASE_ERROR
                if (needsConnect) {
                    dropClientLocked(config.id)
                    tools.remove(config.id)
                    statuses[config.id] = baseStatus(config, McpServerUiState.PHASE_CONNECTING)
                    connectIds.add(config.id)
                } else if (status != null) {
                    // 仅名称等展示信息变化：保留连接，刷新状态里的展示字段。
                    statuses[config.id] = status.copy(name = config.name, url = config.url, enabled = config.enabled)
                }
            }
            // 总开关刚关闭：全部清理。
            if (previous.enabled && !normalized.enabled) {
                clients.keys.toList().forEach { dropClientLocked(it) }
                tools.clear()
                normalized.servers.forEach { config ->
                    statuses[config.id] = baseStatus(config, McpServerUiState.PHASE_DISABLED)
                }
            }
            rebuildRegistrationsLocked()
            publishStatesLocked()
        }
        connectIds.forEach { id -> launchConnect(id) }
        if (connectIds.isEmpty()) notifyChanged()
    }

    /** 手动刷新某个 server 的工具列表（重新握手）。 */
    fun refresh(serverId: String) {
        val config = synchronized(lock) { configs[serverId] } ?: return
        if (!settings.enabled || !config.enabled) return
        synchronized(lock) {
            dropClientLocked(serverId)
            tools.remove(serverId)
            statuses[serverId] = baseStatus(config, McpServerUiState.PHASE_CONNECTING)
            rebuildRegistrationsLocked()
            publishStatesLocked()
        }
        notifyChanged()
        launchConnect(serverId)
    }

    /** 测试连接：握手 + tools/list，不影响现有已注册工具。 */
    suspend fun testConnection(config: McpServerConfig): Result<List<McpRemoteTool>> = withContext(Dispatchers.IO) {
        val client = McpClient(config.url.trim(), headers = config.headers)
        try {
            Result.success(client.listTools())
        } catch (t: Throwable) {
            Result.failure(t)
        } finally {
            runCatching { client.close() }
        }
    }

    /** 当前已注册进全局 registry 的 MCP 工具名。 */
    fun registeredToolNames(): Set<String> = synchronized(lock) { registeredNames.toSet() }

    fun close() {
        synchronized(lock) {
            clients.keys.toList().forEach { dropClientLocked(it) }
            tools.clear()
            rebuildRegistrationsLocked()
            publishStatesLocked()
        }
        scope.cancel()
    }

    private fun launchConnect(serverId: String) {
        val config = synchronized(lock) { configs[serverId] } ?: return
        val masterEnabled = synchronized(lock) { settings.enabled }
        if (!masterEnabled || !config.enabled) return
        val gen = generation.incrementAndGet()
        synchronized(lock) { generations[serverId] = gen }
        scope.launch {
            val client = McpClient(config.url, headers = config.headers)
            try {
                client.initialize()
                val list = client.listTools()
                val accepted = synchronized(lock) {
                    if (generations[serverId] != gen || settings.servers.none { it.id == serverId && it.url == config.url && it.enabled } || !settings.enabled) {
                        false
                    } else {
                        clients[serverId]?.let { runCatching { it.close() } }
                        clients[serverId] = client
                        clientConfigs[serverId] = config
                        tools[serverId] = list
                        statuses[serverId] = McpServerUiState(
                            id = config.id,
                            name = config.name,
                            url = config.url,
                            enabled = config.enabled,
                            phase = McpServerUiState.PHASE_READY,
                            toolCount = list.size,
                            tools = list,
                            lastSyncAt = System.currentTimeMillis(),
                        )
                        rebuildRegistrationsLocked()
                        publishStatesLocked()
                        true
                    }
                }
                if (!accepted) runCatching { client.close() }
            } catch (cancel: CancellationException) {
                runCatching { client.close() }
                throw cancel
            } catch (t: Throwable) {
                runCatching { client.close() }
                synchronized(lock) {
                    if (generations[serverId] == gen) {
                        tools.remove(serverId)
                        val current = configs[serverId] ?: config
                        statuses[serverId] = McpServerUiState(
                            id = current.id,
                            name = current.name,
                            url = current.url,
                            enabled = current.enabled,
                            phase = McpServerUiState.PHASE_ERROR,
                            error = t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName,
                            lastSyncAt = System.currentTimeMillis(),
                        )
                        rebuildRegistrationsLocked()
                        publishStatesLocked()
                    }
                }
            }
            notifyChanged()
        }
    }

    private fun dropServerLocked(id: String) {
        dropClientLocked(id)
        tools.remove(id)
        configs.remove(id)
    }

    private fun dropClientLocked(id: String) {
        generations[id] = generation.incrementAndGet()
        clients.remove(id)?.let { runCatching { it.close() } }
        clientConfigs.remove(id)
    }

    private fun baseStatus(config: McpServerConfig, phase: String): McpServerUiState = McpServerUiState(
        id = config.id,
        name = config.name,
        url = config.url,
        enabled = config.enabled,
        phase = phase,
    )

    private fun rebuildRegistrationsLocked() {
        val masterEnabled = settings.enabled
        val used = LinkedHashSet<String>()
        val desired = LinkedHashMap<String, AgentToolRegistration>()
        // 工具名里的 server 段优先用显示名（同名 server 时追加 id 尾缀避免歧义）；重名/非法字符由 McpNames 做清洗与哈希。
        val nameCounts = settings.servers.groupingBy { it.name }.eachCount()
        for (config in settings.servers) {
            if (!config.enabled || !masterEnabled) continue
            val client = clients[config.id] ?: continue
            val list = tools[config.id].orEmpty()
            val serverLabel = if ((nameCounts[config.name] ?: 0) > 1) "${config.name}-${config.id.takeLast(4)}" else config.name
            for (remote in list) {
                val local = McpNames.toolName(serverLabel, remote.name, used)
                desired[local] = AgentToolRegistration(
                    tool = McpToolAdapter.create(local, config.name, remote, client),
                    keywords = listOfNotNull(
                        config.name.takeIf { it.isNotBlank() },
                        config.id,
                        remote.name,
                        "mcp",
                    ),
                )
            }
        }
        val stale = registeredNames - desired.keys
        stale.forEach { name ->
            registry.unregister(name)
            registeredNames.remove(name)
        }
        for ((name, entry) in desired) {
            registry.register(
                tool = entry.tool,
                group = MCP_TOOL_GROUP,
                exposure = ToolExposure.DEFERRED,
                sensitive = true,
                enabled = masterEnabled && (toolEnabledOverride(name) ?: true),
                keywords = entry.keywords,
            )
        }
        registeredNames.clear()
        registeredNames.addAll(desired.keys)
    }

    private fun publishStatesLocked() {
        val ordered = settings.servers.mapNotNull { config ->
            statuses[config.id]?.copy(name = config.name, url = config.url, enabled = config.enabled)
                ?: baseStatus(config, if (!settings.enabled || !config.enabled) McpServerUiState.PHASE_DISABLED else McpServerUiState.PHASE_IDLE)
        }
        _states.value = ordered
    }

    private fun notifyChanged() {
        mainHandler.post { runCatching { onChanged() } }
    }

    private data class AgentToolRegistration(
        val tool: com.pencilcore.vapor.core.AgentTool,
        val keywords: List<String>,
    )

    companion object {
        const val MCP_TOOL_GROUP = "mcp"
    }
}