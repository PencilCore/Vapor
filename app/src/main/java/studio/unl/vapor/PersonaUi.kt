// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import studio.unl.vapor.ui.components.GlassBackdropRequest
import studio.unl.vapor.ui.components.LocalVaporSheetController
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporConfirmDialog
import studio.unl.vapor.ui.components.VaporEffects
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSheet
import studio.unl.vapor.ui.components.VaporSheetHeader
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporTextButton
import studio.unl.vapor.ui.components.VaporTextField
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 顶栏居中的人格文字：比顶栏标题略轻一档，纯文字浮在背景上。 */
private val PersonaBarTitle = VaporType.BarTitle.copy(
    fontSize = 16.sp,
    lineHeight = 20.sp,
    fontWeight = FontWeight.Medium,
)

private val PersonaMenuRowText = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 20.sp)

/** 新对话顶栏副标题行里的紧凑人格文字：与对话模式开关并排，字号比普通人格条小一档。 */
private val PersonaCompactBarTitle = VaporType.BarSubtitle.copy(
    fontSize = 14.sp,
    lineHeight = 18.sp,
    fontWeight = FontWeight.Medium,
)

/** 下拉菜单 / 编辑器里的小标题样式。 */
private val PersonaMenuTitleStyle = VaporType.Caption.copy(
    fontSize = 12.sp,
    lineHeight = 16.sp,
    fontWeight = FontWeight.SemiBold,
    letterSpacing = 0.3.sp,
)

/** 编辑器字段标签：与设置页分组小标题同款（12sp 半粗）。 */
private val PersonaFieldLabelStyle = VaporType.Caption.copy(
    fontSize = 12.sp,
    lineHeight = 16.sp,
    fontWeight = FontWeight.SemiBold,
)

/** 编辑器里的小段说明文字。 */
private val PersonaHintStyle = VaporType.Caption.copy(fontSize = 12.sp, lineHeight = 17.sp)

/** 编辑器表单结果：与 Persona 的数据字段一一对应，id / 时间戳由调用方补。 */
internal data class PersonaEditResult(
    val avatar: String,
    val name: String,
    val description: String,
    val tags: List<String>,
    val prompt: String,
    val examples: String,
    val pinned: Boolean,
    val category: String = "",
    // ---- 角色扮演 / 酒馆卡字段 ----
    val personality: String = "",
    val scenario: String = "",
    val firstMes: String = "",
    val alternateGreetings: List<String> = emptyList(),
    val systemPrompt: String = "",
    val postHistoryInstructions: String = "",
    val authorNote: String = "",
    val authorNoteDepth: Int = 4,
    val lorebook: List<LoreEntry> = emptyList(),
    val loreScanDepth: Int = 4,
    val loreBudgetChars: Int = 4000,
    val avatarBytes: ByteArray? = null,
    val creator: String = "",
    val characterVersion: String = "",
)

/** 人格编辑弹层的入参：editing 为空表示新建；preset 是新建时预填的模板；key 用作组合键，切换目标时重置输入框。 */
internal data class PersonaEditTarget(
    val editing: Persona?,
    val preset: PersonaPreset? = null,
    val key: String,
    /** true：编辑内置「默认人格」的自定义设定（editing 为用户改过的设定，未改过时为 null）。 */
    val defaultPersonaMode: Boolean = false,
)

/**
 * 人格头像徽标：主色 12% 浅底 + 圆角方块，内容优先用用户填的 emoji / 短字符，
 * 没填时回退名字首字；[icon] 非空时显示线性图标（「默认人格」用）。
 */
