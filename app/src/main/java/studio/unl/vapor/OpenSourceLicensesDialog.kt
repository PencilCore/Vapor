// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporType

/** 开源许可页面里的一条文档：可以是第三方声明章节，也可以是一份许可全文。 */
internal data class LicenseDocument(
    val id: String,
    val title: String,
    val tags: List<String>,
    val body: String,
)

/** 打包在 assets/licenses 下的全部许可内容，加载后按「声明章节」与「许可全文」分组展示。 */
internal data class LicenseCatalog(
    val sections: List<LicenseDocument>,
    val fullTexts: List<LicenseDocument>,
    val error: String? = null,
) {
    val totalCount: Int get() = sections.size + fullTexts.size

    fun find(id: String?): LicenseDocument? {
        if (id == null) return null
        return sections.firstOrNull { it.id == id } ?: fullTexts.firstOrNull { it.id == id }
    }
}

/**
 * 开源许可页：不再把所有声明和全文拼成一大段纯文本，而是按「第三方组件与素材 / 许可全文」分卡片浏览，
 * 每张卡片展示许可证标签，点进去查看可选中复制的原文，顶部支持关键词过滤。
 * 资产由 Gradle 任务 `generateLicenseAssets` 在构建时从仓库同步到 assets/licenses/。
 */
@Composable
internal fun OpenSourceLicensesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    var catalog by remember { mutableStateOf<LicenseCatalog?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) {
            runCatching { LicenseCatalogLoader.load(context) }
        }
        loaded.onSuccess { catalog = it }
        loaded.onFailure {
            catalog = LicenseCatalog(emptyList(), emptyList(), error = "无法读取许可文件")
            loadError = it.message
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = VaporColors.Surface) {
            val selected = catalog?.find(selectedId)
            if (selected != null) {
                LicenseDetailPage(
                    document = selected,
                    onBack = { selectedId = null },
                    onDismiss = onDismiss,
                )
            } else {
                LicenseOverviewPage(
                    catalog = catalog,
                    loadError = loadError,
                    query = query,
                    onQueryChange = { query = it },
                    onOpenDocument = { selectedId = it.id },
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun LicenseOverviewPage(
    catalog: LicenseCatalog?,
    loadError: String?,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenDocument: (LicenseDocument) -> Unit,
    onDismiss: () -> Unit,
) {
    val trimmedQuery = query.trim()
    val sections = catalog?.sections.orEmpty().filter { doc ->
        trimmedQuery.isEmpty() || doc.matches(trimmedQuery)
    }
    val fullTexts = catalog?.fullTexts.orEmpty().filter { doc ->
        trimmedQuery.isEmpty() || doc.matches(trimmedQuery)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VaporText(
                text = "开源许可",
                style = VaporType.PageTitle,
                color = VaporColors.OnSurface,
                modifier = Modifier.weight(1f),
            )
            VaporTextButton(text = "关闭", onClick = onDismiss)
        }

        if (catalog == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = VaporColors.Primary)
            }
            return@Column
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "summary") {
                LicenseSummaryCard()
            }
            if (catalog.totalCount > 0) {
                item(key = "search") {
                    VaporSearchField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "搜索许可",
                    )
                }
            }

            val showEmpty = catalog.totalCount > 0 && sections.isEmpty() && fullTexts.isEmpty()
            if (showEmpty) {
                item(key = "empty") {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        VaporText(
                            text = "没有匹配的许可",
                            style = VaporType.Body,
                            color = VaporColors.OnSurfaceVariant,
                        )
                    }
                }
            }

            if (sections.isNotEmpty()) {
                item(key = "sections-header") {
                    LicenseGroupHeader(text = "第三方组件与素材")
                }
                items(sections, key = { it.id }) { doc ->
                    LicenseRowCard(document = doc, onClick = { onOpenDocument(doc) })
                }
            }
            if (fullTexts.isNotEmpty()) {
                item(key = "full-header") {
                    LicenseGroupHeader(text = "许可全文")
                }
                items(fullTexts, key = { it.id }) { doc ->
                    LicenseRowCard(document = doc, onClick = { onOpenDocument(doc) })
                }
            }
            if (catalog.error != null) {
                item(key = "error") {
                    LicenseInfoCard(
                        title = catalog.error,
                        body = loadError?.takeIf { it.isNotBlank() },
                        tint = VaporColors.Error,
                    )
                }
            }
        }
    }
}

