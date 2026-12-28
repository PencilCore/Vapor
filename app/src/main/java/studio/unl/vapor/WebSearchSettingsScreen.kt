// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Language
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.web.WebPreferIds
import com.pencilcore.vapor.web.WebProviderIds
import com.pencilcore.vapor.web.WebSearchConfig
import com.pencilcore.vapor.web.WebSearchResponse
import com.pencilcore.vapor.web.WebToolException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/** 联网搜索独立页（编排 → 工具 → 联网搜索设置复用）；设置首页入口已统一为「网络能力」页。 */
@Composable
fun WebSearchSettingsScreen(
    settings: WebSearchConfig,
    enabled: Boolean,
    onTestSearch: suspend (WebSearchConfig) -> WebSearchResponse,
    onChange: (WebSearchConfig) -> Unit,
    onBack: () -> Unit,
) {
    VaporLazyPage(
        title = "联网搜索",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "web-search-settings") {
            WebSearchSettingsBlocks(
                settings = settings,
                enabled = enabled,
                onTestSearch = onTestSearch,
                onChange = onChange,
            )
        }
    }
}

/**
 * 联网搜索设置正文：启用与后端 / 接入配置 / 搜索行为 / 连接测试四个分组。
 * 独立成块，便于「网络能力」页把联网搜索与浏览器合并到同一入口；[firstGroupTitle] 控制首组标题
 * （独立页沿用「启用与后端」，合并页改为「联网搜索」作为分区名）。
 */