@Composable
internal fun PersonaAvatar(
    avatar: String,
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    icon: ImageVector? = null,
    imagePath: String = "",
) {
    val cleanAvatar = avatar.trim()
    val letter = name.trim().take(1).ifEmpty { VaporI18n.t("人", "U") }
    // 头像文件按人格 id 固定命名，重新裁剪后会覆盖同一个文件：把修改时间也作为 key，列表里的旧图才能及时刷新。
    val imageStamp = if (imagePath.isNotBlank()) java.io.File(imagePath).lastModified() else 0L
    val bitmap = remember(imagePath, imageStamp) {
        if (imagePath.isNotBlank()) runCatching { android.graphics.BitmapFactory.decodeFile(imagePath) }.getOrNull() else null
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(VaporCorners.Soft)
            .background(VaporColors.Primary.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        when {
            bitmap != null -> androidx.compose.foundation.Image(
                bitmap = bitmap.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.size(size),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
            icon != null -> VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(size * 0.52f),
                tint = VaporColors.Primary,
            )
            cleanAvatar.isNotEmpty() -> {
                val units = cleanAvatar.codePointCount(0, cleanAvatar.length)
                val avatarSize = when {
                    units <= 1 -> size.value * 0.46f
                    units == 2 -> size.value * 0.36f
                    else -> size.value * 0.26f
                }
                VaporText(
                    text = cleanAvatar,
                    style = VaporType.Body.copy(
                        fontSize = avatarSize.sp,
                        lineHeight = (avatarSize * 1.15f).sp,
                    ),
                    color = VaporColors.OnSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                )
            }
            else -> VaporText(
                text = letter,
                style = VaporType.Body.copy(
                    fontSize = (size.value * 0.42f).sp,
                    lineHeight = (size.value * 0.5f).sp,
                    fontWeight = FontWeight.SemiBold,
                ),
                color = VaporColors.Primary,
                maxLines = 1,
            )
        }
    }
}

/**
 * 人格选择器（顶栏旧入口，保留给需要直接显示人格名的位置）：
 * 「默认人格 ⌄」/ 当前人格名 + 向下折角箭头，纯文字无底色无边框。
 *
 * @param forNextConversation 新对话页上为 true：显示并修改「下一次新对话」的待选人格（pending），
 *   不改动任何已有会话的绑定；为 false 时显示并改绑当前会话的人格。
 * @param compact 顶栏里的紧凑样式（28dp 高、与对话模式开关并排），默认 false。
 */
@Composable
internal fun PersonaTopBarSelector(
    viewModel: ChatViewModel,
    forNextConversation: Boolean = false,
    compact: Boolean = false,
) {
    val active = if (forNextConversation) {
        viewModel.findPersonaById(viewModel.pendingPersonaId)
    } else {
        viewModel.activePersona
    }
    val displayName = active?.name ?: PersonaStore.DEFAULT_NAME
    var menuOpen by remember { mutableStateOf(false) }
    val chevronAngle by animateFloatAsState(
        targetValue = if (menuOpen) 180f else 0f,
        animationSpec = tween(durationMillis = 180, easing = VaporMotion.Standard),
        label = "personaChevron",
    )
    val interaction = rememberVaporInteractionSource()
    Box {
        Row(
            modifier = Modifier
                .height(if (compact) 28.dp else 44.dp)
                .clip(VaporCorners.Soft)
                .vaporClickable(interaction) { menuOpen = true }
                .padding(
                    start = if (compact) 0.dp else 10.dp,
                    end = if (compact) 2.dp else 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
        ) {
            VaporText(
                text = displayName,
                modifier = Modifier.widthIn(max = if (compact) 66.dp else 92.dp),
                style = if (compact) PersonaCompactBarTitle else PersonaBarTitle,
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PersonaChevron(
                angle = chevronAngle,
                tint = VaporColors.OnSurfaceVariant,
                modifier = Modifier.size(if (compact) 9.dp else 11.dp),
            )
        }
        PersonaMenuHost(
            viewModel = viewModel,
            forNextConversation = forNextConversation,
            visible = menuOpen,
            onDismiss = { menuOpen = false },
        )
    }
}

/**
 * 人格下拉菜单宿主：只负责「选择人格」。
 * 新建 / 编辑 / 删除统一去设置 → 交互 → 人格（二级菜单），下拉里的「新建人格」和每行的编辑铅笔都跳转过去，不再在对话页弹编辑器。
 */
@Composable
internal fun PersonaMenuHost(
    viewModel: ChatViewModel,
    forNextConversation: Boolean,
    visible: Boolean,
    onDismiss: () -> Unit,
    alignRight: Boolean = false,
    /** true 时列表在锚点正上方展开（新对话页的入口居中浮在 Logo 上方时用，避免列表往下盖住 Logo 和输入框）。 */
    openAbove: Boolean = false,
    /** 新对话页：菜单直接居中浮在页面中央，不再贴着入口图标展开。 */
    centered: Boolean = false,
    /** 新对话页：改成从底部弹出的二级菜单弹层（与「选择模型」同款 VaporSheet），不再用悬浮卡片。 */
    asBottomSheet: Boolean = false,
) {
    val active = if (forNextConversation) {
        viewModel.findPersonaById(viewModel.pendingPersonaId)
    } else {
        viewModel.activePersona
    }
    // 可选人格 = 我的人格 + 内置预设人格（预设人格只读，覆盖提示词在设置 → 人格里改）。
    val all = viewModel.allPersonas
    val select: (String) -> Unit = { id ->
        if (forNextConversation) viewModel.setPendingPersona(id) else viewModel.applyPersonaSelection(id)
    }
    val openPersonaSettings: () -> Unit = {
        onDismiss()
        viewModel.navigateSelf("settings", "persona")
    }

    if (asBottomSheet) {
        PersonaPickerSheet(
            visible = visible,
            personas = all,
            activeId = active?.id.orEmpty(),
            defaultPersona = viewModel.defaultPersona,
            onDismiss = onDismiss,
            onSelect = { id ->
                select(id)
                onDismiss()
            },
            onEdit = openPersonaSettings,
            onCreate = openPersonaSettings,
        )
    } else {
        PersonaDropdown(
            visible = visible,
            personas = all,
            activeId = active?.id.orEmpty(),
            defaultPersona = viewModel.defaultPersona,
            alignRight = alignRight,
            openAbove = openAbove,
            centered = centered,
            onDismiss = onDismiss,
            onSelect = { id ->
                select(id)
                onDismiss()
            },
            onEdit = openPersonaSettings,
            onCreate = openPersonaSettings,
        )
    }
}

/**
 * 人格编辑宿主：编辑弹层 + 删除确认框。
 * 新建时按 [PersonaEditResult] 生成 Persona 并落盘；[selectOnCreate] 为 true 时建完即选中（对话页 / 新对话页的用法）。
 * [defaultPersonaMode] 为 true 时编辑的是内置「默认人格」的自定义设定：名字固定、不含角色扮演字段，底部提供「恢复默认」。
 */
@Composable
internal fun PersonaEditorHost(
    viewModel: ChatViewModel,
    editing: Persona?,
    preset: PersonaPreset? = null,
    selectOnCreate: Boolean = false,
    defaultPersonaMode: Boolean = false,
    onResetDefault: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val all = viewModel.allPersonas
    var pendingDelete by remember { mutableStateOf<Persona?>(null) }
    // 自动保存：首次落盘后记住保存结果（新建人格借此拿到 id 与头像路径），之后的修改继续更新同一条。
    var savedPersona by remember { mutableStateOf(editing) }
    val savedId = savedPersona?.id
    // 自动保存后新建的人格已经在列表里：查重 / 生成唯一名时排除自己。
    val otherPersonas = remember(all, savedId) { all.filter { it.id != savedId } }
    // 预设人格已经作为可直接选用的内置人格存在：从模板新建的自定义人格自动避开重名（追加「 2」等序号）。
    val seededPreset = if (defaultPersonaMode) null else preset?.let { item ->
        item.copy(name = PersonaStore.uniqueName(item.name, otherPersonas))
    }

    PersonaEditorSheet(
        editing = editing,
        preset = seededPreset,
        defaultPersonaMode = defaultPersonaMode,
        defaultCustomized = defaultPersonaMode && viewModel.defaultPersonaCustomized,
        uniqueName = { base -> PersonaStore.uniqueName(base, otherPersonas) },
        nameTaken = { candidate ->
            !defaultPersonaMode && (candidate == PersonaStore.DEFAULT_NAME ||
                otherPersonas.any { it.name == candidate })
        },
        onSave = { result ->
            if (defaultPersonaMode) {
                viewModel.saveDefaultPersona(
                    Persona(
                        id = PersonaStore.DEFAULT_PERSONA_ID,
                        name = PersonaStore.DEFAULT_NAME,
                        avatar = result.avatar,
                        description = result.description,
                        tags = result.tags,
                        prompt = result.prompt,
                        examples = result.examples,
                    ),
                )
            } else {
                savedPersona = createOrUpdatePersona(viewModel, savedPersona, result, selectOnCreate)
            }
        },
        onDelete = { editing?.let { pendingDelete = it } },
        onResetDefault = onResetDefault,
        onDuplicate = if (!defaultPersonaMode && editing != null) {
            {
                viewModel.duplicatePersona(editing.id)
                onDismiss()
            }
        } else null,
        onDismiss = onDismiss,
    )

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
                // 已删除的人格不再留在编辑弹层里，避免对着已删数据误点保存又写回去。
                onDismiss()
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

/** 把编辑结果写入 ChatViewModel：editing 为空时新建（必要时顺手选中），否则更新原人格。 */
internal fun createOrUpdatePersona(
    viewModel: ChatViewModel,
    editing: Persona?,
    result: PersonaEditResult,
    selectNew: Boolean,
): Persona {
    val now = System.currentTimeMillis()
    val base = Persona(
        id = editing?.id ?: viewModel.newPersonaId(),
        name = result.name,
        description = result.description,
        prompt = result.prompt,
        avatar = result.avatar,
        tags = result.tags,
        examples = result.examples,
        pinned = result.pinned,
        category = PersonaStore.normalizeCategory(result.category),
        personality = result.personality,
        scenario = result.scenario,
        firstMes = result.firstMes,
        alternateGreetings = result.alternateGreetings,
        systemPrompt = result.systemPrompt,
        postHistoryInstructions = result.postHistoryInstructions,
        authorNote = result.authorNote,
        authorNoteDepth = result.authorNoteDepth,
        lorebook = result.lorebook,
        loreScanDepth = result.loreScanDepth,
        loreBudgetChars = result.loreBudgetChars,
        avatarImage = editing?.avatarImage.orEmpty(),
        creator = result.creator,
        characterVersion = result.characterVersion,
        createdAt = editing?.createdAt ?: now,
        updatedAt = now,
    )
    val avatarPath = result.avatarBytes?.let { viewModel.savePersonaAvatar(base.id, it) }
    val saved = viewModel.savePersona(if (avatarPath != null) base.copy(avatarImage = avatarPath) else base)
    if (editing == null && selectNew) viewModel.applyPersonaSelection(saved.id)
    return saved
}

/** 向下折角箭头（⌄）：两段方头折线在下方交汇成尖，展开时绕中心旋转 180° 朝上。 */
@Composable
private fun PersonaChevron(
    angle: Float,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.graphicsLayer { rotationZ = angle }) {
        val w = size.width
        val h = size.height
        val stroke = 1.7.dp.toPx()
        val path = Path().apply {
            moveTo(w * 0.08f + stroke / 2f, h * 0.26f)
            lineTo(w * 0.50f, h * 0.74f)
            lineTo(w * 0.92f - stroke / 2f, h * 0.26f)
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

/** 页面级居中弹层定位：用于新对话页的快捷菜单，水平、垂直都居中并保留安全边距。 */
internal class CenteredMenuPositionProvider(private val marginPx: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = ((windowSize.width - popupContentSize.width) / 2).coerceAtLeast(0)
        val y = ((windowSize.height - popupContentSize.height) / 2)
            .coerceIn(marginPx.coerceAtMost((windowSize.height - popupContentSize.height).coerceAtLeast(0)), Int.MAX_VALUE)
        return IntOffset(x, y)
    }
}

/** 下拉菜单定位：默认在锚点正下方水平居中；alignRight 时右边缘与锚点右边缘对齐，并夹在屏幕左右边距内；openAbove 时在锚点正上方展开。 */
private class PersonaMenuPositionProvider(
    private val gapPx: Int,
    private val marginPx: Int,
    private val alignRight: Boolean = false,
    private val openAbove: Boolean = false,
) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val maxX = (windowSize.width - popupContentSize.width - marginPx).coerceAtLeast(marginPx)
        val x = if (alignRight && !openAbove) {
            (anchorBounds.right - popupContentSize.width).coerceIn(marginPx, maxX)
        } else {
            (anchorBounds.center.x - popupContentSize.width / 2).coerceIn(marginPx, maxX)
        }
        val y = if (openAbove) {
            (anchorBounds.top - popupContentSize.height - gapPx).coerceAtLeast(marginPx)
        } else {
            anchorBounds.bottom + gapPx
        }
        return IntOffset(x, y)
    }
}

/**
 * 新对话页的人格二级菜单：从底部弹出（与「选择模型」同款 VaporSheet）。
 * 全宽列表：默认人格固定排第一，下方是自定义人格（可搜索、可编辑），底部「新建人格」跳转人格设置。
 */
@Composable
private fun PersonaPickerSheet(
    visible: Boolean,
    personas: List<Persona>,
    activeId: String,
    defaultPersona: Persona? = null,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onEdit: () -> Unit,
    onCreate: () -> Unit,
) {
    if (!visible) return
    var query by remember { mutableStateOf("") }
    LaunchedEffect(visible) { if (visible) query = "" }
    val keyword = query.trim()
    val showSearch = personas.size > 4
    val visiblePersonas = if (keyword.isEmpty()) {
        personas
    } else {
        personas.filter { persona ->
            persona.name.contains(keyword, ignoreCase = true) ||
                persona.description.contains(keyword, ignoreCase = true) ||
                persona.tags.any { it.contains(keyword, ignoreCase = true) }
        }
    }
    val showDefault = keyword.isEmpty() || PersonaStore.DEFAULT_NAME.contains(keyword, ignoreCase = true) ||
        defaultPersona?.let { it.description.contains(keyword, ignoreCase = true) } == true
    val activeName = personas.firstOrNull { it.id == activeId }?.name ?: PersonaStore.DEFAULT_NAME
    // 内置预设人格单独排在「预设人格」小标题下，不带编辑铅笔（只读，覆盖提示词在设置 → 人格里改）。
    val visiblePresets = visiblePersonas.filter { PersonaStore.isPresetPersona(it.id) }
    val visibleCustom = visiblePersonas.filterNot { PersonaStore.isPresetPersona(it.id) }
    VaporSheet(onDismissRequest = onDismiss) {
        val sheet = LocalVaporSheetController.current
        val closeThen: (() -> Unit) -> Unit = { action ->
            if (sheet != null) sheet.dismissThen(action) else action()
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding(),
        ) {
            VaporSheetHeader(
                title = "人格",
                subtitle = "当前：$activeName",
                modifier = Modifier.padding(top = 2.dp),
            )
            // 与知识库 / 工具能力等二级窗口同一最低高度：人格少时弹层也不会比别的二级菜单矮一截。
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = QuickMenuPanelHeight),
            ) {
                if (showSearch) {
                    VaporSearchField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                        placeholder = "搜索人格",
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp),
                ) {
                    if (showDefault) {
                        DefaultPersonaMenuRow(
                            defaultPersona = defaultPersona,
                            selected = activeId.isEmpty(),
                            onSelect = { closeThen { onSelect("") } },
                            onEdit = { closeThen(onEdit) },
                        )
                    }
                    visibleCustom.forEach { persona ->
                        PersonaMenuRow(
                            name = persona.name,
                            description = persona.description.ifBlank { persona.tags.joinToString(" · ") },
                            avatar = persona.avatar,
                            avatarImage = persona.avatarImage,
                            pinned = persona.pinned,
                            selected = persona.id == activeId,
                            onSelect = { closeThen { onSelect(persona.id) } },
                            onEdit = { closeThen(onEdit) },
                        )
                    }
                    if (visiblePresets.isNotEmpty()) {
                        PersonaMenuSectionLabel(text = "预设人格")
                        visiblePresets.forEach { persona ->
                            PersonaMenuRow(
                                name = persona.name,
                                description = persona.description,
                                avatar = persona.avatar,
                                avatarImage = persona.avatarImage,
                                selected = persona.id == activeId,
                                onSelect = { closeThen { onSelect(persona.id) } },
                                onEdit = null,
                            )
                        }
                    }
                    if (!showDefault && visiblePersonas.isEmpty()) {
                        VaporText(
                            text = "没有匹配的人格",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .height(1.dp)
                        .background(VaporColors.Hairline),
                )
                PersonaMenuActionRow(
                    icon = VaporIcons.Add,
                    label = "新建人格",
                    onClick = { closeThen(onCreate) },
                )
                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun PersonaDropdown(
    visible: Boolean,
    personas: List<Persona>,
    activeId: String,
    defaultPersona: Persona? = null,
    alignRight: Boolean = false,
    openAbove: Boolean = false,
    centered: Boolean = false,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    onEdit: () -> Unit,
    onCreate: () -> Unit,
) {
    // 关闭时留在组合里播完淡出 + 缩回动画，再随 Popup 一起离场（与 VaporDropdownMenu 同一套进退场）。
    val visibleState = remember { MutableTransitionState(false) }
    visibleState.targetState = visible
    if (!visibleState.currentState && !visibleState.targetState) return
    GlassBackdropRequest()
    val density = LocalDensity.current
    val positionProvider = remember(density, alignRight, openAbove, centered) {
        if (centered) {
            CenteredMenuPositionProvider(marginPx = with(density) { 24.dp.roundToPx() })
        } else {
            PersonaMenuPositionProvider(
                gapPx = with(density) { 6.dp.roundToPx() },
                marginPx = with(density) { 12.dp.roundToPx() },
                alignRight = alignRight,
                openAbove = openAbove,
            )
        }
    }
    val origin = if (centered) TransformOrigin(0.5f, 0.5f) else if (openAbove) TransformOrigin(0.5f, 1f) else TransformOrigin(0.5f, 0f)
    var query by remember { mutableStateOf("") }
    LaunchedEffect(visible) { if (visible) query = "" }
    val keyword = query.trim()
    val showSearch = personas.size > 4
    val visiblePersonas = if (keyword.isEmpty()) {
        personas
    } else {
        personas.filter { persona ->
            persona.name.contains(keyword, ignoreCase = true) ||
                persona.description.contains(keyword, ignoreCase = true) ||
                persona.tags.any { it.contains(keyword, ignoreCase = true) }
        }
    }
    val showDefault = keyword.isEmpty() || PersonaStore.DEFAULT_NAME.contains(keyword, ignoreCase = true) ||
        defaultPersona?.let { it.description.contains(keyword, ignoreCase = true) } == true
    // 内置预设人格单独排在「预设人格」小标题下，不带编辑铅笔（只读，覆盖提示词在设置 → 人格里改）。
    val visiblePresets = visiblePersonas.filter { PersonaStore.isPresetPersona(it.id) }
    val visibleCustom = visiblePersonas.filterNot { PersonaStore.isPresetPersona(it.id) }
    Popup(
        popupPositionProvider = positionProvider,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        AnimatedVisibility(
            visibleState = visibleState,
            enter = fadeIn(tween(140, easing = LinearEasing)) +
                scaleIn(
                    animationSpec = spring(dampingRatio = 0.72f, stiffness = Spring.StiffnessMediumLow),
                    initialScale = 0.92f,
                    transformOrigin = origin,
                ),
            exit = fadeOut(tween(VaporMotion.DurationDismiss, easing = VaporMotion.Accelerate)) +
                scaleOut(
                    animationSpec = tween(VaporMotion.DurationControl, easing = VaporMotion.Accelerate),
                    targetScale = 0.94f,
                    transformOrigin = origin,
                ),
        ) {
            Column(
                modifier = Modifier
                    .width(if (centered) 304.dp else 292.dp)
                    .then(if (centered) Modifier.shadow(24.dp, VaporCorners.Soft) else Modifier)
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.PopoverSurface)
                    .border(1.dp, VaporColors.GlassBorder, VaporCorners.Soft)
                    .padding(vertical = 6.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    VaporText(
                        text = "人格",
                        style = PersonaMenuTitleStyle,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                    Spacer(Modifier.weight(1f))
                    VaporText(
                        text = if (personas.isEmpty()) "仅默认" else "${personas.size} 个可选",
                        style = VaporType.Caption,
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
                if (showSearch) {
                    VaporSearchField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
                        placeholder = "搜索人格",
                    )
                }
                Column(
                    modifier = Modifier
                        .heightIn(max = 332.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                ) {
                    // 内置默认人格固定排第一：不对应 personas 里的自定义人格；改过设定时展示自定义内容，未改时沿用出厂说明。
                    if (showDefault) {
                        DefaultPersonaMenuRow(
                            defaultPersona = defaultPersona,
                            selected = activeId.isEmpty(),
                            onSelect = { onSelect("") },
                            onEdit = onEdit,
                        )
                    }
                    visibleCustom.forEach { persona ->
                        PersonaMenuRow(
                            name = persona.name,
                            description = persona.description.ifBlank { persona.tags.joinToString(" · ") },
                            avatar = persona.avatar,
                            avatarImage = persona.avatarImage,
                            pinned = persona.pinned,
                            selected = persona.id == activeId,
                            onSelect = { onSelect(persona.id) },
                            onEdit = onEdit,
                        )
                    }
                    if (visiblePresets.isNotEmpty()) {
                        PersonaMenuSectionLabel(text = "预设人格")
                        visiblePresets.forEach { persona ->
                            PersonaMenuRow(
                                name = persona.name,
                                description = persona.description,
                                avatar = persona.avatar,
                                avatarImage = persona.avatarImage,
                                selected = persona.id == activeId,
                                onSelect = { onSelect(persona.id) },
                                onEdit = null,
                            )
                        }
                    }
                    if (!showDefault && visiblePersonas.isEmpty()) {
                        VaporText(
                            text = "没有匹配的人格",
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 20.dp),
                            style = VaporType.BodySmall,
                            color = VaporColors.OnSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .height(1.dp)
                        .background(VaporColors.Hairline),
                )
                PersonaMenuActionRow(
                    icon = VaporIcons.Add,
                    label = "新建人格",
                    onClick = onCreate,
                )
            }
        }
    }
}

/** 下拉里的一行人格：头像 + 名字（选中主色半粗 + 右侧勾）+ 一行简介；自定义人格在勾选左侧带编辑按钮，置顶的带小图钉。 */
@Composable
private fun PersonaMenuRow(
    name: String,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)?,
    description: String = "",
    avatar: String = "",
    avatarIcon: ImageVector? = null,
    avatarImage: String = "",
    pinned: Boolean = false,
) {
    val interaction = rememberVaporInteractionSource()
    val checkAlpha by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(VaporMotion.DurationControl, easing = LinearEasing),
        label = "personaMenuCheckAlpha",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .heightIn(min = 52.dp)
            .clip(VaporCorners.Soft)
            .background(if (selected) VaporColors.PrimaryTint else Color.Transparent)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, onClick = onSelect)
            .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        PersonaAvatar(
            avatar = avatar,
            name = name,
            size = 34.dp,
            icon = avatarIcon,
            imagePath = avatarImage,
        )
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                VaporText(
                    text = name,
                    modifier = Modifier.weight(1f),
                    style = PersonaMenuRowText.copy(
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (selected) VaporColors.Primary else VaporColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (pinned) {
                    VaporIcon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = VaporI18n.localize("已置顶"),
                        modifier = Modifier.size(12.dp),
                        tint = VaporColors.TextTertiary,
                    )
                }
            }
            if (description.isNotBlank()) {
                VaporText(
                    text = description,
                    modifier = Modifier.padding(top = 1.dp),
                    style = PersonaMenuRowText.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onEdit != null) {
            val editInteraction = rememberVaporInteractionSource()
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(VaporCorners.Soft)
                    .then(Modifier.vaporPressOverlay(editInteraction, color = VaporColors.StateOverlayHover))
                    .vaporClickable(editInteraction, onClick = onEdit),
                contentAlignment = Alignment.Center,
            ) {
                VaporIcon(
                    imageVector = Icons.Outlined.Edit,
                    contentDescription = VaporI18n.localize("编辑「$name」"),
                    modifier = Modifier.size(16.dp),
                    tint = VaporColors.OnSurfaceVariant,
                )
            }
        }
        Box(modifier = Modifier.size(22.dp), contentAlignment = Alignment.Center) {
            if (checkAlpha > 0f) {
                VaporIcon(
                    imageVector = VaporIcons.Check,
                    contentDescription = VaporI18n.localize("当前人格"),
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer { alpha = checkAlpha },
                    tint = VaporColors.Primary,
                )
            }
        }
    }
}

/**
 * 人格菜单里的「默认人格」一行：固定排第一，也带编辑铅笔（跳到设置 → 人格编辑默认人格设定 / 恢复默认）。
 * 用户改过默认人格设定时展示自定义头像与简介；没改过时沿用出厂说明。
 */
@Composable
private fun DefaultPersonaMenuRow(
    defaultPersona: Persona?,
    selected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
) {
    val avatar = defaultPersona?.avatar.orEmpty()
    PersonaMenuRow(
        name = PersonaStore.DEFAULT_NAME,
        description = defaultPersona?.description?.takeIf { it.isNotBlank() }
            ?: "不附加额外设定，保持 Vapor 默认风格",
        avatar = avatar,
        avatarIcon = if (avatar.isBlank()) VaporIcons.Persona else null,
        selected = selected,
        onSelect = onSelect,
        onEdit = onEdit,
    )
}

/** 下拉 / 底部弹层里的人格分组小标题（如「预设人格」）。 */
@Composable
private fun PersonaMenuSectionLabel(text: String) {
    VaporText(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 2.dp),
        style = PersonaMenuTitleStyle,
        color = VaporColors.OnSurfaceVariant,
        maxLines = 1,
    )
}

/** 下拉底部的操作行（新建人格 / 管理人格）。 */
@Composable
private fun PersonaMenuActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayHover))
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = VaporColors.OnSurface,
        )
        VaporText(
            text = label,
            style = PersonaMenuRowText.copy(fontWeight = FontWeight.Medium),
            color = VaporColors.OnSurface,
            maxLines = 1,
        )
    }
}