@Composable
private fun LicenseSummaryCard() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(VaporCorners.Pill)
                    .background(VaporColors.PrimaryTint),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = VaporIcons.Shield,
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = VaporColors.Primary,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VaporText(text = "Vapor", style = VaporType.PageTitle, color = VaporColors.OnSurface, localize = false)
                VaporText(
                    text = "v${BuildConfig.VERSION_NAME}",
                    style = VaporType.Caption,
                    color = VaporColors.OnSurfaceVariant,
                    localize = false,
                )
            }
            LicenseTagChip(text = "GPL-3.0")
        }
        VaporText(
            text = "Vapor 以 GNU General Public License v3.0 发布，以下列出随应用分发的第三方组件、素材与许可全文。",
            style = VaporType.BodySmall,
            color = VaporColors.OnSurfaceVariant,
        )
    }
}

@Composable
private fun LicenseGroupHeader(text: String) {
    VaporText(
        text = text,
        style = VaporType.GroupTitle,
        color = VaporColors.OnSurfaceVariant,
        modifier = Modifier.padding(top = 10.dp, start = 2.dp, bottom = 2.dp),
    )
}

@Composable
private fun LicenseRowCard(document: LicenseDocument, onClick: () -> Unit) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(start = 14.dp, end = 10.dp, top = 13.dp, bottom = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            VaporText(
                text = document.title,
                style = VaporType.ItemHeadline,
                color = VaporColors.OnSurface,
                maxLines = 2,
            )
            if (document.tags.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    document.tags.take(3).forEach { tag -> LicenseTagChip(text = tag) }
                }
            }
        }
        VaporIcon(
            imageVector = VaporIcons.ChevronRight,
            contentDescription = null,
            modifier = Modifier.padding(start = 8.dp).size(20.dp),
            tint = VaporColors.TextTertiary,
        )
    }
}

@Composable
private fun LicenseTagChip(text: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(VaporColors.PrimaryTint)
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(fontSize = 10.sp, lineHeight = 14.sp),
            color = VaporColors.Primary,
            localize = false,
        )
    }
}

@Composable
private fun LicenseInfoCard(title: String, body: String?, tint: Color) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporText(text = title, style = VaporType.ItemHeadline, color = tint)
        if (body != null) {
            VaporText(text = body, style = VaporType.BodySmall, color = VaporColors.OnSurfaceVariant)
        }
    }
}

