// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import studio.unl.vapor.ui.components.LocalEmbeddedTopExtra
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSubBar
import studio.unl.vapor.ui.components.VaporTabHost
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors

/** 隐私页的两个切换 Tab：工具调用审批 / 外部 MCP 调用。 */
private val PrivacyTabLabels = listOf("工具调用审批", "外部 MCP 调用")

/**
 * 隐私入口（设置 → 安全 → 隐私）。
 * 顶部两个切换 Tab，直接切到对应内容：
 * 0 工具调用审批（应用内敏感工具弹窗）
 * 1 外部 MCP 调用（访问档位、排除工具与明文 HTTP 网络开关）
 * 系统级授权（普通 / 无障碍 / Shizuku / Root）已拆到独立的二级菜单「设置 → 安全 → 权限」。
 */
@Composable
fun PrivacyScreen(
    settings: VaporSettings,
    tools: List<OrchestrationToolInfo>,
    enabled: Boolean,
    onSettingsChange: (VaporSettings) -> Unit,
    onBack: () -> Unit,
) {
    val mcpSecurity = settings.mcp.security
    val mcpAllowed = studio.unl.vapor.mcp.McpPermissionGate.allowedToolNames(
        mcpSecurity.accessLevel,
        mcpSecurity.excludedTools,
        tools.filter { it.enabled }.map { it.name },
    )
    var tab by rememberSaveable { mutableIntStateOf(0) }
    // 子页按嵌入式 LazyPage 排版：56dp 顶栏 + 12dp 留白 + 本偏移 = 实际固定头（64dp 顶栏 + 44dp 页签 + 8dp 间距）。
    val tabExtraTop = 48.dp
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VaporColors.Surface),
    ) {
        CompositionLocalProvider(LocalEmbeddedTopExtra provides tabExtraTop) {
            VaporTabHost(
                targetState = tab,
                label = "privacyTabContent",
                modifier = Modifier.fillMaxSize(),
                forward = { initial, target -> target > initial },
            ) { current ->
                when (current) {
                    0 -> ToolApprovalSettingsScreen(
                        approval = settings.toolApproval,
                        tools = tools,
                        enabled = enabled,
                        onChange = { onSettingsChange(settings.copy(toolApproval = it)) },
                        onBack = onBack,
                        embedded = true,
                    )
                    else -> McpAndNetworkSettingsScreen(
                        privacy = settings.privacy,
                        onPrivacyChange = { onSettingsChange(settings.copy(privacy = it)) },
                        mcp = settings.mcp,
                        mcpAllowedTools = mcpAllowed,
                        onMcpChange = { onSettingsChange(settings.copy(mcp = it)) },
                        onBack = onBack,
                        embedded = true,
                    )
                }
            }
        }
        // 固定头部：返回顶栏 + 两个切换页签；实色底避免列表内容滚动时从文字下方透出。
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(VaporColors.Surface)
                .windowInsetsPadding(WindowInsets.statusBars),
        ) {
            VaporSubBar(
                title = "隐私",
                onBack = onBack,
            )
            VaporPillTabs(
                labels = PrivacyTabLabels,
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
            )
        }
    }
}

/**
 * 外部 MCP 调用与网络设置页：访问档位（唯一的访问档位入口；Server 管理与连接信息在 设置 → MCP）、
 * 排除工具，以及明文 HTTP 网络开关。
 */