@Composable
internal fun WebSearchSettingsBlocks(
    settings: WebSearchConfig,
    enabled: Boolean,
    onTestSearch: suspend (WebSearchConfig) -> WebSearchResponse,
    onChange: (WebSearchConfig) -> Unit,
    modifier: Modifier = Modifier,
    firstGroupTitle: String = "启用与后端",
) {
    val config = settings.clamped()
    val scope = rememberCoroutineScope()

    // 文本输入保留本地原始内容，提交时由 clamped() 统一 trim / 去尾斜杠。
    var apiKey by remember { mutableStateOf(config.apiKey) }
    var baseUrl by remember { mutableStateOf(config.baseUrl) }
    var maxResults by remember { mutableFloatStateOf(config.maxResults.toFloat()) }
    var timeoutSec by remember { mutableFloatStateOf(config.timeoutSec.toFloat()) }

    var testing by remember { mutableStateOf(false) }
    var testOk by remember { mutableStateOf<Boolean?>(null) }
    var testMessage by remember { mutableStateOf<String?>(null) }

    fun commit(next: WebSearchConfig) = onChange(next.clamped())

    val preferIndex = WebPreferIds.ALL.indexOf(config.prefer).coerceAtLeast(0)
    val isSearxng = config.provider == WebProviderIds.SEARXNG
    val needsApiKey = config.provider == WebProviderIds.TAVILY || config.provider == WebProviderIds.BOCHA
    val baseUrlLabel = if (isSearxng) "实例地址（Base URL，必填）" else "自定义端点（可选）"
    val baseUrlPlaceholder = when (config.provider) {
        WebProviderIds.SEARXNG -> "https://searx.example.com"
        WebProviderIds.BOCHA -> "https://api.bochaai.com"
        WebProviderIds.DUCKDUCKGO -> "https://html.duckduckgo.com"
        WebProviderIds.BING -> "https://www.bing.com"
        else -> "https://api.tavily.com"
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        VaporGroupTitle(title = firstGroupTitle, ghost = VaporGhostIcons.Search)
        SettingsCard {
            Column {
                SettingsSwitchRow(
                    title = "启用联网搜索",
                    leadingIcon = Icons.Outlined.Language,
                    checked = config.enabled,
                    enabled = enabled,
                    onCheckedChange = { commit(config.copy(enabled = it)) },
                )
                SettingsRowDivider()
                SettingsSegmentBlock(
                    title = "联网方式优先级",
                    tabs = WebPreferIds.ALL.map { WebPreferIds.label(it) },
                    selectedIndex = preferIndex,
                    enabled = enabled,
                    onSelect = { index -> commit(config.copy(prefer = WebPreferIds.ALL[index])) },
                )
                SettingsRowDivider()
                SearchProviderBlock(
                    selected = config.provider,
                    enabled = enabled,
                    onSelect = { provider ->
                        commit(config.copy(provider = provider))
                        testOk = null
                        testMessage = null
                    },
                )
            }
        }

        VaporGroupTitle(
            title = if (needsApiKey) "接入配置" else "接入配置（免 Key）",
            ghost = VaporGhostIcons.Key,
        )
        SettingsCard {
            Column {
                if (needsApiKey) {
                    SettingsFieldBlock(
                        label = "API Key",
                        value = apiKey,
                        onValueChange = { value ->
                            apiKey = value
                            commit(config.copy(apiKey = value))
                        },
                        placeholder = "粘贴 API Key",
                        enabled = enabled,
                        visualTransformation = PasswordVisualTransformation(),
                    )
                    SettingsRowDivider()
                }
                SettingsFieldBlock(
                    label = baseUrlLabel,
                    value = baseUrl,
                    onValueChange = { value ->
                        baseUrl = value
                        commit(config.copy(baseUrl = value))
                    },
                    placeholder = baseUrlPlaceholder,
                    enabled = enabled,
                )
            }
        }

        VaporGroupTitle(title = "搜索行为", ghost = VaporGhostIcons.Tune)
        SettingsCard {
            Column {
                SettingsSliderBlock(
                    title = "单次结果数",
                    valueText = "${maxResults.roundToInt()} 条",
                    value = maxResults,
                    valueRange = WebSearchConfig.MIN_RESULTS.toFloat()..WebSearchConfig.MAX_RESULTS.toFloat(),
                    enabled = enabled,
                    onValueChange = { maxResults = it },
                    onValueChangeFinished = { commit(config.copy(maxResults = maxResults.roundToInt())) },
                )
                SettingsRowDivider()
                SettingsSliderBlock(
                    title = "请求超时",
                    valueText = "${timeoutSec.roundToInt()} 秒",
                    value = timeoutSec,
                    valueRange = 5f..30f,
                    enabled = enabled,
                    onValueChange = { timeoutSec = it },
                    onValueChangeFinished = { commit(config.copy(timeoutSec = timeoutSec.roundToInt())) },
                )
            }
        }

        VaporGroupTitle(title = "连接测试", ghost = VaporGhostIcons.Bolt)
        SettingsCard {
            SettingsActionBlock {
                VaporButton(
                    text = if (testing) "正在测试…" else "测试搜索",
                    enabled = enabled && !testing,
                    onClick = {
                        if (!testing) {
                            testing = true
                            testOk = null
                            testMessage = null
                            scope.launch {
                                val draft = config.copy(apiKey = apiKey, baseUrl = baseUrl).clamped()
                                try {
                                    val startedAt = System.currentTimeMillis()
                                    val response = onTestSearch(draft)
                                    val elapsed = System.currentTimeMillis() - startedAt
                                    testOk = true
                                    val first = response.results.firstOrNull()
                                    testMessage = buildString {
                                        append("成功 · ").append(WebProviderIds.label(response.provider))
                                        append(" · 命中 ").append(response.results.size).append(" 条")
                                        append(" · 耗时 ").append(elapsed).append(" ms")
                                        if (first != null) {
                                            append("\n首条：").append(first.title).append('\n').append(first.url)
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: WebToolException) {
                                    testOk = false
                                    testMessage = e.message ?: "测试失败"
                                } catch (e: Exception) {
                                    testOk = false
                                    testMessage = "测试失败：${e.message ?: "未知错误"}"
                                } finally {
                                    testing = false
                                }
                            }
                        }
                    },
                )
                val message = testMessage
                if (message != null) {
                    VaporText(
                        text = message,
                        modifier = Modifier.padding(top = 10.dp),
                        style = VaporType.BodySmall,
                        color = if (testOk == true) VaporColors.Primary else VaporColors.Error,
                    )
                }
            }
        }
    }
}

/** 搜索服务商单选：可换行的胶囊，服务商增多时不会被等宽页签挤到截断。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchProviderBlock(
    selected: String,
    enabled: Boolean,
    onSelect: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        SettingsBlockHeader(title = "搜索服务商", enabled = enabled)
        Spacer(Modifier.height(8.dp))
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WebProviderIds.ALL.forEach { id ->
                VaporChip(
                    text = WebProviderIds.label(id),
                    selected = selected == id,
                    enabled = enabled,
                    small = true,
                    onClick = { onSelect(id) },
                )
            }
        }
    }
}