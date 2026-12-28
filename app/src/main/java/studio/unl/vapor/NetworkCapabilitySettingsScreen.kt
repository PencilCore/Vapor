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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.web.WebSearchConfig
import com.pencilcore.vapor.web.WebSearchResponse
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.LocalEmbeddedTopExtra
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporSubBar
import studio.unl.vapor.ui.components.VaporTabHost
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors

/** 网络能力页的两个切换 Tab：联网搜索 / 浏览器（与「库」同款胶囊分段条）。 */
private val NetworkCapabilityTabLabels = listOf("联网搜索", "浏览器")

/**
 * 设置 → 能力与性能 → 网络能力：原「联网搜索」与「浏览器」两个设置页收进同一入口，
 * 页内按「库」同款胶囊 Tab 切换（旧分区名 web_search / browser 都落到这一页）。
 * 0 联网搜索：启用开关 / 联网方式优先级 / 搜索服务商 / 接入配置 / 搜索行为 / 连接测试。
 * 1 浏览器：启用内置浏览器总开关 + 搜索引擎 / 默认访问方式 / User-Agent / 默认大小（与浏览器内「浏览器设置」同源）。
 */
@Composable
fun NetworkCapabilitySettingsScreen(
    settings: VaporSettings,
    enabled: Boolean,
    onSettingsChange: (VaporSettings) -> Unit,
    onTestSearch: suspend (WebSearchConfig) -> WebSearchResponse,
    onBack: () -> Unit,
) {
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
                label = "networkCapabilityTabContent",
                modifier = Modifier.fillMaxSize(),
                forward = { initial, target -> target > initial },
            ) { current ->
                when (current) {
                    0 -> VaporLazyPage(
                        title = "联网搜索",
                        onBack = onBack,
                        largeTitle = false,
                        contentPadding = vaporSettingsContentPadding(),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        embedded = true,
                        embeddedReserveDock = false,
                    ) {
                        item(key = "network-web-search") {
                            WebSearchSettingsBlocks(
                                settings = settings.webSearch,
                                enabled = enabled,
                                onTestSearch = onTestSearch,
                                onChange = { onSettingsChange(settings.copy(webSearch = it)) },
                            )
                        }
                    }
                    else -> {
                        val browser = settings.browser.normalized()
                        VaporLazyPage(
                            title = "浏览器",
                            onBack = onBack,
                            largeTitle = false,
                            contentPadding = vaporSettingsContentPadding(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            embedded = true,
                            embeddedReserveDock = false,
                        ) {
                            item(key = "network-browser") {
                                BrowserSettingsBlocks(
                                    settings = browser,
                                    onChange = { onSettingsChange(settings.copy(browser = it)) },
                                    header = {
                                        SettingsCard {
                                            SettingsSwitchRow(
                                                title = "启用内置浏览器",
                                                subtitle = "总开关 · browser",
                                                leadingIcon = Icons.Outlined.Language,
                                                checked = browser.enabled,
                                                onCheckedChange = { onSettingsChange(settings.copy(browser = browser.copy(enabled = it))) },
                                            )
                                        }
                                    },
                                )
                            }
                        }
                    }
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
                title = "网络能力",
                onBack = onBack,
            )
            VaporPillTabs(
                labels = NetworkCapabilityTabLabels,
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
            )
        }
    }
}

/** 设置首页「网络能力」入口右侧摘要：只保留两个开关状态（如「搜索开 · 浏览器开」）。 */
internal fun networkCapabilitySummary(settings: VaporSettings): String {
    val web = if (settings.webSearch.enabled) {
        VaporI18n.t("搜索开", "Search on")
    } else {
        VaporI18n.t("搜索关", "Search off")
    }
    val browser = if (settings.browser.normalized().enabled) {
        VaporI18n.t("浏览器开", "Browser on")
    } else {
        VaporI18n.t("浏览器关", "Browser off")
    }
    return "$web · $browser"
}