@Composable
private fun LicenseDetailPage(
    document: LicenseDocument,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .systemBarsPadding()
            .padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(VaporCorners.Pill)
                    .vaporPressOverlay(interaction)
                    .vaporClickable(interaction, onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = VaporIcons.Back,
                    contentDescription = "返回",
                    modifier = Modifier.size(22.dp),
                    tint = VaporColors.OnSurface,
                )
            }
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                VaporText(
                    text = document.title,
                    style = VaporType.ItemHeadline,
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                )
                if (document.tags.isNotEmpty()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        document.tags.take(3).forEach { tag -> LicenseTagChip(text = tag) }
                    }
                }
            }
            VaporTextButton(text = "关闭", onClick = onDismiss)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(top = 6.dp)
                .clip(VaporCorners.Soft)
                .background(VaporColors.Surface1)
                .border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
        ) {
            SelectionContainer {
                Text(
                    text = document.body,
                    color = VaporColors.OnSurfaceVariant,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp,
                )
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun LicenseDocument.matches(query: String): Boolean =
    title.contains(query, ignoreCase = true) ||
        tags.any { it.contains(query, ignoreCase = true) } ||
        body.contains(query, ignoreCase = true)

/** 从 assets/licenses 中读取声明与许可全文；解析函数保持纯逻辑，便于单测。 */
internal object LicenseCatalogLoader {
    private val tagRegex = Regex(
        """(?i)\b(Apache(?:[- ]License(?:,?[- ]Version)?[- ]2\.0|[- ]2\.0)?|MIT|GPL[- ]?v?3\.0|GPL[- ]?v?2\.0|GNU General Public License v?[23]\.0|LGPL[- ]?[23]\.1|BSD[- ]?[23][- ]?Clause|MPL[- ]?2\.0|OFL[- ]?1\.1|SIL Open Font License(?: 1\.1)?|ISC|Unlicense|CC0|CC[- ]BY[- ]4\.0)\b""",
    )

    fun load(context: Context): LicenseCatalog {
        val assets = context.assets
        val notices = readAsset(assets, "licenses/THIRD_PARTY_NOTICES.md").orEmpty()
        val sections = runCatching { parseSections(notices) }.getOrDefault(emptyList())
        val fullTexts = buildList {
            readAsset(assets, "licenses/LICENSE.txt")?.let {
                add(LicenseDocument("full-app-license", "Vapor", listOf("GPL-3.0"), it))
            }
            val names = runCatching { assets.list("licenses/docs/licenses")?.sorted().orEmpty() }
                .getOrDefault(emptyList())
            names.filter { it.endsWith(".txt", ignoreCase = true) }.forEach { name ->
                readAsset(assets, "licenses/docs/licenses/$name")?.let { text ->
                    val (title, tags) = licenseDocMeta(name)
                    add(LicenseDocument("full-doc-$name", title, tags, text))
                }
            }
            readAsset(assets, "licenses/proot-5.1.107.92.txt")?.let {
                add(LicenseDocument("full-proot", "proot 5.1.107.92", listOf("GPL-2.0"), it))
            }
            readAsset(assets, "zonos3/LICENSE-MIT.txt")?.let {
                add(LicenseDocument("full-zonos-mit", "ZONOS3-MIT", listOf("MIT"), it))
            }
            readAsset(assets, "zonos3/NOTICE.txt")?.let {
                add(LicenseDocument("full-zonos-notice", "ZONOS3 NOTICE", emptyList(), it))
            }
        }
        return LicenseCatalog(sections = sections, fullTexts = fullTexts)
    }

    private fun readAsset(assets: android.content.res.AssetManager, path: String): String? =
        runCatching { assets.open(path).bufferedReader().use { it.readText() } }.getOrNull()

    /** 解析 THIRD_PARTY_NOTICES.md 中 `## ` 开头的章节；首段总说明不作为独立章节。 */
    fun parseSections(notices: String): List<LicenseDocument> {
        val out = mutableListOf<LicenseDocument>()
        var title: String? = null
        val body = StringBuilder()
        fun flush() {
            val currentTitle = title ?: return
            val rawBody = body.toString().trim()
            if (rawBody.isEmpty()) return
            out += LicenseDocument(
                id = "notice-${out.size}",
                title = cleanInline(currentTitle),
                tags = extractLicenseTags(rawBody),
                body = renderNoticeBody(rawBody),
            )
        }
        notices.lines().forEach { line ->
            if (line.startsWith("## ")) {
                flush()
                title = line.removePrefix("## ").trim()
                body.clear()
            } else if (title != null) {
                body.append(line).append('\n')
            }
        }
        flush()
        return out
    }

    /** 从一段声明文本里提取许可证短标签（MIT / Apache-2.0 / GPL-3.0 / OFL-1.1 等）。 */
    fun extractLicenseTags(text: String): List<String> {
        val found = LinkedHashSet<String>()
        tagRegex.findAll(text).forEach { match ->
            val tag = normalizeTag(match.groupValues[1])
            if (tag != null) found += tag
        }
        return found.take(5).toList()
    }

    private fun normalizeTag(raw: String): String? {
        val value = raw.trim()
        return when {
            value.startsWith("Apache", ignoreCase = true) -> "Apache-2.0"
            value.equals("MIT", ignoreCase = true) -> "MIT"
            value.startsWith("GNU General Public License", ignoreCase = true) && value.contains("3") -> "GPL-3.0"
            value.startsWith("GNU General Public License", ignoreCase = true) -> "GPL-2.0"
            value.startsWith("GPL", ignoreCase = true) && value.contains("3") -> "GPL-3.0"
            value.startsWith("GPL", ignoreCase = true) && value.contains("2") -> "GPL-2.0"
            value.startsWith("LGPL", ignoreCase = true) -> "LGPL"
            value.startsWith("BSD", ignoreCase = true) -> "BSD"
            value.startsWith("MPL", ignoreCase = true) -> "MPL-2.0"
            value.startsWith("OFL", ignoreCase = true) || value.startsWith("SIL", ignoreCase = true) -> "OFL-1.1"
            value.equals("ISC", ignoreCase = true) -> "ISC"
            value.equals("Unlicense", ignoreCase = true) -> "Unlicense"
            value.equals("CC0", ignoreCase = true) -> "CC0"
            value.startsWith("CC", ignoreCase = true) -> "CC-BY-4.0"
            else -> null
        }
    }

    private fun cleanInline(text: String): String =
        text.replace("**", "").replace("`", "").trim()

    /** 声明正文去掉 Markdown 代码围栏与加粗标记，保留原有段落与缩进。 */
    private fun renderNoticeBody(text: String): String =
        text.lines()
            .filterNot { it.trim().startsWith("```") }
            .joinToString("\n")
            .replace("**", "")
            .trim()

    private fun licenseDocMeta(fileName: String): Pair<String, List<String>> {
        val stem = fileName.removeSuffix(".txt")
        return when {
            stem == "Apache-2.0" -> "Apache License 2.0" to listOf("Apache-2.0")
            stem == "OFL-KaTeXFonts" -> "SIL Open Font License 1.1 · KaTeX Fonts" to listOf("OFL-1.1")
            stem.startsWith("MIT-") -> {
                val name = when (val raw = stem.removePrefix("MIT-")) {
                    "ONNXRuntime" -> "ONNX Runtime"
                    "SileroVAD" -> "Silero VAD"
                    else -> raw
                }
                "MIT · $name" to listOf("MIT")
            }
            else -> stem to emptyList()
        }
    }
}