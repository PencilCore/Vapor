// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.pencilcore.vapor.data.FlashRecord
import kotlinx.coroutines.launch
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.knowledge.KnowledgeVault
import studio.unl.vapor.knowledge.TagField
import studio.unl.vapor.knowledge.TagFormat
import studio.unl.vapor.knowledge.TagTemplate
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.memory.memoryStructuredItems
import studio.unl.vapor.memory.validateFlashFieldItems
import studio.unl.vapor.memory.withFlashDefaultTime
import studio.unl.vapor.ui.components.LocalHomeTabActive
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporButtonStyle
import studio.unl.vapor.ui.components.VaporCard
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporScrollPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 闪记字段编辑页（「库 · 闪记」→ 闪记详情 → 结构化信息「编辑 / 手动填写」）。
 *
 * - 记录类型：从已有标签模板里选一个，字段随模板生成；切换类型时保留同名 key 的已填值；
 * - 字段草稿：按模板字段顺序、按类型填写（数字 / 日期时间 / 单选 / 是否 / 文本），任意字段都可手动填；
 * - 多条记录（如一次记多笔账）：每条一张卡片，可「添加一条」或删除这一条；
 * - 保存时归一化并写回闪记（[FlashBank.updateStructuredFields]），已记入的记录同步更新。
 */
