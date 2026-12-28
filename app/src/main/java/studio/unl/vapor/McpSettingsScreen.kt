// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.launch
import studio.unl.vapor.chat.copyToClipboard
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.mcp.McpAuditLog
import studio.unl.vapor.mcp.McpServerRuntime
import studio.unl.vapor.mcp.McpServerUiState
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

private fun levelLabel(level: String): String = when (level) {
    McpSecuritySettings.LEVEL_READ_ONLY -> "只读"
    McpSecuritySettings.LEVEL_STANDARD -> "标准"
    McpSecuritySettings.LEVEL_FULL -> "完全"
    else -> "关闭"
}

private fun parseHeaderLines(text: String): Map<String, String> {
    val out = LinkedHashMap<String, String>()
    text.lineSequence().forEach { line ->
        val idx = line.indexOf(':')
        if (idx > 0) {
            val key = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
    }
    return out
}

/**
 * 设置 → 能力 → MCP：外部 MCP Server 管理（Vapor 作为 Client 调用）+ 内置 MCP Server 运行状态（Vapor 作为 Server 被调用）。
 * 访问档位与返回脱敏统一放在「设置 → 安全 → 隐私」页的「外部 MCP 调用」子块，本页不放权限开关，只给入口。
 */
@Composable
fun McpSettingsScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val context = LocalContext.current
    val settings = viewModel.settings
    val mcp = settings.mcp
    val security = mcp.security
    val states by viewModel.mcpManager.states.collectAsState()
    val serverState by McpServerRuntime.state.collectAsState()
    val logs by McpAuditLog.logs.collectAsState()
    val scope = rememberCoroutineScope()

    var formOpen by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var formName by remember { mutableStateOf("") }
    var formUrl by remember { mutableStateOf("") }
    var formToken by remember { mutableStateOf("") }
    var formHeaders by remember { mutableStateOf("") }
    var formError by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var confirmDeleteId by remember { mutableStateOf<String?>(null) }
    var confirmResetToken by remember { mutableStateOf(false) }
    var showToken by remember { mutableStateOf(false) }

    fun resetForm() {
        formOpen = false
        editingId = null
        formName = ""
        formUrl = ""
        formToken = ""
        formHeaders = ""
        formError = null
        testMessage = null
        testing = false
    }

    fun openEdit(server: McpServerConfig) {
        editingId = server.id
        formName = server.name
        formUrl = server.url
        val auth = server.headers.entries.firstOrNull { it.key.equals("Authorization", ignoreCase = true) }?.value.orEmpty()
        formToken = auth.removePrefix("Bearer ").removePrefix("bearer ").trim()
        formHeaders = server.headers.entries
            .filter { !it.key.equals("Authorization", ignoreCase = true) }
            .joinToString("\n") { "${it.key}: ${it.value}" }
        formError = null
        testMessage = null
        formOpen = true
    }

    fun buildFormConfig(): McpServerConfig? {
        val url = formUrl.trim()
        if (url.isEmpty() || !(url.startsWith("http://") || url.startsWith("https://"))) {
            formError = "请填写 http:// 或 https:// 开头的 MCP 地址"
            return null
        }
        val headers = LinkedHashMap<String, String>()
        headers.putAll(parseHeaderLines(formHeaders))
        val token = formToken.trim()
        headers.keys.removeAll { it.equals("Authorization", ignoreCase = true) }
        if (token.isNotEmpty()) headers["Authorization"] = "Bearer $token"
        val id = editingId ?: "mcp-" + UUID.randomUUID().toString().take(8)
        return McpServerConfig(
            id = id,
            name = formName.trim().ifBlank { url },
            url = url,
            headers = headers,
            enabled = true,
        )
    }

    fun saveForm() {
        formError = null
        val config = buildFormConfig() ?: return
        val next = if (editingId != null) {
            mcp.servers.map { if (it.id == config.id) config else it }
        } else {
            mcp.servers + config
        }
        viewModel.updateSettings(settings.copy(mcp = mcp.copy(servers = next, enabled = true)))
        resetForm()
    }

    fun runTest() {
        formError = null
        val config = buildFormConfig() ?: return
        testing = true
        testMessage = "正在握手并拉取工具列表…"
        scope.launch {
            val result = viewModel.mcpManager.testConnection(config)
            testing = false
            testMessage = result.fold(
                onSuccess = { tools ->
                    if (tools.isEmpty()) "连接成功，但该 Server 没有暴露工具" else "连接成功，发现 ${tools.size} 个工具：${tools.take(8).joinToString("、") { it.name }}${if (tools.size > 8) "…" else ""}"
                },
                onFailure = { "连接失败：${it.message?.takeIf { m -> m.isNotBlank() } ?: it.javaClass.simpleName}" },
            )
        }
    }

    VaporLazyPage(
        title = "MCP",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "mcp-group-client") {
            VaporGroupTitle(title = "Vapor 调用外部 MCP", ghost = VaporGhostIcons.Shield)
        }
        item(key = "mcp-client-master") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "启用 MCP Client",
                    checked = mcp.enabled,
                    onCheckedChange = { on -> viewModel.updateSettings(settings.copy(mcp = mcp.copy(enabled = on))) },
                )
            }
        }
        if (mcp.servers.isEmpty()) {
            item(key = "mcp-empty") {
                SettingsFootnote("还没有外部 MCP Server")
            }
        }
        mcp.servers.forEach { server ->
            val ui = states.firstOrNull { it.id == server.id }
            val status = when {
                !mcp.enabled || !server.enabled -> "已关闭"
                ui == null -> "待连接"
                ui.isConnecting -> "连接中…"
                ui.isReady -> "${ui.toolCount} 个工具"
                ui.phase == McpServerUiState.PHASE_ERROR -> "连接失败"
                else -> "待连接"
            }
            item(key = "mcp-server-${server.id}") {
                SettingsCard {
                    SettingsLinkRow(
                        title = server.name,
                        subtitle = buildString {
                            append(server.url)
                            if (ui?.phase == McpServerUiState.PHASE_ERROR && !ui.error.isNullOrBlank()) append(" · ").append(ui.error)
                            if (ui?.isReady == true && ui.tools.isNotEmpty()) {
                                append(VaporI18n.t("\n工具：", "\nTools: ")).append(
                                    ui.tools.take(6).joinToString(VaporI18n.t("、", ", ")) { it.name },
                                )
                                if (ui.tools.size > 6) append(VaporI18n.t(" 等", " etc."))
                            }
                        },
                        value = status,
                        onClick = { openEdit(server) },
                    )
                    SettingsRowDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        VaporTextButton(
                            text = "测试连接",
                            enabled = !testing,
                            onClick = {
                                testing = true
                                testMessage = "正在连接 ${server.name}…"
                                scope.launch {
                                    val result = viewModel.mcpManager.testConnection(server)
                                    testing = false
                                    testMessage = result.fold(
                                        onSuccess = { tools -> "${server.name}：连接成功，${tools.size} 个工具" },
                                        onFailure = { t -> "${server.name}：连接失败 · ${t.message ?: t.javaClass.simpleName}" },
                                    )
                                }
                            },
                        )
                        VaporTextButton(
                            text = "刷新",
                            enabled = mcp.enabled && server.enabled,
                            onClick = { viewModel.mcpManager.refresh(server.id) },
                        )
                        VaporTextButton(
                            text = "删除",
                            isDanger = true,
                            onClick = { confirmDeleteId = server.id },
                        )
                    }
                }
            }
        }
        if (testMessage != null && !formOpen) {
            item(key = "mcp-test-result") { SettingsFootnote(testMessage.orEmpty()) }
        }
        item(key = "mcp-add-row") {
            SettingsCard {
                SettingsLinkRow(
                    title = if (formOpen && editingId == null) "收起表单" else "添加服务器",
                    showChevron = false,
                    onClick = {
                        if (formOpen && editingId == null) resetForm() else {
                            resetForm()
                            formOpen = true
                        }
                    },
                )
            }
        }
        if (formOpen) {
            item(key = "mcp-form") {
                SettingsCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporText("名称（可选）", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                        VaporTextField(value = formName, onValueChange = { formName = it }, placeholder = "例如：GitHub / 本地文件服务")
                        VaporText("MCP 地址", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                        VaporTextField(value = formUrl, onValueChange = { formUrl = it }, placeholder = "http://192.168.1.10:8765/mcp")
                        VaporText("Bearer Token（可选）", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                        VaporTextField(value = formToken, onValueChange = { formToken = it }, placeholder = "将写入 Authorization: Bearer xxx")
                        VaporText("额外请求头，每行 Key: Value（可选）", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                        VaporTextField(
                            value = formHeaders,
                            onValueChange = { formHeaders = it },
                            placeholder = "X-Api-Key: xxx",
                            singleLine = false,
                            minLines = 2,
                            maxLines = 4,
                        )
                        formError?.let { SettingsFootnote(it, color = VaporColors.Error) }
                        testMessage?.let { SettingsFootnote(it) }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            VaporTextButton(text = "取消", onClick = { resetForm() })
                            VaporTextButton(text = "测试连接", enabled = !testing, onClick = { runTest() })
                            VaporTextButton(text = "保存", onClick = { saveForm() })
                        }
                    }
                }
            }
        }

        item(key = "mcp-group-server") {
            VaporGroupTitle(title = "外部调用 Vapor", ghost = VaporGhostIcons.Shield)
        }
        item(key = "mcp-access-row") {
            SettingsCard {
                SettingsLinkRow(
                    title = "外部 MCP 调用",
                    value = levelLabel(security.accessLevel),
                    onClick = onOpenPrivacy,
                )
            }
        }
        item(key = "mcp-server-state") {
            val running = serverState.running
            val summary = when {
                security.accessLevel == McpSecuritySettings.LEVEL_OFF -> "已关闭"
                running -> "运行中 · 端口 ${serverState.port}"
                else -> "未运行"
            }
            SettingsCard {
                SettingsLinkRow(
                    title = "内置 MCP Server",
                    value = summary,
                    subtitle = when {
                        security.accessLevel == McpSecuritySettings.LEVEL_OFF -> null
                        running -> "POST /mcp · ${if (serverState.allowLan) "局域网" else "仅本机 127.0.0.1"} · Bearer 鉴权"
                        else -> serverState.lastError ?: "启动失败"
                    },
                    showChevron = false,
                )
                SettingsRowDivider()
                SettingsSwitchRow(
                    title = "允许局域网访问",
                    checked = mcp.allowLan,
                    onCheckedChange = { on -> viewModel.updateSettings(settings.copy(mcp = mcp.copy(allowLan = on))) },
                )
            }
        }
        if (security.accessLevel != McpSecuritySettings.LEVEL_OFF && serverState.running) {
            val endpoint = serverState.lanUrls.firstOrNull() ?: "http://127.0.0.1:${serverState.port}/mcp"
            val token = serverState.token.ifBlank { mcp.token }
            item(key = "mcp-connection-info") {
                SettingsCard {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        VaporText("连接信息", style = VaporType.Caption, color = VaporColors.OnSurfaceVariant)
                        VaporText(endpoint, style = VaporType.BodySmall, color = VaporColors.OnSurface)
                        if (serverState.lanUrls.size > 1) {
                            serverState.lanUrls.drop(1).forEach { url ->
                                VaporText(url, style = VaporType.Caption, color = VaporColors.TextTertiary)
                            }
                        }
                        VaporText(
                            text = if (showToken) token else token.replace(Regex("."), "•").take(24) + "…",
                            style = VaporType.Caption,
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            VaporTextButton(text = if (showToken) "隐藏 Token" else "显示 Token", onClick = { showToken = !showToken })
                            VaporTextButton(
                                text = "复制连接信息",
                                onClick = {
                                    // 复制界面列出的全部地址（多网卡 / 热点时会有多个 IP），而不是只复制第一个。
                                    val urls = serverState.lanUrls.ifEmpty { listOf(endpoint) }.distinct()
                                    context.copyToClipboard(
                                        VaporI18n.localize("地址：\n${urls.joinToString("\n")}\nToken：Bearer $token"),
                                    )
                                },
                            )
                            VaporTextButton(text = "重置 Token", isDanger = true, onClick = { confirmResetToken = true })
                        }
                    }
                }
            }
            }
        if (logs.isNotEmpty()) {
            item(key = "mcp-group-logs") {
                VaporGroupTitle(title = "最近调用", aside = "${logs.size} 条", ghost = VaporGhostIcons.Shield)
            }
            item(key = "mcp-logs-card") {
                val fmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
                SettingsCard {
                    Column {
                        logs.take(12).forEachIndexed { index, log ->
                            if (index > 0) SettingsRowDivider()
                            SettingsLinkRow(
                                title = log.tool,
                                value = if (log.ok) "${log.durationMs}ms" else log.outcome,
                                subtitle = "${fmt.format(Date(log.time))} · ${log.client} · ${log.outcome}",
                                showChevron = false,
                            )
                        }
                    }
                }
            }
        }
    }

    if (confirmDeleteId != null) {
        VaporConfirmDialog(
            title = "删除这个 MCP Server？",
            message = "删除后会断开连接并注销它注册的全部工具。",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                val id = confirmDeleteId
                confirmDeleteId = null
                viewModel.updateSettings(settings.copy(mcp = mcp.copy(servers = mcp.servers.filter { it.id != id })))
            },
            onDismiss = { confirmDeleteId = null },
        )
    }
    if (confirmResetToken) {
        VaporConfirmDialog(
            title = "重置访问 Token？",
            message = "旧 Token 立即失效，已连接的电脑端客户端需要重新填入新的 Token。",
            confirmText = "重置",
            danger = true,
            onConfirm = {
                confirmResetToken = false
                viewModel.updateSettings(
                    settings.copy(mcp = mcp.copy(token = McpServerRuntime.generateToken())),
                )
            },
            onDismiss = { confirmResetToken = false },
        )
    }
}