@Composable
private fun McpAndNetworkSettingsScreen(
    privacy: PrivacySettings,
    onPrivacyChange: (PrivacySettings) -> Unit,
    mcp: McpSettings,
    mcpAllowedTools: List<String>,
    onMcpChange: (McpSettings) -> Unit,
    onBack: () -> Unit,
    embedded: Boolean = false,
) {
    val normalized = privacy.normalized()
    var mcpAdvancedOpen by remember { mutableStateOf(false) }
    var confirmMcpFull by remember { mutableStateOf(false) }
    val mcpSecurity = mcp.security.normalized()
    val mcpLevelLabel = when (mcpSecurity.accessLevel) {
        McpSecuritySettings.LEVEL_READ_ONLY -> "只读"
        McpSecuritySettings.LEVEL_STANDARD -> "标准"
        McpSecuritySettings.LEVEL_FULL -> "完全"
        else -> "关闭"
    }
    fun applyMcpSecurity(next: McpSecuritySettings) {
        onMcpChange(mcp.copy(security = next.normalized()))
    }
    fun selectMcpLevel(level: String) {
        if (level == McpSecuritySettings.LEVEL_FULL && mcpSecurity.accessLevel != level) {
            confirmMcpFull = true
        } else {
            applyMcpSecurity(mcpSecurity.copy(accessLevel = level))
        }
    }

    VaporLazyPage(
        title = "外部 MCP 调用",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        embedded = embedded,
        embeddedReserveDock = false,
    ) {
        // ── 外部 MCP 调用（唯一的访问档位入口；Server 管理与连接信息在 设置 → MCP） ──
        item(key = "group-mcp-access") {
            VaporGroupTitle(
                title = "外部 MCP 调用",
                aside = mcpLevelLabel,
                ghost = VaporGhostIcons.Shield,
            )
        }
        item(key = "card-mcp-levels") {
            SettingsCard {
                Column {
                    listOf(
                        McpSecuritySettings.LEVEL_OFF to "关闭（默认）",
                        McpSecuritySettings.LEVEL_READ_ONLY to "只读",
                        McpSecuritySettings.LEVEL_STANDARD to "标准（推荐）",
                        McpSecuritySettings.LEVEL_FULL to "完全（需二次确认）",
                    ).forEachIndexed { index, (level, title) ->
                        if (index > 0) SettingsRowDivider()
                        SettingsLinkRow(
                            title = if (mcpSecurity.accessLevel == level) "✓ $title" else title,
                            titleColor = if (mcpSecurity.accessLevel == level) VaporColors.Primary else VaporColors.OnSurface,
                            showChevron = false,
                            onClick = { selectMcpLevel(level) },
                        )
                    }
                }
            }
        }
        if (mcpSecurity.accessLevel != McpSecuritySettings.LEVEL_OFF) {
            item(key = "mcp-advanced-row") {
                SettingsCard {
                    SettingsLinkRow(
                        title = "高级 · 排除工具（只做减法）",
                        value = "${mcpSecurity.excludedTools.size} 个",
                        onClick = { mcpAdvancedOpen = !mcpAdvancedOpen },
                    )
                }
            }
            if (mcpAdvancedOpen) {
                item(key = "mcp-advanced-card") {
                    SettingsCard {
                        Column {
                            if (mcpAllowedTools.isEmpty()) {
                                SettingsLinkRow(
                                    title = "当前档位没有可对外暴露的工具",
                                    showChevron = false,
                                )
                            } else {
                                mcpAllowedTools.take(80).forEachIndexed { index, name ->
                                    if (index > 0) SettingsRowDivider()
                                    val excluded = name in mcpSecurity.excludedTools
                                    SettingsSwitchRow(
                                        title = name,
                                        checked = !excluded,
                                        onCheckedChange = { allowed ->
                                            val next = if (allowed) mcpSecurity.excludedTools - name else mcpSecurity.excludedTools + name
                                            applyMcpSecurity(mcpSecurity.copy(excludedTools = next))
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // ── 网络 ──
        item(key = "group-network") {
            VaporGroupTitle(title = "网络", ghost = VaporGhostIcons.Tune)
        }
        item(key = "card-network") {
            SettingsCard {
                SettingsSwitchRow(
                    title = "允许明文 HTTP 连接远程模型",
                    checked = normalized.allowInsecureHttp,
                    onCheckedChange = { onPrivacyChange(normalized.copy(allowInsecureHttp = it)) },
                )
            }
        }
    }

    if (confirmMcpFull) {
        VaporConfirmDialog(
            title = "开启「完全」档？",
            message = "外部 MCP 客户端可以直接执行 vapor_task、调用除永久禁止清单外的全部工具；命中支付 / 转账 / 登录 / 验证码 / 风控页面时不再逐次让你确认，只在返回里附带 warning。请只在完全信任当前连接的客户端时开启。",
            confirmText = "开启完全档",
            danger = true,
            onConfirm = {
                confirmMcpFull = false
                applyMcpSecurity(mcpSecurity.copy(accessLevel = McpSecuritySettings.LEVEL_FULL))
            },
            onDismiss = { confirmMcpFull = false },
        )
    }
}