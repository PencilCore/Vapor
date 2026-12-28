// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEmptyState
import studio.unl.vapor.ui.components.VaporGhostIcons
import studio.unl.vapor.ui.components.VaporGroupTitle
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporLazyPage
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.vaporSettingsContentPadding
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType

/**
 * 设置 → 交互 → 人格：所有人格的新建 / 编辑 / 选择 / 删除都在这里完成（对话页下拉只负责选择）。
 * - 新对话默认：点选「默认人格」或某个人格，决定新建对话时默认选用谁（对话里仍可切换）；预设人格在下方列表里点整行选用。
 * - 我的人格：固定第一行是内置「默认人格」——可点铅笔改它的头像 / 简介 / 风格标签 / 人格设定 / 对话示例（改过才生效，
 *   不含角色扮演字段），改过后行尾多出「恢复默认」，也可在编辑弹层里一键恢复出厂默认；其下是自定义人格，
 *   点整行即选用为「新对话默认」（选中行主色浅底 + 对勾），行尾铅笔编辑、垃圾桶删除（带确认）；
 * - 预设人格：内置只读、可直接选用；行尾滑杆按钮为它写覆盖提示词（追加在预设原文之后、冲突时优先），加号把它套用为新人格；
 * - 全局覆盖：对所有会话、所有人格生效的一段覆盖提示词（含默认人格），冲突时优先级最高。
 * 编辑与新建复用 PersonaUi 里的 [PersonaEditorHost]，预设覆盖提示词复用 [PersonaOverrideSheet]。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonaSettingsScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
) {
    val personas = viewModel.personas
    val pendingId = viewModel.defaultNewChatPersonaId
    var editTarget by remember { mutableStateOf<PersonaEditTarget?>(null) }
    var overrideTarget by remember { mutableStateOf<PersonaPreset?>(null) }
    var pendingDelete by remember { mutableStateOf<Persona?>(null) }
    var pendingResetDefault by remember { mutableStateOf(false) }
    val conversationCounts = remember(viewModel.conversations) {
        viewModel.conversations
            .mapNotNull { it.personaId?.takeIf { id -> id.isNotBlank() } }
            .groupingBy { it }
            .eachCount()
    }
    // 未绑定人格（personaId 为空）的会话都算在「默认人格」名下。
    val defaultUsageCount = remember(viewModel.conversations) {
        viewModel.conversations.count { it.personaId.isNullOrBlank() }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // 导入角色卡：PNG（内嵌 chara 块）或 JSON（V1 / V2 / V3），读字节后交给解析器。
    val cardImporter = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri: android.net.Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes == null) {
                android.widget.Toast.makeText(context, VaporI18n.localize("读不到这个文件"), android.widget.Toast.LENGTH_SHORT).show()
                return@launch
            }
            val parsed = CharacterCard.parseBytes(bytes, uri.lastPathSegment.orEmpty())
            if (parsed == null) {
                android.widget.Toast.makeText(context, VaporI18n.localize("不是可识别的角色卡（需要 SillyTavern PNG / JSON）"), android.widget.Toast.LENGTH_LONG).show()
                return@launch
            }
            val isPng = bytes.size > 8 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte()
            val saved = viewModel.importPersonaCard(parsed, avatarBytes = if (isPng) bytes else null)
            android.widget.Toast.makeText(context, VaporI18n.localize("已导入角色卡：${saved.name}"), android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    // 用户头像：选图后先进入正方形裁剪弹层，确认裁剪后直接落盘并更新用户人设。
    var userAvatarCrop by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val userAvatarPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) { decodeAvatarSourceBitmap(context, uri) }
                if (bitmap != null) {
                    userAvatarCrop = bitmap
                } else {
                    android.widget.Toast.makeText(
                        context,
                        VaporI18n.localize("无法读取这张图片"),
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    VaporLazyPage(
        title = "人格",
        onBack = onBack,
        largeTitle = false,
        contentPadding = vaporSettingsContentPadding(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        item(key = "group-user") {
            VaporGroupTitle(title = "我的人设（{{user}}）", ghost = VaporGhostIcons.Group)
        }
        item(key = "user-persona-card") {
            SettingsCard {
                // 输入框只在进入页面时取一次已保存值：不跟随保存结果重置，避免自动保存时吞掉正在输入的空格 / 跳光标。
                var userName by remember { mutableStateOf(viewModel.userPersona.name) }
                var userDesc by remember { mutableStateOf(viewModel.userPersona.description) }
                var userAvatar by remember { mutableStateOf(viewModel.userPersona.avatar) }
                var userSavedOnce by remember { mutableStateOf(false) }
                val userDirty = userName.trim() != viewModel.userPersona.name ||
                    userDesc.trim() != viewModel.userPersona.description ||
                    userAvatar.trim() != viewModel.userPersona.avatar
                // 自动保存：停手约 0.4 秒后落盘，不用再点「保存人设」。
                LaunchedEffect(userName, userDesc, userAvatar) {
                    if (userName.trim() == viewModel.userPersona.name &&
                        userDesc.trim() == viewModel.userPersona.description &&
                        userAvatar.trim() == viewModel.userPersona.avatar
                    ) {
                        return@LaunchedEffect
                    }
                    delay(400L)
                    viewModel.saveUserPersona(userName, userDesc, userAvatar)
                    userSavedOnce = true
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // 头像：图片优先，其次 emoji / 短字符，留空回退名字首字（与人格头像同一套规则）。
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        PersonaAvatar(
                            avatar = userAvatar,
                            name = userName.ifBlank { UserPersona.DEFAULT_NAME },
                            size = 44.dp,
                            imagePath = viewModel.userPersona.avatarImage,
                        )
                        VaporTextField(
                            value = userAvatar,
                            onValueChange = { if (it.length <= PersonaStore.MAX_AVATAR_LENGTH) userAvatar = it },
                            modifier = Modifier.weight(1f),
                            placeholder = "emoji 或 1–2 个字，留空用名字首字",
                            singleLine = true,
                            containerColor = VaporColors.ComposerSurface,
                            showBorder = false,
                        )
                        VaporTextButton(text = "选图", onClick = { userAvatarPicker.launch("image/*") })
                    }
                    if (viewModel.userPersona.avatarImage.isNotBlank()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            VaporTextButton(
                                text = "移除",
                                onClick = { viewModel.clearUserAvatarImage() },
                            )
                        }
                    }
                    VaporTextField(
                        value = userName,
                        onValueChange = { if (it.length <= 24) userName = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "你的名字（留空显示「${UserPersona.DEFAULT_NAME}」）",
                        singleLine = true,
                        containerColor = VaporColors.ComposerSurface,
                        showBorder = false,
                    )
                    VaporTextField(
                        value = userDesc,
                        onValueChange = { userDesc = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "关于你的设定：身份、外貌、性格、和角色的关系…",
                        singleLine = false,
                        minLines = 2,
                        maxLines = 5,
                        containerColor = VaporColors.ComposerSurface,
                        showBorder = false,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        VaporText(
                            text = when {
                                userDirty -> "正在保存…"
                                userSavedOnce -> "已自动保存"
                                else -> "修改会自动保存"
                            },
                            style = VaporType.Caption,
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        item(key = "import-card") {
            SettingsCard {
                SettingsLinkRow(
                    title = "导入角色卡（PNG / JSON）",
                    leadingIcon = Icons.Outlined.Add,
                    titleColor = VaporColors.Primary,
                    onClick = { cardImporter.launch(arrayOf("*/*")) },
                )
            }
        }
        item(key = "group-default") {
            VaporGroupTitle(title = "新对话默认", ghost = VaporGhostIcons.Assistant)
        }
        item(key = "default-card") {
            SettingsCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    VaporText(
                        text = "新对话默认人格",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VaporChip(
                            text = PersonaStore.DEFAULT_NAME,
                            selected = pendingId.isEmpty(),
                            small = true,
                            icon = if (pendingId.isEmpty()) VaporIcons.Check else null,
                            onClick = { viewModel.setDefaultNewChatPersona("") },
                        )
                        personas.forEach { persona ->
                            val selected = pendingId == persona.id
                            VaporChip(
                                text = persona.name,
                                selected = selected,
                                small = true,
                                icon = if (selected) VaporIcons.Check else null,
                                onClick = { viewModel.setDefaultNewChatPersona(persona.id) },
                            )
                        }
                    }
                    // 默认人格选了内置预设时，chips 里没有对应项：在这里注明当前默认，避免看起来「什么都没选」。
                    val selectedPreset = PersonaStore.presetById(PersonaStore.presetIdOf(pendingId))
                    if (selectedPreset != null) {
                        VaporText(
                            text = "当前默认：预设人格「${selectedPreset.name}」（可在下方预设人格列表里切换）",
                            modifier = Modifier.padding(top = 8.dp),
                            style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                            color = VaporColors.Primary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        item(key = "group-list") {
            VaporGroupTitle(
                title = "我的人格",
                aside = if (personas.isEmpty()) null else "${personas.size} 个",
                ghost = VaporGhostIcons.Group,
            )
        }
        item(key = "list-card") {
            SettingsCard {
                PersonaDefaultRow(
                    defaultPersona = viewModel.defaultPersona,
                    usageCount = defaultUsageCount,
                    selected = pendingId.isEmpty(),
                    onSelect = { viewModel.setDefaultNewChatPersona("") },
                    onEdit = {
                        editTarget = PersonaEditTarget(
                            editing = viewModel.defaultPersona,
                            preset = null,
                            key = "default-persona",
                            defaultPersonaMode = true,
                        )
                    },
                    onReset = { pendingResetDefault = true },
                )
                personas.forEachIndexed { _, persona ->
                    SettingsRowDivider()
                    PersonaManageRow(
                        persona = persona,
                        usageCount = conversationCounts[persona.id] ?: 0,
                        selected = pendingId == persona.id,
                        onSelect = { viewModel.setDefaultNewChatPersona(persona.id) },
                        onEdit = { editTarget = PersonaEditTarget(persona, null, persona.id) },
                        onDelete = { pendingDelete = persona },
                        onExport = {
                            scope.launch {
                                val ok = CharacterCardFiles.export(context, persona)
                                android.widget.Toast.makeText(
                                    context,
                                    VaporI18n.localize(if (ok) "已导出角色卡到 下载/Vapor" else "导出失败"),
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                }
            }
        }
        if (personas.isEmpty()) {
            item(key = "empty-card") {
                SettingsCard {
                    VaporEmptyState(
                        title = "还没有自定义人格",
                    )
                }
            }
        }
        item(key = "add-card") {
            SettingsCard {
                SettingsLinkRow(
                    title = "新建人格",
                    leadingIcon = Icons.Outlined.Add,
                    titleColor = VaporColors.Primary,
                    onClick = { editTarget = PersonaEditTarget(null, null, "new") },
                )
            }
        }

        item(key = "group-preset") {
            VaporGroupTitle(
                title = "预设人格",
                aside = "${PersonaStore.PRESETS.size} 个",
                ghost = VaporGhostIcons.Sparkle,
            )
        }
        item(key = "preset-card") {
            SettingsCard {
                PersonaStore.PRESETS.forEachIndexed { index, preset ->
                    val presetPersonaId = PersonaStore.presetPersonaId(preset.id)
                    PersonaPresetRow(
                        preset = preset,
                        selected = pendingId == presetPersonaId,
                        usageCount = conversationCounts[presetPersonaId] ?: 0,
                        overrideText = viewModel.personaOverrides.presetPrompts[preset.id].orEmpty(),
                        onSelect = { viewModel.setDefaultNewChatPersona(presetPersonaId) },
                        onEditOverride = { overrideTarget = preset },
                        onCopy = { editTarget = PersonaEditTarget(null, preset, "preset-${preset.id}") },
                    )
                    if (index != PersonaStore.PRESETS.lastIndex) SettingsRowDivider()
                }
            }
        }

        item(key = "group-global-override") {
            VaporGroupTitle(
                title = "全局覆盖",
                aside = if (viewModel.personaOverrides.globalPrompt.isNotBlank()) "已开启" else null,
                ghost = VaporGhostIcons.Tune,
            )
        }
        item(key = "global-override-card") {
            SettingsCard {
                var globalText by remember { mutableStateOf(viewModel.personaOverrides.globalPrompt) }
                var globalSavedOnce by remember { mutableStateOf(false) }
                val globalDirty = globalText.trim() != viewModel.personaOverrides.globalPrompt
                // 自动保存：停手约 0.4 秒后落盘；清空即关闭全局覆盖。
                LaunchedEffect(globalText) {
                    if (globalText.trim() == viewModel.personaOverrides.globalPrompt) return@LaunchedEffect
                    delay(400L)
                    viewModel.saveGlobalOverride(globalText)
                    globalSavedOnce = true
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporText(
                        text = "对所有人格生效（含默认人格与预设人格）：这段文字会追加在人格提示词之后，与其他设定冲突时以这里为准；留空即关闭。",
                        style = SettingsSummaryStyle,
                        color = VaporColors.OnSurfaceVariant,
                    )
                    VaporTextField(
                        value = globalText,
                        onValueChange = { globalText = it },
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = "例如：始终用简体中文回答；先给结论再展开；少用 emoji…",
                        singleLine = false,
                        minLines = 3,
                        maxLines = 8,
                        containerColor = VaporColors.ComposerSurface,
                        showBorder = false,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.End,
                    ) {
                        VaporText(
                            text = when {
                                globalDirty -> "正在保存…"
                                globalSavedOnce -> "已自动保存"
                                else -> "修改会自动保存"
                            },
                            style = VaporType.Caption,
                            color = VaporColors.TextTertiary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }

    editTarget?.let { target ->
        key(target.key) {
            PersonaEditorHost(
                viewModel = viewModel,
                editing = target.editing,
                preset = target.preset,
                selectOnCreate = false,
                defaultPersonaMode = target.defaultPersonaMode,
                onResetDefault = { pendingResetDefault = true },
                onDismiss = { editTarget = null },
            )
        }
    }

    overrideTarget?.let { preset ->
        PersonaOverrideSheet(
            preset = preset,
            overrideText = viewModel.personaOverrides.presetPrompts[preset.id].orEmpty(),
            onSave = { text -> viewModel.savePresetOverride(preset.id, text) },
            onDismiss = { overrideTarget = null },
        )
    }

    pendingDelete?.let { target ->
        VaporConfirmDialog(
            title = "删除人格？",
            message = "「${target.name}」的人格设定会被删除，无法恢复；绑定它的会话会回到默认人格。",
            confirmText = "删除",
            dismissText = "取消",
            danger = true,
            onConfirm = {
                viewModel.deletePersona(target.id)
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }

    if (pendingResetDefault) {
        VaporConfirmDialog(
            title = "恢复默认人格？",
            message = "默认人格的自定义设定会被清除，回到出厂的「不附加额外设定，保持 Vapor 默认风格」。",
            confirmText = "恢复默认",
            dismissText = "取消",
            danger = true,
            onConfirm = {
                viewModel.resetDefaultPersona()
                pendingResetDefault = false
                editTarget = null
                android.widget.Toast.makeText(
                    context,
                    VaporI18n.localize("已恢复默认人格"),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            },
            onDismiss = { pendingResetDefault = false },
        )
    }

    userAvatarCrop?.let { source ->
        AvatarCropSheet(
            bitmap = source,
            onDismiss = { userAvatarCrop = null },
            onConfirm = { bytes ->
                userAvatarCrop = null
                scope.launch {
                    val saved = withContext(Dispatchers.IO) { viewModel.saveUserAvatar(bytes) }
                    if (saved == null) {
                        android.widget.Toast.makeText(
                            context,
                            VaporI18n.localize("保存失败"),
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                }
            },
        )
    }
}

/**
 * 「我的人格」卡片固定第一行：内置默认人格。
 * 点整行即选用为「新对话默认」；铅笔编辑它的自定义设定（头像 / 简介 / 标签 / 人格设定 / 对话示例）；
 * 用户改过默认人格后（[defaultPersona] 非空）副标题展示自定义简介，行尾多出「恢复默认」按钮，一键清空自定义设定。
 */
@Composable
private fun PersonaDefaultRow(
    defaultPersona: Persona?,
    usageCount: Int,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onReset: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val rowBackground by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "personaDefaultRowBg",
    )
    val customized = defaultPersona != null
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(rowBackground)
            .vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, onClick = onSelect)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val avatar = defaultPersona?.avatar.orEmpty()
        PersonaAvatar(
            avatar = avatar,
            name = PersonaStore.DEFAULT_NAME,
            size = 40.dp,
            icon = if (avatar.isBlank()) VaporIcons.Persona else null,
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporText(
                    text = PersonaStore.DEFAULT_NAME,
                    modifier = Modifier.weight(1f, fill = false),
                    style = SettingsTitleStyle.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) VaporColors.Primary else VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected) {
                    VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("新对话默认"),
                        modifier = Modifier.size(14.dp),
                        tint = VaporColors.Primary,
                    )
                }
            }
            val preview = defaultPersona?.let { dp ->
                dp.description.ifBlank {
                    dp.prompt.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
                }
            }.orEmpty().ifBlank { "不附加额外设定，保持 Vapor 默认风格" }
            VaporText(
                text = preview,
                modifier = Modifier.padding(top = 2.dp),
                style = SettingsSummaryStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                if (customized) append("已自定义")
                val tags = defaultPersona?.tags.orEmpty()
                if (tags.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(tags.joinToString(" · "))
                }
                if (selected) {
                    if (isNotEmpty()) append(" · ")
                    append("新对话默认")
                }
                if (usageCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$usageCount 个会话")
                }
            }
            if (meta.isNotEmpty()) {
                VaporText(
                    text = meta,
                    modifier = Modifier.padding(top = 3.dp),
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = if (selected || customized) VaporColors.Primary else VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (customized) {
            PersonaIconAction(
                icon = Icons.Outlined.Refresh,
                description = "恢复默认人格",
                tint = VaporColors.OnSurfaceVariant,
                onClick = onReset,
            )
        }
        PersonaIconAction(
            icon = Icons.Outlined.Edit,
            description = "编辑默认人格",
            tint = VaporColors.OnSurfaceVariant,
            onClick = onEdit,
        )
    }
}

/** 人格管理列表里的一行：点头像/文字整行即选用为「新对话默认」，行尾铅笔编辑、垃圾桶删除。 */
@Composable
private fun PersonaManageRow(
    persona: Persona,
    usageCount: Int,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit = {},
) {
    val interaction = rememberVaporInteractionSource()
    val rowBackground by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "personaManageRowBg",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(rowBackground)
            .vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, onClick = onSelect)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PersonaAvatar(avatar = persona.avatar, name = persona.name, size = 40.dp, imagePath = persona.avatarImage)
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporText(
                    text = persona.name,
                    modifier = Modifier.weight(1f, fill = false),
                    style = SettingsTitleStyle.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) VaporColors.Primary else VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected) {
                    VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("新对话默认"),
                        modifier = Modifier.size(14.dp),
                        tint = VaporColors.Primary,
                    )
                }
                if (persona.pinned) {
                    VaporIcon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = VaporI18n.localize("已置顶"),
                        modifier = Modifier.size(12.dp),
                        tint = VaporColors.TextTertiary,
                    )
                }
            }
            val preview = persona.description.ifBlank {
                persona.prompt.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() }.orEmpty()
            }
            if (preview.isNotEmpty()) {
                VaporText(
                    text = preview,
                    modifier = Modifier.padding(top = 2.dp),
                    style = SettingsSummaryStyle,
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val meta = buildString {
                if (persona.tags.isNotEmpty()) append(persona.tags.joinToString(" · "))
                if (selected) {
                    if (isNotEmpty()) append(" · ")
                    append("新对话默认")
                }
                if (usageCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$usageCount 个会话")
                }
            }
            if (meta.isNotEmpty()) {
                VaporText(
                    text = meta,
                    modifier = Modifier.padding(top = 3.dp),
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = if (selected) VaporColors.Primary else VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PersonaIconAction(
            icon = Icons.Outlined.Share,
            description = "导出「${persona.name}」角色卡",
            tint = VaporColors.OnSurfaceVariant,
            onClick = onExport,
        )
        PersonaIconAction(
            icon = Icons.Outlined.Edit,
            description = "编辑「${persona.name}」",
            tint = VaporColors.OnSurfaceVariant,
            onClick = onEdit,
        )
        PersonaIconAction(
            icon = Icons.Outlined.Delete,
            description = "删除「${persona.name}」",
            tint = VaporColors.OnSurfaceVariant,
            onClick = onDelete,
        )
    }
}

/**
 * 预设人格列表里的一行：点整行即选用为「新对话默认」（与「我的人格」行一致）；
 * 行尾滑杆按钮编辑该预设的覆盖提示词（已设置时主色高亮并在副标题标注），加号把它套用为新人格（预填编辑器）。
 */
@Composable
private fun PersonaPresetRow(
    preset: PersonaPreset,
    selected: Boolean,
    usageCount: Int,
    overrideText: String,
    onSelect: () -> Unit,
    onEditOverride: () -> Unit,
    onCopy: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val rowBackground by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "personaPresetRowBg",
    )
    val hasOverride = overrideText.isNotBlank()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .background(rowBackground)
            .vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, onClick = onSelect)
            .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PersonaAvatar(avatar = preset.avatar, name = preset.name, size = 40.dp)
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                VaporText(
                    text = preset.name,
                    modifier = Modifier.weight(1f, fill = false),
                    style = SettingsTitleStyle.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    color = if (selected) VaporColors.Primary else VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (selected) {
                    VaporIcon(
                        imageVector = VaporIcons.Check,
                        contentDescription = VaporI18n.localize("新对话默认"),
                        modifier = Modifier.size(14.dp),
                        tint = VaporColors.Primary,
                    )
                }
            }
            VaporText(
                text = preset.description,
                modifier = Modifier.padding(top = 2.dp),
                style = SettingsSummaryStyle,
                color = VaporColors.OnSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                if (hasOverride) append("已设覆盖提示词")
                if (selected) {
                    if (isNotEmpty()) append(" · ")
                    append("新对话默认")
                }
                if (usageCount > 0) {
                    if (isNotEmpty()) append(" · ")
                    append("$usageCount 个会话")
                }
            }
            if (meta.isNotEmpty()) {
                VaporText(
                    text = meta,
                    modifier = Modifier.padding(top = 3.dp),
                    style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 15.sp),
                    color = if (selected || hasOverride) VaporColors.Primary else VaporColors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        PersonaIconAction(
            icon = Icons.Outlined.Tune,
            description = if (hasOverride) "修改「${preset.name}」的覆盖提示词" else "为「${preset.name}」添加覆盖提示词",
            tint = if (hasOverride) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            onClick = onEditOverride,
        )
        PersonaIconAction(
            icon = VaporIcons.Add,
            description = "套用「${preset.name}」新建人格",
            tint = VaporColors.OnSurfaceVariant,
            onClick = onCopy,
        )
    }
}

/** 行尾 36dp 图标操作按钮（图钉 / 编辑）。 */
@Composable
private fun PersonaIconAction(
    icon: ImageVector,
    description: String,
    tint: Color,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(VaporCorners.Soft)
            .vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover)
            .vaporClickable(interaction, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = description,
            modifier = Modifier.size(18.dp),
            tint = tint,
        )
    }
}