@Composable
internal fun FlashFieldEditorPage(
    record: FlashRecord,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val tagStore = remember { KnowledgeVault.get(context) }
    val tagRevision by tagStore.revision.collectAsState()
    var tags by remember { mutableStateOf<List<TagTemplate>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var category by remember { mutableStateOf<String?>(null) }
    var items by remember { mutableStateOf<List<Map<String, String>>>(emptyList()) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(tagRevision) {
        val list = runCatching { tagStore.listTags() }.getOrDefault(emptyList())
        tags = list
        if (!loaded) {
            val existing = memoryStructuredItems(record)
            val matched = record.aiCategory?.takeIf { name -> list.any { it.name == name } }
            val initialTemplate = matched?.let { name -> list.firstOrNull { it.name == name } }
            category = matched
            items = existing.ifEmpty { listOf(emptyMap()) }.map { item ->
                if (initialTemplate != null) withFlashDefaultTime(initialTemplate, item, record.createdAt) else item
            }
            loaded = true
        }
    }

    fun selectCategory(tag: TagTemplate) {
        if (category == tag.name) return
        error = null
        category = tag.name
        // 切换记录类型：同 key 的已填值保留，其他旧字段丢掉；空项补上默认时间后仍算一条。
        val remapped = items.map { old ->
            val kept = LinkedHashMap<String, String>()
            tag.fields.forEach { field -> old[field.key]?.takeIf { it.isNotBlank() }?.let { kept[field.key] = it } }
            withFlashDefaultTime(tag, kept, record.createdAt)
        }
        items = remapped.ifEmpty { listOf(withFlashDefaultTime(tag, emptyMap(), record.createdAt)) }
    }

    fun setValue(index: Int, key: String, value: String) {
        items = items.mapIndexed { i, item -> if (i == index) item + (key to value) else item }
    }

    fun removeKey(index: Int, key: String) {
        items = items.mapIndexed { i, item -> if (i == index) item - key else item }
    }

    fun removeItem(index: Int) {
        val next = items.filterIndexed { i, _ -> i != index }
        items = next.ifEmpty { listOf(emptyMap()) }
    }

    fun addItem() {
        val current = category?.let { name -> tags.firstOrNull { it.name == name } }
        if (current == null) {
            error = "请先选择记录类型"
            return
        }
        items = items + withFlashDefaultTime(current, emptyMap(), record.createdAt)
    }

    val template = category?.let { name -> tags.firstOrNull { it.name == name } }

    fun save() {
        if (saving || !loaded) return
        val problem = validateFlashFieldItems(template, items)
        if (problem != null) {
            error = problem
            return
        }
        saving = true
        error = null
        scope.launch {
            val result = runCatching { FlashBank.updateStructuredFields(record.id, category, items) }
                .getOrElse { Result.failure(it) }
            saving = false
            result.fold(
                onSuccess = { onBack() },
                onFailure = { error = "保存失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    BackHandler(enabled = LocalHomeTabActive.current) { onBack() }

    VaporScrollPage(
        title = "编辑字段",
        onBack = null,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        embedded = true,
    ) {
        KnowledgeEmbeddedBar(
            title = "编辑字段",
            onBack = onBack,
            actions = {
                VaporTextButton(
                    text = if (saving) "保存中…" else "保存",
                    enabled = !saving && loaded,
                    onClick = { save() },
                )
            },
        )

        VaporGroupTitle(
            title = "记录类型",
            aside = category ?: "未选择",
            ghost = VaporIcons.Tag,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (tags.isEmpty()) {
            VaporText(
                text = "还没有记录类型",
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
            )
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                tags.forEach { tag ->
                    VaporChip(
                        text = tag.name,
                        selected = category == tag.name,
                        onClick = { selectCategory(tag) },
                    )
                }
            }
        }

        VaporGroupTitle(
            title = "字段",
            aside = template?.let { "${it.fields.size} 项" },
            ghost = VaporGhostIcons.Edit,
            modifier = Modifier.padding(top = 6.dp),
        )
        if (template != null) {
            items.forEachIndexed { index, item ->
                FlashFieldItemCard(
                    index = index,
                    total = items.size,
                    template = template,
                    values = item,
                    onChange = { key, value -> setValue(index, key, value) },
                    onRemoveKey = { key -> removeKey(index, key) },
                    onRemoveItem = { removeItem(index) },
                )
            }
            VaporButton(
                text = "添加一条",
                onClick = { addItem() },
                enabled = !saving,
                style = VaporButtonStyle.Ghost,
                modifier = Modifier.fillMaxWidth(),
            )
        } else if (items.any { item -> item.isNotEmpty() }) {
            // 原记录类型已被删掉：模板没了，把旧字段按 key 原样列出来手动改。
            FlashRawFieldsCard(
                items = items,
                onChange = { index, key, value -> setValue(index, key, value) },
                onRemoveKey = { index, key -> removeKey(index, key) },
            )
        } else {
            // 还没选记录类型：字段区留空。
        }

        error?.let { message ->
            VaporText(
                text = message,
                style = VaporType.BodySmall,
                color = VaporColors.Error,
            )
        }
        VaporButton(
            text = if (saving) "保存中…" else "保存",
            onClick = { save() },
            enabled = !saving && loaded,
            style = VaporButtonStyle.Primary,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(16.dp))
    }
}

/** 一条记录的字段卡片：按模板顺序渲染输入控件；模板之外的旧字段放在「其他字段」，可单独移除。 */
@Composable
private fun FlashFieldItemCard(
    index: Int,
    total: Int,
    template: TagTemplate,
    values: Map<String, String>,
    onChange: (String, String) -> Unit,
    onRemoveKey: (String) -> Unit,
    onRemoveItem: () -> Unit,
) {
    VaporCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (total > 1) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    VaporText(
                        text = "第 ${index + 1} 条",
                        modifier = Modifier.weight(1f),
                        style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                        color = VaporColors.Primary,
                    )
                    VaporIconButton(
                        icon = Icons.Outlined.Delete,
                        contentDescription = VaporI18n.localize("删除这一条"),
                        onClick = onRemoveItem,
                        buttonSize = 32.dp,
                        iconSize = 18.dp,
                        tint = VaporColors.TextTertiary,
                    )
                }
            }
            template.fields.forEach { field ->
                FlashFieldInput(
                    field = field,
                    value = values[field.key].orEmpty(),
                    onChange = { onChange(field.key, it) },
                )
            }
            val extraKeys = values.keys.filter { key -> template.field(key) == null }
            if (extraKeys.isNotEmpty()) {
                VaporText(
                    text = "其他字段",
                    style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                    color = VaporColors.OnSurfaceVariant,
                )
                extraKeys.forEach { key ->
                    FlashNamedTextInput(
                        label = key,
                        value = values[key].orEmpty(),
                        onChange = { onChange(key, it) },
                        onRemove = { onRemoveKey(key) },
                    )
                }
            }
        }
    }
}

/** 模板缺失时的旧字段卡片：按 key 原样编辑，可移除单个字段。 */
@Composable
private fun FlashRawFieldsCard(
    items: List<Map<String, String>>,
    onChange: (Int, String, String) -> Unit,
    onRemoveKey: (Int, String) -> Unit,
) {
    VaporCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items.forEachIndexed { index, item ->
                if (item.isEmpty()) return@forEachIndexed
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (items.size > 1) {
                        VaporText(
                            text = "第 ${index + 1} 条",
                            style = VaporType.Caption.copy(fontWeight = FontWeight.SemiBold),
                            color = VaporColors.Primary,
                        )
                    }
                    item.keys.forEach { key ->
                        FlashNamedTextInput(
                            label = key,
                            value = item[key].orEmpty(),
                            onChange = { onChange(index, key, it) },
                            onRemove = { onRemoveKey(index, key) },
                        )
                    }
                }
            }
        }
    }
}