/** 编辑器字段标签行：左侧标签 + 可选右侧字数。 */
@Composable
private fun PersonaFieldLabel(
    text: String,
    modifier: Modifier = Modifier,
    counter: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = PersonaFieldLabelStyle,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (counter != null) {
            VaporText(
                text = counter,
                modifier = Modifier.padding(start = 8.dp),
                style = VaporType.Caption,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/**
 * 新建 / 编辑人格弹层：模板（仅新建）+ 头像 + 名称 + 简介 + 风格标签 + 人格设定 + 对话示例 + 置顶开关。
 * 名称为空、与「默认人格」或现有人格重名时禁用保存并提示；编辑已有自定义人格时左下方提供删除 / 建副本入口。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PersonaEditorSheet(
    editing: Persona?,
    preset: PersonaPreset?,
    nameTaken: (String) -> Boolean,
    onSave: (PersonaEditResult) -> Unit,
    onDelete: () -> Unit,
    onDuplicate: (() -> Unit)?,
    onDismiss: () -> Unit,
    uniqueName: (String) -> String = { it },
    /** true：编辑内置「默认人格」的自定义设定（名字固定、隐藏酒馆卡扩展字段）。 */
    defaultPersonaMode: Boolean = false,
    /** 默认人格是否已有自定义设定：底部「恢复默认」按钮只在有改动可恢复时显示。 */
    defaultCustomized: Boolean = false,
    /** 默认人格点「恢复默认」：由调用方弹确认并清空自定义设定。 */
    onResetDefault: (() -> Unit)? = null,
) {
    val isNew = editing == null && !defaultPersonaMode
    val seed = editing ?: preset?.let { item ->
        Persona(
            id = "",
            name = item.name,
            description = item.description,
            prompt = item.prompt,
            avatar = item.avatar,
            tags = item.tags,
            examples = item.examples,
        )
    }
    var selectedPresetId by remember { mutableStateOf(if (isNew) preset?.id else null) }
    var avatar by remember { mutableStateOf(seed?.avatar.orEmpty()) }
    var name by remember { mutableStateOf(if (defaultPersonaMode) PersonaStore.DEFAULT_NAME else seed?.name.orEmpty()) }
    var description by remember { mutableStateOf(seed?.description.orEmpty()) }
    var tags by remember { mutableStateOf(seed?.tags.orEmpty()) }
    var prompt by remember { mutableStateOf(seed?.prompt.orEmpty()) }
    var examples by remember { mutableStateOf(seed?.examples.orEmpty()) }
    var pinned by remember { mutableStateOf(editing?.pinned == true) }
    var category by remember { mutableStateOf(seed?.category.orEmpty()) }
    // ---- 角色扮演 / 酒馆卡字段 ----
    var personality by remember { mutableStateOf(seed?.personality.orEmpty()) }
    var scenario by remember { mutableStateOf(seed?.scenario.orEmpty()) }
    var firstMes by remember { mutableStateOf(seed?.firstMes.orEmpty()) }
    var alternateGreetings by remember { mutableStateOf(seed?.alternateGreetings.orEmpty()) }
    var systemPrompt by remember { mutableStateOf(seed?.systemPrompt.orEmpty()) }
    var postHistory by remember { mutableStateOf(seed?.postHistoryInstructions.orEmpty()) }
    var authorNote by remember { mutableStateOf(seed?.authorNote.orEmpty()) }
    var authorNoteDepth by remember { mutableStateOf(seed?.authorNoteDepth ?: 4) }
    var lorebook by remember { mutableStateOf(seed?.lorebook.orEmpty()) }
    var loreScanDepth by remember { mutableStateOf(seed?.loreScanDepth ?: 4) }
    var loreBudgetChars by remember { mutableStateOf(seed?.loreBudgetChars ?: 4000) }
    var pendingAvatarBytes by remember { mutableStateOf<ByteArray?>(null) }
    // 选图后先进入正方形裁剪弹层，确认裁剪后才生成新的头像字节。
    var avatarCropBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var editingLoreIndex by remember { mutableStateOf<Int?>(null) }
    var showLoreEditor by remember { mutableStateOf(false) }
    var showLoreTest by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val avatarPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val bitmap = withContext(Dispatchers.IO) { decodeAvatarSourceBitmap(context, uri) }
                if (bitmap != null) {
                    avatarCropBitmap = bitmap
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

    fun applyPreset(item: PersonaPreset) {
        selectedPresetId = item.id
        avatar = item.avatar
        name = uniqueName(item.name)
        description = item.description
        tags = item.tags
        prompt = item.prompt
        examples = item.examples
        personality = ""
        scenario = ""
        firstMes = ""
        alternateGreetings = emptyList()
        systemPrompt = ""
        postHistory = ""
        authorNote = ""
        lorebook = emptyList()
        category = ""
    }

    val trimmedName = name.trim()
    val taken = trimmedName.isNotEmpty() && nameTaken(trimmedName)
    val canSave = trimmedName.isNotEmpty() && !taken

    // ---- 自动保存 ----
    // 编辑过程中自动落盘，不再依赖手动点保存；关闭弹层（点完成 / 点遮罩 / 返回）时先把未落盘的改动补存一次。
    // 名称暂时不可用（清空 / 重名）时沿用上一次有效的名称保存其余改动，避免它们丢失；新建人格在填好合法名称前不落盘。
    var committedName by remember {
        mutableStateOf(if (defaultPersonaMode) PersonaStore.DEFAULT_NAME else seed?.name.orEmpty())
    }
    val effectiveName = if (canSave) trimmedName else committedName
    val currentResult = PersonaEditResult(
        avatar = PersonaStore.normalizeAvatar(avatar),
        name = effectiveName,
        description = description.trim(),
        tags = PersonaStore.normalizeTags(tags),
        prompt = prompt.trim(),
        examples = examples.trim(),
        pinned = pinned,
        category = PersonaStore.normalizeCategory(category),
        personality = personality.trim(),
        scenario = scenario.trim(),
        firstMes = firstMes.trim(),
        alternateGreetings = alternateGreetings.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        systemPrompt = systemPrompt.trim(),
        postHistoryInstructions = postHistory.trim(),
        authorNote = authorNote.trim(),
        authorNoteDepth = authorNoteDepth.coerceIn(0, 99),
        lorebook = PersonaStore.normalizeLore(lorebook),
        loreScanDepth = loreScanDepth.coerceIn(1, 50),
        loreBudgetChars = loreBudgetChars.coerceIn(200, 100_000),
        avatarBytes = pendingAvatarBytes,
        creator = editing?.creator.orEmpty(),
        characterVersion = editing?.characterVersion.orEmpty(),
    )
    // 打开弹层时的初始快照：与它不同才算有改动，避免刚打开就触发一次无意义的保存。
    val initialResult = remember { currentResult }
    var lastSavedResult by remember { mutableStateOf(initialResult) }
    var savedOnce by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    val dirty = currentResult != lastSavedResult
    val savable = effectiveName.isNotEmpty() && !nameTaken(effectiveName)

    fun saveNow() {
        if (closing || !dirty || !savable) return
        onSave(currentResult)
        lastSavedResult = currentResult
        savedOnce = true
        if (canSave) committedName = trimmedName
    }
    fun dismissWithFlush() {
        saveNow()
        closing = true
        onDismiss()
    }
    // 改动后停手约 0.4 秒自动保存；继续输入会取消上一次等待，只在最后一次改动后落盘。
    LaunchedEffect(currentResult, savable) {
        if (closing || !dirty || !savable) return@LaunchedEffect
        delay(400L)
        onSave(currentResult)
        lastSavedResult = currentResult
        savedOnce = true
        if (canSave) committedName = trimmedName
    }

    VaporSheet(onDismissRequest = { dismissWithFlush() }) {
        VaporSheetHeader(
            title = when {
                defaultPersonaMode -> PersonaStore.DEFAULT_NAME
                isNew -> "新建人格"
                else -> "编辑人格"
            },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            if (isNew && !defaultPersonaMode) {
                PersonaFieldLabel(
                    text = "从模板开始（选填）",
                    modifier = Modifier.padding(top = 0.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    PersonaStore.PRESETS.forEach { item ->
                        VaporChip(
                            text = if (item.avatar.isNotBlank()) "${item.avatar} ${item.name}" else item.name,
                            selected = selectedPresetId == item.id,
                            small = true,
                            onClick = { applyPreset(item) },
                        )
                    }
                }
            }

            PersonaFieldLabel(text = "头像（选填）")
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                val pickedBitmap = remember(pendingAvatarBytes) {
                    pendingAvatarBytes?.let { bytes ->
                        runCatching { android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
                    }
                }
                if (pickedBitmap != null) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(VaporCorners.Soft),
                    ) {
                        androidx.compose.foundation.Image(
                            bitmap = pickedBitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.size(44.dp),
                            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                        )
                    }
                } else {
                    PersonaAvatar(
                        avatar = avatar,
                        name = name,
                        size = 44.dp,
                        imagePath = editing?.avatarImage.orEmpty(),
                        // 默认人格没填 emoji 时保持内置人形图标（与其他菜单/列表里的默认人格一致）。
                        icon = if (defaultPersonaMode && avatar.isBlank()) VaporIcons.Persona else null,
                    )
                }
                VaporTextField(
                    value = avatar,
                    onValueChange = { if (it.length <= PersonaStore.MAX_AVATAR_LENGTH) avatar = it },
                    modifier = Modifier.weight(1f),
                    placeholder = "emoji 或 1–2 个字，留空用名字首字",
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                if (!defaultPersonaMode) {
                    VaporTextButton(text = "选图", onClick = { avatarPicker.launch("image/*") })
                }
            }

            if (!defaultPersonaMode) {
                PersonaFieldLabel(
                    text = "名称",
                    counter = "${trimmedName.length}/${PersonaStore.MAX_NAME_LENGTH}",
                )
                VaporTextField(
                    value = name,
                    onValueChange = { if (it.length <= PersonaStore.MAX_NAME_LENGTH) name = it },
                    placeholder = "例如：严谨的学术导师",
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                if (taken) {
                    VaporText(
                        text = if (trimmedName == PersonaStore.DEFAULT_NAME) "「默认人格」是内置名称，换一个吧" else "已有人格使用这个名称",
                        modifier = Modifier.padding(top = 4.dp),
                        style = PersonaHintStyle,
                        color = VaporColors.Error,
                        maxLines = 1,
                    )
                }
            }

            PersonaFieldLabel(
                text = "简介（选填）",
                counter = "${description.trim().length}/${PersonaStore.MAX_DESCRIPTION_LENGTH}",
            )
            VaporTextField(
                value = description,
                onValueChange = { if (it.length <= PersonaStore.MAX_DESCRIPTION_LENGTH) description = it },
                placeholder = "一句话说明这个人格，例如：温柔耐心、爱用比喻的学习伙伴",
                singleLine = true,
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "风格标签（选填，最多 ${PersonaStore.MAX_TAGS} 个）")
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PersonaStore.TAG_OPTIONS.forEach { option ->
                    val selected = option in tags
                    VaporChip(
                        text = option,
                        selected = selected,
                        small = true,
                        icon = if (selected) VaporIcons.Check else null,
                        onClick = {
                            tags = when {
                                selected -> tags - option
                                tags.size >= PersonaStore.MAX_TAGS -> tags
                                else -> tags + option
                            }
                        },
                    )
                }
            }

            if (!defaultPersonaMode) {
                PersonaFieldLabel(text = "分类（选填）")
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporChip(
                        text = "自动",
                        selected = category.isBlank(),
                        small = true,
                        onClick = { category = "" },
                    )
                    PersonaStore.CATEGORY_OPTIONS.forEach { option ->
                        VaporChip(
                            text = option,
                            selected = category == option,
                            small = true,
                            onClick = { category = if (category == option) "" else option },
                        )
                    }
                }
            }

            PersonaFieldLabel(
                text = "人格设定",
                counter = "${prompt.length} 字",
            )
            VaporTextField(
                value = prompt,
                onValueChange = { prompt = it },
                modifier = Modifier.heightIn(min = 128.dp),
                placeholder = "描述它的性格、语气、说话方式或背景设定，会写进系统提示词…",
                singleLine = false,
                minLines = 5,
                maxLines = 10,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(
                text = "对话示例（选填）",
                counter = "${examples.length} 字",
            )
            VaporTextField(
                value = examples,
                onValueChange = { examples = it },
                modifier = Modifier.heightIn(min = 96.dp),
                placeholder = "写几轮示范对话，帮助它抓住口吻：\n用户：……\n你：……",
                singleLine = false,
                minLines = 3,
                maxLines = 8,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            // ---- 酒馆卡扩展字段：默认人格不提供 ----
            if (!defaultPersonaMode) {
            PersonaFieldLabel(text = "角色扮演（酒馆卡）", modifier = Modifier.padding(top = 20.dp))

            PersonaFieldLabel(text = "性格（personality，选填）", counter = "${personality.length} 字")
            VaporTextField(
                value = personality,
                onValueChange = { personality = it },
                modifier = Modifier.heightIn(min = 72.dp),
                placeholder = "几句话概括角色的性格特点",
                singleLine = false,
                minLines = 2,
                maxLines = 6,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "场景（scenario，选填）", counter = "${scenario.length} 字")
            VaporTextField(
                value = scenario,
                onValueChange = { scenario = it },
                modifier = Modifier.heightIn(min = 72.dp),
                placeholder = "故事发生在哪里、此刻的处境",
                singleLine = false,
                minLines = 2,
                maxLines = 6,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "开场白（first_mes，选填）", counter = "${firstMes.length} 字")
            VaporTextField(
                value = firstMes,
                onValueChange = { firstMes = it },
                modifier = Modifier.heightIn(min = 96.dp),
                placeholder = "绑定该人格新建对话时，角色说的第一句话",
                singleLine = false,
                minLines = 3,
                maxLines = 8,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "备选开场白（alternate_greetings，选填）")
            alternateGreetings.forEachIndexed { index, greeting ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    VaporTextField(
                        value = greeting,
                        onValueChange = { updated ->
                            alternateGreetings = alternateGreetings.mapIndexed { i, old -> if (i == index) updated else old }
                        },
                        modifier = Modifier.weight(1f),
                        placeholder = "备选开场白 ${index + 1}",
                        singleLine = false,
                        minLines = 2,
                        maxLines = 6,
                        textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                        containerColor = VaporColors.ComposerSurface,
                        showBorder = false,
                    )
                    VaporTextButton(
                        text = "删",
                        isDanger = true,
                        onClick = { alternateGreetings = alternateGreetings.filterIndexed { i, _ -> i != index } },
                    )
                }
            }
            VaporTextButton(
                text = "＋ 添加备选开场白",
                onClick = { alternateGreetings = alternateGreetings + "" },
            )

            PersonaFieldLabel(text = "角色系统提示词（system_prompt，选填）", counter = "${systemPrompt.length} 字")
            VaporTextField(
                value = systemPrompt,
                onValueChange = { systemPrompt = it },
                modifier = Modifier.heightIn(min = 72.dp),
                placeholder = "角色卡自带的系统提示词，附在设定最前面",
                singleLine = false,
                minLines = 2,
                maxLines = 6,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "后置指令（post_history_instructions，选填）", counter = "${postHistory.length} 字")
            VaporTextField(
                value = postHistory,
                onValueChange = { postHistory = it },
                modifier = Modifier.heightIn(min = 64.dp),
                placeholder = "每轮附在用户消息之后，靠近生成位置",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "作者注释（Author's Note，选填）", counter = "${authorNote.length} 字")
            VaporTextField(
                value = authorNote,
                onValueChange = { authorNote = it },
                modifier = Modifier.heightIn(min = 64.dp),
                placeholder = "每轮注入的一段提醒或补充设定",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporText(text = "注入深度", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = authorNoteDepth.toString(),
                    onValueChange = { authorNoteDepth = it.filter { c -> c.isDigit() }.take(2).toIntOrNull() ?: 0 },
                    modifier = Modifier.width(64.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
            }

            // 世界书
            PersonaFieldLabel(text = "世界书（${lorebook.size} 条）", modifier = Modifier.padding(top = 20.dp))
            lorebook.forEachIndexed { index, entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .clip(VaporCorners.Soft)
                        .background(VaporColors.ComposerSurface)
                        .vaporClickable(rememberVaporInteractionSource()) {
                            editingLoreIndex = index
                            showLoreEditor = true
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        VaporText(
                            text = entry.name.ifBlank { entry.keys.take(3).joinToString("、").ifBlank { "未命名条目" } } +
                                if (entry.enabled) "" else "（已停用）",
                            style = SettingsTitleStyle,
                            color = VaporColors.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        VaporText(
                            text = "${if (entry.constant) "常驻" else entry.keys.take(4).joinToString(" / ")}" +
                                " · ${entry.position} · ${entry.content.length} 字" +
                                if (entry.group.isNotBlank()) " · 组:${entry.group}" else "",
                            style = SettingsSummaryStyle,
                            color = VaporColors.OnSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    VaporTextButton(
                        text = "删",
                        isDanger = true,
                        onClick = { lorebook = lorebook.filterIndexed { i, _ -> i != index } },
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VaporTextButton(
                    text = "＋ 添加条目",
                    onClick = {
                        editingLoreIndex = null
                        showLoreEditor = true
                    },
                )
                VaporTextButton(
                    text = "＋ 常驻条目",
                    onClick = {
                        lorebook = lorebook + LoreEntry(
                            id = "lore-${System.currentTimeMillis()}",
                            name = "常驻设定",
                            constant = true,
                            content = "",
                        )
                        editingLoreIndex = lorebook.lastIndex
                        showLoreEditor = true
                    },
                )
                Spacer(Modifier.weight(1f))
                VaporTextButton(
                    text = "测试触发",
                    onClick = { showLoreTest = true },
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporText(text = "扫描深度", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = loreScanDepth.toString(),
                    onValueChange = { loreScanDepth = it.filter { c -> c.isDigit() }.take(2).toIntOrNull() ?: 1 },
                    modifier = Modifier.width(56.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                VaporText(text = "条消息", style = PersonaHintStyle, color = VaporColors.TextTertiary, maxLines = 1)
                VaporText(text = "每轮预算", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = loreBudgetChars.toString(),
                    onValueChange = { loreBudgetChars = it.filter { c -> c.isDigit() }.take(6).toIntOrNull() ?: 0 },
                    modifier = Modifier.width(76.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                VaporText(text = "字", style = PersonaHintStyle, color = VaporColors.TextTertiary, maxLines = 1)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    VaporText(
                        text = "置顶显示",
                        style = SettingsTitleStyle,
                        color = VaporColors.OnSurface,
                        maxLines = 1,
                    )
                    VaporText(
                        text = "在人格列表和下拉菜单里排在最前面",
                        modifier = Modifier.padding(top = 1.dp),
                        style = SettingsSummaryStyle,
                        color = VaporColors.OnSurfaceVariant,
                        maxLines = 1,
                    )
                }
                VaporSwitch(
                    checked = pinned,
                    onCheckedChange = { pinned = it },
                )
            }
            }
            Spacer(Modifier.height(4.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (defaultPersonaMode) {
                if (defaultCustomized && onResetDefault != null) {
                    VaporTextButton(text = "恢复默认", onClick = onResetDefault)
                }
            } else if (!isNew) {
                VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
            }
            Spacer(modifier = Modifier.weight(1f))
            val autoSaveStatus = when {
                isNew && trimmedName.isEmpty() -> "填写名称后自动保存"
                dirty && savable -> "正在保存…"
                savedOnce -> "已自动保存"
                !isNew -> "修改会自动保存"
                else -> ""
            }
            if (autoSaveStatus.isNotEmpty()) {
                VaporText(
                    text = autoSaveStatus,
                    modifier = Modifier.padding(end = 4.dp),
                    style = PersonaHintStyle,
                    color = VaporColors.TextTertiary,
                    maxLines = 1,
                )
            }
            if (!defaultPersonaMode && !isNew && onDuplicate != null) {
                VaporTextButton(text = "建副本", onClick = onDuplicate)
            }
            VaporTextButton(text = "完成", onClick = { dismissWithFlush() })
        }
    }

    // 头像裁剪弹层：选图后先裁剪成正方形，确认后才写入新头像。
    avatarCropBitmap?.let { source ->
        AvatarCropSheet(
            bitmap = source,
            onDismiss = { avatarCropBitmap = null },
            onConfirm = { bytes ->
                pendingAvatarBytes = bytes
                avatarCropBitmap = null
            },
        )
    }

    // 世界书条目编辑弹层：新增或修改当前编辑中的某一条。
    val loreIndex = editingLoreIndex
    if (showLoreEditor) {
        val current = loreIndex?.let { lorebook.getOrNull(it) } ?: LoreEntry(id = "lore-${System.currentTimeMillis()}")
        LoreEntryEditorSheet(
            editing = current,
            isNew = loreIndex == null,
            onSave = { updated ->
                lorebook = if (loreIndex == null) {
                    lorebook + updated
                } else {
                    lorebook.mapIndexed { i, old -> if (i == loreIndex) updated else old }
                }
                showLoreEditor = false
            },
            onDelete = if (loreIndex != null) {
                {
                    lorebook = lorebook.filterIndexed { i, _ -> i != loreIndex }
                    showLoreEditor = false
                }
            } else null,
            onDismiss = { showLoreEditor = false },
        )
    }
    if (showLoreTest) {
        LorebookTestSheet(
            entries = lorebook,
            budgetChars = loreBudgetChars.coerceIn(200, 100_000),
            onDismiss = { showLoreTest = false },
        )
    }
}

/** 世界书条目的编辑弹层：关键词、内容、常驻/启用、位置、深度、角色、顺序、概率。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoreEntryEditorSheet(
    editing: LoreEntry,
    isNew: Boolean,
    onSave: (LoreEntry) -> Unit,
    onDelete: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf(editing.name) }
    var keys by remember { mutableStateOf(editing.keys.joinToString(", ")) }
    var secondaryKeys by remember { mutableStateOf(editing.secondaryKeys.joinToString(", ")) }
    var logic by remember { mutableStateOf(editing.secondaryLogic) }
    var content by remember { mutableStateOf(editing.content) }
    var constant by remember { mutableStateOf(editing.constant) }
    var enabled by remember { mutableStateOf(editing.enabled) }
    var caseSensitive by remember { mutableStateOf(editing.caseSensitive) }
    var position by remember { mutableStateOf(editing.position) }
    var depthText by remember { mutableStateOf(editing.depth.toString()) }
    var role by remember { mutableStateOf(editing.role) }
    var orderText by remember { mutableStateOf(editing.order.toString()) }
    var probabilityText by remember { mutableStateOf(editing.probability.toString()) }
    var matchWholeWord by remember { mutableStateOf(editing.matchWholeWord) }
    var groupText by remember { mutableStateOf(editing.group) }
    var scanDepthText by remember { mutableStateOf(editing.scanDepth.toString()) }

    fun splitKeys(raw: String): List<String> =
        raw.split(',', '，', '\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = if (isNew) "添加世界书条目" else "编辑世界书条目",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            PersonaFieldLabel(text = "条目名称（只用于列表显示）", modifier = Modifier.padding(top = 0.dp))
            VaporTextField(
                value = name,
                onValueChange = { name = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如：王都设定",
                singleLine = true,
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "关键词（逗号或换行分隔，出现任意一个就触发；支持 /正则/flags）")
            VaporTextField(
                value = keys,
                onValueChange = { keys = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = "例如：王都, 首都, 圣城",
                singleLine = false,
                minLines = 1,
                maxLines = 3,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            PersonaFieldLabel(text = "次关键词（选填，逗号分隔）")
            VaporTextField(
                value = secondaryKeys,
                onValueChange = { secondaryKeys = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                minLines = 1,
                maxLines = 3,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )
            if (splitKeys(secondaryKeys).isNotEmpty()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf("and_any" to "任一命中", "and_all" to "全部命中", "not_all" to "非全部命中", "not_any" to "全不命中")
                        .forEach { (value, label) ->
                            VaporChip(text = label, selected = logic == value, small = true, onClick = { logic = value })
                        }
                }
            }

            PersonaFieldLabel(text = "内容", counter = "${content.length} 字")
            VaporTextField(
                value = content,
                onValueChange = { content = it },
                modifier = Modifier.heightIn(min = 120.dp),
                placeholder = "命中后注入提示词的设定正文，支持 {{char}} / {{user}} 宏",
                singleLine = false,
                minLines = 4,
                maxLines = 12,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VaporText(text = "常驻（不等关键词，每轮必注入）", modifier = Modifier.weight(1f), style = SettingsTitleStyle, color = VaporColors.OnSurface, maxLines = 1)
                VaporSwitch(checked = constant, onCheckedChange = { constant = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VaporText(text = "启用", modifier = Modifier.weight(1f), style = SettingsTitleStyle, color = VaporColors.OnSurface, maxLines = 1)
                VaporSwitch(checked = enabled, onCheckedChange = { enabled = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VaporText(text = "区分大小写", modifier = Modifier.weight(1f), style = SettingsTitleStyle, color = VaporColors.OnSurface, maxLines = 1)
                VaporSwitch(checked = caseSensitive, onCheckedChange = { caseSensitive = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .heightIn(min = 40.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                VaporText(text = "全词匹配（整词命中，对拉丁词生效）", modifier = Modifier.weight(1f), style = SettingsTitleStyle, color = VaporColors.OnSurface, maxLines = 1)
                VaporSwitch(checked = matchWholeWord, onCheckedChange = { matchWholeWord = it })
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporText(text = "互斥分组", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = groupText,
                    onValueChange = { groupText = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    placeholder = "选填：同组只取排序最靠前的一条",
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                VaporText(text = "扫描深度", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = scanDepthText,
                    onValueChange = { scanDepthText = it.filter { c -> c.isDigit() }.take(2) },
                    modifier = Modifier.width(48.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                VaporText(text = "0=全局", style = PersonaHintStyle, color = VaporColors.TextTertiary, maxLines = 1)
            }

            PersonaFieldLabel(text = "插入位置")
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(
                    LoreEntry.POS_BEFORE_CHAR to "角色设定前",
                    LoreEntry.POS_AFTER_CHAR to "角色设定后",
                    LoreEntry.POS_AT_DEPTH to "按深度注入",
                ).forEach { (value, label) ->
                    VaporChip(text = label, selected = position == value, small = true, onClick = { position = value })
                }
            }
            if (position == LoreEntry.POS_AT_DEPTH) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    VaporText(text = "深度", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                    VaporTextField(
                        value = depthText,
                        onValueChange = { depthText = it.filter { c -> c.isDigit() }.take(2) },
                        modifier = Modifier.width(60.dp),
                        singleLine = true,
                        containerColor = VaporColors.ComposerSurface,
                        showBorder = false,
                    )
                    VaporText(text = "角色", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                    listOf("system" to "系统", "user" to "用户", "assistant" to "角色").forEach { (value, label) ->
                        VaporChip(text = label, selected = role == value, small = true, onClick = { role = value })
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                VaporText(text = "顺序", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = orderText,
                    onValueChange = { orderText = it.filter { c -> c.isDigit() }.take(4) },
                    modifier = Modifier.width(64.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
                VaporText(text = "小的先插", style = PersonaHintStyle, color = VaporColors.TextTertiary, maxLines = 1)
                VaporText(text = "触发概率%", style = PersonaFieldLabelStyle, color = VaporColors.OnSurfaceVariant, maxLines = 1)
                VaporTextField(
                    value = probabilityText,
                    onValueChange = { probabilityText = it.filter { c -> c.isDigit() }.take(3) },
                    modifier = Modifier.width(56.dp),
                    singleLine = true,
                    containerColor = VaporColors.ComposerSurface,
                    showBorder = false,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onDelete != null) VaporTextButton(text = "删除", onClick = onDelete, isDanger = true)
            Spacer(Modifier.weight(1f))
            VaporTextButton(text = "取消", onClick = onDismiss)
            VaporTextButton(
                text = "保存",
                onClick = {
                    onSave(
                        editing.copy(
                            name = name.trim(),
                            keys = splitKeys(keys),
                            secondaryKeys = splitKeys(secondaryKeys),
                            secondaryLogic = logic,
                            content = content.trim(),
                            constant = constant,
                            enabled = enabled,
                            caseSensitive = caseSensitive,
                            position = position,
                            depth = depthText.toIntOrNull()?.coerceIn(0, 99) ?: 4,
                            role = role,
                            order = orderText.toIntOrNull() ?: 100,
                            probability = probabilityText.toIntOrNull()?.coerceIn(1, 100) ?: 100,
                            matchWholeWord = matchWholeWord,
                            group = groupText.trim().take(40),
                            scanDepth = scanDepthText.toIntOrNull()?.coerceIn(0, 50) ?: 0,
                        ),
                    )
                },
                enabled = content.trim().isNotEmpty() || splitKeys(keys).isNotEmpty(),
            )
        }
    }
}

/** 世界书触发测试弹层：输入一段消息，预览会命中哪些条目、顺序、预算占用与裁剪。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookTestSheet(
    entries: List<LoreEntry>,
    budgetChars: Int,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    val text = input.trim()
    val usable = remember(entries) { entries.filter { it.enabled && it.content.isNotBlank() } }
    // 不限预算算一遍全部命中；再按真实预算算实际注入，用于对照哪些被裁掉。
    val all = remember(text, usable) {
        if (text.isEmpty()) null else WorldInfoEngine.activateSegments(usable, listOf(text), 100_000, text.hashCode())
    }
    val chosen = remember(text, usable, budgetChars) {
        if (text.isEmpty()) null else WorldInfoEngine.activateSegments(usable, listOf(text), budgetChars, text.hashCode())
    }
    val chosenIds = remember(chosen) {
        chosen?.let { (it.before + it.after + it.atDepth).map { e -> e.id }.toSet() }.orEmpty()
    }
    val hits = remember(all) { all?.let { it.before + it.after + it.atDepth }.orEmpty() }
    VaporSheet(onDismissRequest = onDismiss) {
        VaporSheetHeader(
            title = "世界书触发测试",
            subtitle = "输入一条消息，预览会命中哪些条目、顺序与预算占用",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            PersonaFieldLabel(text = "测试消息", modifier = Modifier.padding(top = 0.dp))
            VaporTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.heightIn(min = 72.dp),
                placeholder = "粘贴用户的几句话，或一段你希望触发世界书的文本…",
                singleLine = false,
                minLines = 2,
                maxLines = 5,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )
            if (text.isNotEmpty()) {
                VaporText(
                    text = "共 ${usable.size} 条可用 · 命中 ${all?.triggeredCount ?: 0} 条（${all?.totalChars ?: 0} 字）" +
                        " → 预算 $budgetChars 字内实际注入 ${chosen?.let { it.before.size + it.after.size + it.atDepth.size } ?: 0} 条（${chosen?.totalChars ?: 0} 字）",
                    modifier = Modifier.padding(top = 10.dp),
                    style = SettingsSummaryStyle,
                    color = VaporColors.OnSurfaceVariant,
                )
                if (hits.isEmpty()) {
                    VaporText(
                        text = "没有条目命中这句文本（概率不足 100 的条目还要看本轮掷骰结果）。",
                        modifier = Modifier.padding(top = 10.dp),
                        style = PersonaHintStyle,
                        color = VaporColors.TextTertiary,
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        hits.sortedWith(
                            compareBy({ lorePositionRank(it.position) }, { if (it.position == LoreEntry.POS_AT_DEPTH) it.depth else it.order }),
                        ).forEach { entry ->
                            val kept = entry.id in chosenIds
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(VaporCorners.Soft)
                                    .background(VaporColors.ComposerSurface)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    VaporText(
                                        text = entry.name.ifBlank { entry.keys.take(2).joinToString(" / ").ifBlank { "未命名条目" } },
                                        modifier = Modifier.weight(1f),
                                        style = SettingsTitleStyle,
                                        color = if (kept) VaporColors.OnSurface else VaporColors.TextTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    VaporText(
                                        text = if (kept) "注入" else "预算裁掉",
                                        style = PersonaHintStyle,
                                        color = if (kept) VaporColors.TextTertiary else VaporColors.Error,
                                        maxLines = 1,
                                    )
                                }
                                VaporText(
                                    text = "${entry.position}${if (entry.position == LoreEntry.POS_AT_DEPTH) " · 深度 ${entry.depth} · ${entry.role}" else ""}" +
                                        " · 顺序 ${entry.order} · ${entry.content.length} 字 · 概率 ${entry.probability}%" +
                                        if (entry.group.isNotBlank()) " · 组 ${entry.group}" else "",
                                    modifier = Modifier.padding(top = 2.dp),
                                    style = SettingsSummaryStyle,
                                    color = VaporColors.OnSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                VaporText(
                                    text = entry.content.replace('\n', ' ').take(80),
                                    modifier = Modifier.padding(top = 2.dp),
                                    style = PersonaHintStyle,
                                    color = VaporColors.TextTertiary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            } else {
                VaporText(
                    text = "提示：关键词写成 /正则/i 即按正则匹配；全词匹配只对拉丁词生效；概率不足 100 的条目按「轮次 + 条目」确定性掷骰。",
                    modifier = Modifier.padding(top = 10.dp),
                    style = PersonaHintStyle,
                    color = VaporColors.TextTertiary,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.weight(1f))
            VaporTextButton(text = "关闭", onClick = onDismiss)
        }
    }
}

private fun lorePositionRank(position: String): Int = when (position) {
    LoreEntry.POS_BEFORE_CHAR -> 0
    LoreEntry.POS_AFTER_CHAR -> 1
    LoreEntry.POS_AT_DEPTH -> 2
    else -> 3
}

/**
 * 预设人格的「覆盖提示词」编辑弹层：预设原文只读，用户的覆盖提示词追加在其后并在冲突时优先。
 * [overrideText] 为当前已保存的覆盖（空串 = 还没有覆盖）；[onSave] 传入空串表示清除覆盖、恢复预设原文。
 */
@Composable
internal fun PersonaOverrideSheet(
    preset: PersonaPreset,
    overrideText: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember(preset.id) { mutableStateOf(overrideText) }
    var savedOnce by remember(preset.id) { mutableStateOf(false) }
    val dirty = text.trim() != overrideText.trim()
    // 自动保存：停手约 0.4 秒后落盘；关闭弹层时把还没落盘的改动补存一次。
    LaunchedEffect(text) {
        if (text.trim() == overrideText.trim()) return@LaunchedEffect
        delay(400L)
        onSave(text.trim())
        savedOnce = true
    }
    fun flushAndDismiss() {
        if (text.trim() != overrideText.trim()) onSave(text.trim())
        onDismiss()
    }
    VaporSheet(onDismissRequest = { flushAndDismiss() }) {
        VaporSheetHeader(
            title = "覆盖提示词",
            subtitle = "预设人格「${preset.name}」",
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            VaporText(
                text = "预设原文保持只读。这里写的内容会追加在预设提示词之后，与预设冲突时优先生效；留空即恢复预设原文。",
                style = PersonaHintStyle,
                color = VaporColors.OnSurfaceVariant,
            )
            PersonaFieldLabel(
                text = "覆盖提示词",
                counter = "${text.trim().length} 字",
            )
            VaporTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.heightIn(min = 120.dp),
                placeholder = "例如：回答一律用中文，先给结论再展开；少用 emoji…",
                singleLine = false,
                minLines = 5,
                maxLines = 10,
                textStyle = VaporType.BodySmall.copy(fontSize = 14.sp, lineHeight = 21.sp, color = VaporColors.OnSurface),
                containerColor = VaporColors.ComposerSurface,
                showBorder = false,
            )
            PersonaFieldLabel(text = "预设原文（只读）")
            VaporText(
                text = preset.prompt,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(VaporCorners.Soft)
                    .background(VaporColors.ComposerSurface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                style = VaporType.BodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp),
                color = VaporColors.OnSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (overrideText.isNotBlank()) {
                VaporTextButton(
                    text = "清除覆盖",
                    onClick = {
                        onSave("")
                        onDismiss()
                    },
                    isDanger = true,
                )
            }
            Spacer(Modifier.weight(1f))
            VaporText(
                text = when {
                    dirty -> "正在保存…"
                    savedOnce -> "已自动保存"
                    else -> "修改会自动保存"
                },
                modifier = Modifier.padding(end = 4.dp),
                style = PersonaHintStyle,
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
            VaporTextButton(text = "完成", onClick = { flushAndDismiss() })
        }
    }
}