/** 单个模板字段：标签（单位 + 必填星号）在上，按字段类型选输入控件。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FlashFieldInput(
    field: TagField,
    value: String,
    onChange: (String) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            VaporText(
                text = buildString {
                    append(field.label)
                    if (field.type == TagField.TYPE_NUMBER && field.unit.isNotBlank()) {
                        append("（").append(field.unit).append("）")
                    }
                },
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
            )
            if (field.required) {
                VaporText(text = "*", style = VaporType.BodySmall, color = VaporColors.Error)
            }
        }
        when {
            field.type == TagField.TYPE_ENUM && field.options.isNotEmpty() -> {
                val options = buildList {
                    addAll(field.options)
                    if (value.isNotBlank() && value !in field.options) add(value)
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    options.forEach { option ->
                        VaporChip(
                            text = option,
                            selected = value == option,
                            small = true,
                            onClick = { onChange(if (value == option) "" else option) },
                        )
                    }
                }
            }
            field.type == TagField.TYPE_BOOL -> {
                val flag = TagFormat.normalizeFlag(value)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    VaporChip(
                        text = "是",
                        selected = flag == "true",
                        small = true,
                        onClick = { onChange(if (flag == "true") "" else "true") },
                    )
                    VaporChip(
                        text = "否",
                        selected = flag == "false",
                        small = true,
                        onClick = { onChange(if (flag == "false") "" else "false") },
                    )
                }
            }
            else -> {
                val placeholder = when {
                    field.hint.isNotBlank() -> field.hint
                    field.type == TagField.TYPE_DATETIME -> "yyyy-MM-dd HH:mm"
                    else -> ""
                }
                FlashValueTextField(
                    value = value,
                    placeholder = placeholder,
                    keyboardType = if (field.type == TagField.TYPE_NUMBER) KeyboardType.Decimal else KeyboardType.Text,
                    onChange = onChange,
                )
            }
        }
    }
}

/** 带字段名的普通文本输入（模板外的旧字段 / 无模板的原始字段）。 */
@Composable
private fun FlashNamedTextInput(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            VaporText(
                text = label,
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall.copy(fontWeight = FontWeight.Medium),
                color = VaporColors.OnSurface,
            )
            VaporIconButton(
                icon = Icons.Outlined.Delete,
                contentDescription = VaporI18n.localize("删除字段"),
                onClick = onRemove,
                buttonSize = 28.dp,
                iconSize = 16.dp,
                tint = VaporColors.TextTertiary,
            )
        }
        FlashValueTextField(
            value = value,
            placeholder = "",
            keyboardType = KeyboardType.Text,
            onChange = onChange,
        )
    }
}

@Composable
private fun FlashValueTextField(
    value: String,
    placeholder: String,
    keyboardType: KeyboardType,
    onChange: (String) -> Unit,
) {
    VaporTextField(
        value = value,
        onValueChange = { onChange(it.take(120)) },
        modifier = Modifier.fillMaxWidth(),
        placeholder = placeholder,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
    )
}