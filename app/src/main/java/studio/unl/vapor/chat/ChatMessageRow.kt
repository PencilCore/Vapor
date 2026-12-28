// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.CHAT_BASE_FONT_SP
import kotlinx.coroutines.flow.first
import studio.unl.vapor.ChatItem
import studio.unl.vapor.DEFAULT_CHAT_LINE_HEIGHT_SP
import studio.unl.vapor.KnowledgeRef
import studio.unl.vapor.StreamPhase
import studio.unl.vapor.markdown.LocalStreamCharPop
import studio.unl.vapor.markdown.LocalStreamGlintClock
import studio.unl.vapor.markdown.rememberStreamGlintClock
import studio.unl.vapor.markdown.MESSAGE_COLLAPSE_PREFIX
import studio.unl.vapor.markdown.MESSAGE_COLLAPSE_THRESHOLD
import studio.unl.vapor.markdown.MarkdownCache
import studio.unl.vapor.markdown.VaporMarkdownBlocks
import studio.unl.vapor.markdown.VaporSelectionContainer
import studio.unl.vapor.markdown.collapseMarkdownBlocks
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.PersonaAvatar
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.work.AgentRunWaitingRow
import studio.unl.vapor.work.AgentWorkProcess
import studio.unl.vapor.work.WorkStageNote
import studio.unl.vapor.work.ToolStatus
import studio.unl.vapor.work.ToolStep
import studio.unl.vapor.voice.TtsText

/**
 * 聊天内容统一行距比例（相对字号），由设置 → 聊天行距 决定，默认 16sp × 1.8125 = 29sp。
 * 所有聊天文字（用户气泡、助手正文、思考、通知、命令输出、工具详情）都按同一比例换算行高，
 * 字号不同但行距节奏一致。
 */
val LocalChatLeadingRatio = compositionLocalOf { DEFAULT_CHAT_LINE_HEIGHT_SP / CHAT_BASE_FONT_SP }

/**
 * 聊天页消息旁的头像（气泡式）：emoji / 名字首字 / 头像图片路径三选一显示。
 * 只在聊天页由 ChatScreen 传入；其他复用 [ChatMessageRow] 的地方保持默认 null（不显示头像）。
 */
internal data class ChatAvatar(
    val avatar: String = "",
    val name: String = "",
    val imagePath: String = "",
    /** 没有自定义头像的「默认人格」：头像位显示内置人形图标。 */
    val personIcon: Boolean = false,
)

/** 消息旁 38dp 的圆角头像，与 [PersonaAvatar] 同款样式（主色 12% 浅底 + 圆角方块）。 */
@Composable
private fun ChatMessageAvatar(avatar: ChatAvatar) {
    PersonaAvatar(
        avatar = avatar.avatar,
        name = avatar.name,
        size = 38.dp,
        imagePath = avatar.imagePath,
        icon = if (avatar.personIcon && avatar.avatar.isBlank() && avatar.imagePath.isBlank()) VaporIcons.Persona else null,
    )
}

/**
 * 聊天文字统一行高规则：
 * - Trim.None + Center：首行 / 末行不再裁掉半边行距，单行块和多行段落行盒高度一致，不会互相挤压重叠；
 * - Mode.Minimum：普通行严格等于设定行高，含高公式等超高内容时允许该行撑开，不会压到上下行。
 */
internal val ChatLineRhythm = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
    mode = LineHeightStyle.Mode.Minimum,
)

/** 按 [LocalChatLeadingRatio] 给文字样式套上统一行高与行距节奏。 */
@Composable
@ReadOnlyComposable
internal fun TextStyle.chatLeading(): TextStyle {
    val ratio = LocalChatLeadingRatio.current
    val size = if (fontSize.isSpecified) fontSize.value.coerceAtLeast(1f) else CHAT_BASE_FONT_SP
    return copy(
        lineHeight = (size * ratio).sp,
        lineHeightStyle = ChatLineRhythm,
    )
}

/**
 * 消息流里的一行：用户气泡 / 助手回答（工作过程 + 正文 + 操作条）/ 系统通知 / 命令输出。
 *
 * 复制入口：
 * 1. 长按用户气泡弹出与气泡同款的操作菜单：复制、选择文字（进入系统文本选择，可拖手柄选片段）、
 *    编辑、重新生成、开启分支（新会话）（把到这条消息为止的上下文复制成新会话并切过去）、
 *    用这条消息开新对话（把正文带进新建页输入框并临时沿用本会话设置）、删除本轮；
 *    不再在气泡左侧常驻按钮；菜单右沿与聊天输入框卡片右沿对齐；
 * 2. 助手回答左下角的操作条：复制整条、复制全文（含思考）、分享、朗读，最新一轮还可重新生成 / 删除本轮；
 * 3. 长按助手 / 命令输出等任意消息文字进入系统文本选择：拖动手柄选片段，浮条里「复制 / 全选」；
 * 4. 思考过程、代码块、工具参数与输出、错误详情里的专用复制按钮。
 */
@Composable
internal fun ChatMessageRow(
    item: ChatItem,
    latestTurn: Boolean,
    idle: Boolean,
    suppressWaiting: Boolean,
    onRetry: (Long) -> Unit,
    onContinue: () -> Unit,
    onRegenerate: (Long) -> Unit,
    onEdit: (Long) -> Unit = {},
    /** 开启分支（新会话）：以这条消息为终点，把之前的上下文复制成一个新会话并切过去。 */
    onBranch: (Long) -> Unit = {},
    /** 用这条消息开新对话：进入新建页并把正文填入输入框（null = 不显示这个入口，小帮手面板隐藏）。 */
    onNewChatFromMessage: ((Long) -> Unit)? = null,
    onDeleteTurn: (Long) -> Unit,
    /** 这条助手消息是否正在被朗读（操作条上的朗读按钮切到停止图标）。 */
    speaking: Boolean = false,
    /** 点操作条上的朗读按钮：由上层调用语音控制器的切换朗读。 */
    onSpeak: () -> Unit = {},
    /** 点开「参考资料」里的某一条：由上层打开引用详情弹层。 */
    onOpenKnowledgeRef: (KnowledgeRef) -> Unit = {},
    /** 朗读跟随会话：仅当这条消息正在被朗读且开启跟随时传入，正文会高亮当前句并登记位置。 */
    readingFollow: ReadingFollowSession? = null,
    /** 同级分支切换（滑动候选回复 / 开场白）。 */
    swipeIndex: Int = -1,
    swipeCount: Int = 0,
    onSwipePrev: () -> Unit = {},
    onSwipeNext: () -> Unit = {},
    /** 气泡式消息头像：非空时在消息旁显示对应一侧的头像；null（默认）= 不显示（非聊天页 / 设置未开启）。 */
    assistantAvatar: ChatAvatar? = null,
    userAvatar: ChatAvatar? = null,
    modifier: Modifier = Modifier,
) {
    when (item.role) {
        "user" -> UserMessageRow(
            item = item,
            canOperateTurn = idle,
            onEdit = { onEdit(item.id) },
            onRegenerate = { onRegenerate(item.id) },
            onBranch = { onBranch(item.id) },
            onNewChatFromMessage = onNewChatFromMessage?.let { action -> { action(item.id) } },
            onDeleteTurn = onDeleteTurn,
            avatar = userAvatar,
            modifier = modifier,
        )

        "notice" -> {
            val notice = item.notice ?: return
            ChatNoticeRow(
                notice = notice,
                idle = idle,
                isLatestTurn = latestTurn,
                onRetry = { onRetry(item.id) },
                onContinue = onContinue,
                modifier = modifier,
            )
        }

        "tool", "command" -> CommandOutputRow(item = item, modifier = modifier)

        else -> AssistantMessageRow(
            item = item,
            latestTurn = latestTurn,
            idle = idle,
            suppressWaiting = suppressWaiting,
            onRegenerate = { onRegenerate(item.id) },
            onDeleteTurn = onDeleteTurn,
            speaking = speaking,
            onSpeak = onSpeak,
            onOpenKnowledgeRef = onOpenKnowledgeRef,
            readingFollow = readingFollow,
            swipeIndex = swipeIndex,
            swipeCount = swipeCount,
            onSwipePrev = onSwipePrev,
            onSwipeNext = onSwipeNext,
            avatar = assistantAvatar,
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserMessageRow(
    item: ChatItem,
    canOperateTurn: Boolean,
    onEdit: () -> Unit,
    onRegenerate: () -> Unit,
    onBranch: () -> Unit,
    onNewChatFromMessage: (() -> Unit)? = null,
    onDeleteTurn: (Long) -> Unit,
    avatar: ChatAvatar? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val text = item.text
    val hasText = text.isNotBlank()
    var menuAt by remember(item.id) { mutableStateOf<Offset?>(null) }
    // 整行 / 气泡 / 正文节点的布局坐标：长按点先换算到整行（菜单锚点空间），再换算到文字节点上定位字符。
    var rowRoot by remember(item.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var bubbleCoords by remember(item.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var textCoords by remember(item.id) { mutableStateOf<LayoutCoordinates?>(null) }
    var textLayout by remember(item.id) { mutableStateOf<TextLayoutResult?>(null) }
    // 长按时按下位置所在的词：「选择文字」用它当初始选区。
    var pressedWord by remember(item.id) { mutableStateOf<TextRange?>(null) }
    // 部分选中：平时气泡是普通文字（长按弹菜单）；点「选择文字」后换成带 SelectionState 的
    // SelectionContainer，初始选区由下面的 LaunchedEffect 指定，之后拖两端手柄收窄成片段。
    val selectionState = remember(item.id) { SelectionState() }
    var selecting by remember(item.id) { mutableStateOf(false) }
    var selectionArmed by remember(item.id) { mutableStateOf(false) }
    var previewRef by remember(item.id) { mutableStateOf<String?>(null) }
    val imageAttachments = item.attachments.filter { it.isImage }
    val fileAttachments = item.attachments.filter { it.isFile }
    val actions = buildList {
        if (hasText) {
            add(
                ChatMenuAction(label = "复制", icon = ChatGlyphs.Copy) {
                    context.copyToClipboard(text)
                },
            )
            add(
                ChatMenuAction(label = "选择文字", icon = ChatGlyphs.SelectText) {
                    selecting = true
                },
            )
        }
        if (canOperateTurn) {
            add(ChatMenuAction(label = "编辑", icon = ChatGlyphs.Edit, onClick = onEdit))
            add(ChatMenuAction(label = "重新生成", icon = ChatGlyphs.Retry, onClick = onRegenerate))
            add(
                ChatMenuAction(
                    label = "开启分支（新会话）",
                    icon = ChatGlyphs.Branch,
                    description = "复制此前对话，原会话保留",
                    onClick = onBranch,
                ),
            )
            if (onNewChatFromMessage != null) {
                add(
                    ChatMenuAction(
                        label = "用这条消息开新对话",
                        icon = ChatGlyphs.NewChatFromMessage,
                        description = "带入新建页输入框，临时沿用本会话设置",
                        onClick = onNewChatFromMessage,
                    ),
                )
            }
            add(
                ChatMenuAction(label = "删除本轮", icon = ChatGlyphs.Delete, destructive = true) {
                    onDeleteTurn(item.id)
                },
            )
        }
    }

    // 进入「选择文字」：等 SelectionContainer 挂载并完成首次布局（文字完成订阅）后，
    // 把选区设到长按时按着的那个词；按在附件 / 留白上没取到词时退回全选，再由用户拖手柄收窄。
    LaunchedEffect(selecting) {
        if (!selecting) return@LaunchedEffect
        // 等 SelectionContainer 挂载并完成首次布局（约 3 帧），再指定初始选区。
        repeat(3) { withFrameNanos { } }
        val length = text.length
        if (length > 0) {
            val seed = pressedWord
            val start = (seed?.min ?: 0).coerceIn(0, length)
            val end = (seed?.max ?: length).coerceIn(0, length)
            selectionState.select(if (start < end) TextRange(start, end) else TextRange(0, length))
            selectionArmed = true
        } else {
            selecting = false
        }
    }
    // 选区被清空（系统浮条点了复制 / 点空白取消 / 收成光标）：退出选择模式，气泡恢复普通长按菜单。
    // 用 snapshotFlow 而不是在组合里读 selectedTexts：拖手柄时选区每帧都在变，不必带着整行重绘。
    LaunchedEffect(selecting, selectionArmed) {
        if (!selecting || !selectionArmed) return@LaunchedEffect
        snapshotFlow { selectionState.selectedTexts.none { it.isNotEmpty() } }.first { it }
        selecting = false
        selectionArmed = false
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .onGloballyPositioned { rowRoot = it },
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxWidth()
                // 开了消息头像时在右侧给头像（38dp）和间距（8dp）留位，窄屏上气泡也会跟着收窄不越界。
                .padding(end = if (avatar != null) 46.dp else 0.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    // 气泡宽度随内容收缩，长消息最多占 304dp（窄屏由 Row 剩余宽度再收一收），短消息不再被撑成一整条。
                    .widthIn(max = 304.dp)
                    .clip(UserBubbleShape)
                    .background(VaporColors.UserBubbleSurface)
                    .border(1.dp, VaporColors.UserBubbleBorder, UserBubbleShape)
                    .onGloballyPositioned { bubbleCoords = it }
                    // 长按整条气泡弹出操作菜单；选择文字期间让位给 SelectionContainer 的系统选择手势。
                    .chatPress(
                        enabled = actions.isNotEmpty() && !selecting,
                        onLongPress = { point ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            pressedWord = wordRangeAt(point, text, bubbleCoords, textCoords, textLayout)
                            val root = rowRoot
                            val bubble = bubbleCoords
                            menuAt = if (root != null && bubble != null && root.isAttached && bubble.isAttached) {
                                root.localPositionOf(bubble, point)
                            } else {
                                point
                            }
                        },
                    )
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                val onLayout: (TextLayoutResult) -> Unit = { textLayout = it }
                val textNode = Modifier.onGloballyPositioned { textCoords = it }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (imageAttachments.isNotEmpty()) {
                        // 图片缩略图：3 列网格，点击整屏预览（可保存到相册）。
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            maxItemsInEachRow = 3,
                        ) {
                            imageAttachments.forEach { attachment ->
                                VaporPhoto(
                                    ref = attachment.localPath,
                                    contentDescription = attachment.name,
                                    modifier = Modifier.size(74.dp),
                                    corner = 10.dp,
                                    fitWidth = false,
                                    contentScale = ContentScale.Crop,
                                    onClick = { previewRef = attachment.localPath },
                                )
                            }
                        }
                    }
                    fileAttachments.forEach { attachment ->
                        AttachmentFileChip(attachment)
                    }
                    if (hasText) {
                        if (selecting) {
                            // 选择态：SelectionContainer 接管手势与选区高亮，可拖手柄选片段。
                            VaporSelectionContainer(state = selectionState) {
                                UserBubbleText(text, textNode, onLayout)
                            }
                        } else {
                            UserBubbleText(text, textNode, onLayout)
                        }
                    }
                }
            }
        }
        // 气泡式布局：自己的头像固定在消息行右上角顶端，与气泡右沿相隔 8dp。
        if (avatar != null) {
            Box(modifier = Modifier.align(Alignment.TopEnd)) {
                ChatMessageAvatar(avatar)
            }
        }
        menuAt?.let { point ->
            ChatActionMenu(
                pressPoint = point,
                actions = actions,
                onDismiss = { menuAt = null },
                style = ChatMenuStyle.Bubble,
                // 长按气泡弹出的菜单：右沿与下方聊天输入框卡片右沿对齐。
                alignRightToComposer = true,
            )
        }
    }
    previewRef?.let { ref ->
        ChatImageViewerDialog(ref = ref, onDismiss = { previewRef = null })
    }
}

/** 用户气泡里的正文：固定气泡字阶，并把节点坐标与排版结果回报给长按 / 选择逻辑。 */
@Composable
private fun UserBubbleText(
    text: String,
    modifier: Modifier,
    onTextLayout: (TextLayoutResult) -> Unit,
) {
    VaporText(
        text = text,
        style = VaporType.Bubble.chatLeading(),
        color = VaporColors.BodyText,
        modifier = modifier,
        onTextLayout = onTextLayout,
    )
}

/**
 * 长按点落在气泡文字上时，返回该位置所在词的字符范围（供「选择文字」预选）；
 * 按在附件 / 气泡留白上，或文字尚未完成排版时返回 null（由调用方退回全选）。
 */
private fun wordRangeAt(
    pressPoint: Offset,
    text: String,
    bubbleCoords: LayoutCoordinates?,
    textCoords: LayoutCoordinates?,
    textLayout: TextLayoutResult?,
): TextRange? {
    if (text.isEmpty() || bubbleCoords == null || textCoords == null || textLayout == null) return null
    if (!bubbleCoords.isAttached || !textCoords.isAttached) return null
    // 按压点是相对气泡节点的，换算到文字节点坐标后再问排版结果对应哪个字符。
    val local = textCoords.localPositionOf(bubbleCoords, pressPoint)
    if (local.x < 0f || local.y < 0f || local.x > textCoords.size.width.toFloat() || local.y > textCoords.size.height.toFloat()) {
        return null
    }
    val length = text.length
    val offset = textLayout.getOffsetForPosition(local).coerceIn(0, length)
    val word = textLayout.getWordBoundary(offset)
    val start = word.min.coerceIn(0, length)
    val end = word.max.coerceIn(0, length)
    if (end > start) return TextRange(start, end)
    // 空白 / 标点没有词边界：退化为按下的那个字符，至少让选区从手指位置开始。
    val single = offset.coerceAtMost((length - 1).coerceAtLeast(0))
    val singleEnd = (single + 1).coerceAtMost(length)
    return if (singleEnd > single) TextRange(single, singleEnd) else null
}

/** 用户气泡里的文件附件小卡：文件图标 + 文件名 + 「文件 · 字数 / 大小」。 */
@Composable
private fun AttachmentFileChip(attachment: ChatAttachment) {
    val shape = VaporCorners.Soft
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(VaporColors.SurfaceContainerHigh)
            .border(1.dp, VaporColors.Hairline, shape)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        VaporIcon(
            imageVector = ChatGlyphs.File,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        Column(modifier = Modifier.weight(1f, fill = false)) {
            VaporText(
                text = attachment.name,
                style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                color = VaporColors.OnSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            VaporText(
                text = "文件 · ${attachment.summary}",
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 助手正文的段落留白（dp）：段与段之间多出一点呼吸，避免多段文字连成一堵墙；思考过程不受影响。 */
private val AnswerBlockSpacing = 6.dp

/** 用户气泡形状：大圆角，仅右下角收紧，让右对齐的气泡有一个明确的收尾。 */
private val UserBubbleShape = VaporCorners.Soft

@Composable
private fun CommandOutputRow(item: ChatItem, modifier: Modifier = Modifier) {
    val output = item.text.ifEmpty { "(无输出)" }
    Column(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(VaporCorners.Soft)
                .background(VaporColors.Surface1).border(1.dp, VaporColors.ComposerBorder, VaporCorners.Soft)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            // 命令输出同样支持长按选片段复制；整段复制走下方操作条。
            VaporSelectionContainer {
                VaporText(
                    text = output,
                    style = VaporType.Caption.chatLeading(),
                    color = VaporColors.OnSurfaceVariant,
                )
            }
        }
        MessageActionBar(
            text = output,
            modifier = Modifier.padding(top = 2.dp),
        )
    }
}

/** 助手消息里一轮模型输出的展示视图：正文 + 该轮思考过程 + 该轮工具调用。 */
private data class AssistantRoundView(
    val text: String,
    val thinking: String,
    val calls: List<ToolStep>,
)

/**
 * 助手消息流式正文的归属：
 * - [provisionalRoundIndex]：正在流式输出、还没定性的一轮（模型写完这一轮前，既可能是随后要调工具的阶段正文，
 *   也可能是最终回答）。它有工作过程可容纳时先放在工作过程展开区里按回答样式显示：
 *   后续来了工具调用就留在里面（阶段正文），这一轮写完不带工具调用才确认是回答、拿到工作过程之外；
 *   这样阶段正文不会露在思考过程之外，工作过程收起时也看不到它。
 * - [answerBodyVisible]：已经确认的回答正文（最后一轮有正文、不带工具调用，且不再处于流式正文阶段）。
 *   「思考时显示」/「仅显示阶段文本」档位据此收起工作过程。
 */
internal data class AssistantStreamLayout(
    val provisionalRoundIndex: Int?,
    val answerBodyVisible: Boolean,
)

/** 按当前流式阶段推导 [AssistantStreamLayout]，规则见类注释。 */
internal fun assistantStreamLayout(
    roundCount: Int,
    lastText: String,
    lastHasCalls: Boolean,
    hasRoundHistory: Boolean,
    hasWork: Boolean,
    pending: Boolean,
    phase: StreamPhase?,
): AssistantStreamLayout {
    val hasLast = roundCount > 0
    val lastIndex = roundCount - 1
    // 正在流式写、还没出现工具调用的一轮：尚不能确认是阶段正文还是最终回答。
    val undetermined = hasRoundHistory && hasLast && pending && phase == StreamPhase.Answering &&
        !lastHasCalls && lastText.isNotBlank()
    val provisional = undetermined && hasWork
    return AssistantStreamLayout(
        provisionalRoundIndex = if (provisional) lastIndex else null,
        answerBodyVisible = hasLast && !lastHasCalls && lastText.isNotBlank() && !undetermined,
    )
}

/**
 * 把助手消息拆成按轮次排列的展示片段。
 * - 新消息按落库 / 运行期维护的 [ChatItem.rounds] 切分，并把工具步骤按 callIds 归到对应轮次；
 * - 旧消息没有 rounds 时退回单轮（整段正文 + 整段思考 + 全部工具）。
 */
private fun buildAssistantRounds(item: ChatItem): List<AssistantRoundView> {
    if (item.rounds.isEmpty()) {
        val single = AssistantRoundView(item.text, item.thinking, item.tools)
        return if (single.text.isBlank() && single.thinking.isBlank() && single.calls.isEmpty()) {
            emptyList()
        } else {
            listOf(single)
        }
    }
    val byId = item.tools.associateBy { it.callId }
    val used = HashSet<String>()
    val views = item.rounds.map { round ->
        val calls = round.callIds.mapNotNull { id ->
            byId[id]?.also { used += id }
        }
        AssistantRoundView(round.text, round.thinking, calls)
    }.toMutableList()
    val leftovers = item.tools.filter { it.callId !in used }
    if (leftovers.isNotEmpty()) {
        if (views.isEmpty()) {
            views += AssistantRoundView("", "", leftovers)
        } else {
            views[views.lastIndex] = views.last().copy(calls = views.last().calls + leftovers)
        }
    }
    return views.filter { it.text.isNotBlank() || it.thinking.isNotBlank() || it.calls.isNotEmpty() }
}

/** 助手正文段：Markdown 排版 + LaTeX 公式，超长可折叠，流式输出时带克制的横向微光。 */
@Composable
private fun AssistantBodyText(
    itemId: Long,
    roundIndex: Int,
    text: String,
    streaming: Boolean,
    pending: Boolean,
    /** 模型中途输出的阶段正文：在流式正文区里强调显示，和最终回答区分开。 */
    emphasized: Boolean = false,
    /** 这条消息正在跟随朗读：高亮当前句并登记文本块位置。 */
    readingFollow: ReadingFollowSession? = null,
) {
    val collapsible = !pending && text.length > MESSAGE_COLLAPSE_THRESHOLD
    var expanded by rememberSaveable(itemId, roundIndex) { mutableStateOf(false) }
    // 整段正文共用一份流式微光时钟：单帧循环跟随屏幕刷新率逐帧推进，不降帧，也不给每个段落各起一个循环。
    val glintClock = rememberStreamGlintClock(streaming)
    val doc = remember(text) { MarkdownCache.parse(text) }
    val bodyModifier = if (emphasized) {
        Modifier
            .drawBehind {
                val inset = 2.dp.toPx()
                drawLine(
                    color = VaporColors.Primary.copy(alpha = 0.75f),
                    start = Offset(1.2.dp.toPx(), inset),
                    end = Offset(1.2.dp.toPx(), size.height - inset),
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }
            .padding(start = 10.dp, top = 3.dp, bottom = 3.dp)
    } else {
        Modifier.padding(vertical = 2.dp)
    }
    val bodyStyle = if (emphasized) {
        VaporType.ChatAnswer.chatLeading().copy(fontWeight = FontWeight.SemiBold)
    } else {
        VaporType.ChatAnswer.chatLeading()
    }
    // 回答正文直接画在页面画布上：浅色模式遇到深色背景时自动改用亮墨（见 VaporColors.CanvasBodyText）。
    val bodyColor = when {
        emphasized -> VaporColors.CanvasBodyText
        streaming -> VaporColors.CanvasBodyText.copy(alpha = 0.88f)
        else -> VaporColors.CanvasBodyText
    }
    if (collapsible && !expanded && readingFollow == null) {
        val blocks = remember(doc) { collapseMarkdownBlocks(doc.blocks, MESSAGE_COLLAPSE_PREFIX) }
        VaporMarkdownBlocks(
            blocks = blocks,
            modifier = bodyModifier,
            style = bodyStyle,
            color = bodyColor,
            blockSpacing = AnswerBlockSpacing,
            selectable = true,
        )
        ChatMoreButton(
            text = "展开全文",
            onClick = { expanded = true },
        )
    } else {
        // 流式正文与思考过程用同一套逐字淡入：新到的字同一帧起步，130ms 先快后缓淡入上移，不回弹不缩放。
        CompositionLocalProvider(
            LocalStreamGlintClock provides glintClock,
            LocalStreamCharPop provides streaming,
            LocalReadingFollow provides readingFollow,
        ) {
            VaporMarkdownBlocks(
                blocks = doc.blocks,
                modifier = bodyModifier,
                style = bodyStyle,
                color = bodyColor,
                blockSpacing = AnswerBlockSpacing,
                selectable = true,
            )
        }
    }
}

/** 助手气泡工作过程顶部的两个流式信号：是否正在流式写正文（撰写回答）、是否正在流式思考。 */
internal data class AssistantStreamSignals(
    val answering: Boolean,
    val thinkingStreaming: Boolean,
)

/**
 * 从助手消息的瞬时阶段 [ChatItem.streamPhase] 推导工作过程顶部的阶段信号。
 * 只有这一条模型输出此刻真的在吐正文才算「撰写回答」；已有旧正文但模型正在等待 / 思考 / 跑工具时不算。
 * [ChatItem.streamPhase] 为 null（没有阶段信息的旧数据或待机态）时退回只看累计正文的旧判定。
 */
internal fun assistantStreamSignals(item: ChatItem, runningTool: Boolean): AssistantStreamSignals {
    if (!item.pending) return AssistantStreamSignals(answering = false, thinkingStreaming = false)
    val phase = item.streamPhase
    val answering = !runningTool && when (phase) {
        StreamPhase.Answering -> true
        null -> item.text.isNotBlank()
        else -> false
    }
    val thinkingStreaming = !runningTool && when (phase) {
        StreamPhase.Thinking -> true
        null -> item.text.isBlank()
        else -> false
    }
    return AssistantStreamSignals(answering = answering, thinkingStreaming = thinkingStreaming)
}

@Composable
private fun AssistantMessageRow(
    item: ChatItem,
    latestTurn: Boolean,
    idle: Boolean,
    suppressWaiting: Boolean,
    onRegenerate: () -> Unit,
    onDeleteTurn: (Long) -> Unit,
    speaking: Boolean = false,
    onSpeak: () -> Unit = {},
    onOpenKnowledgeRef: (KnowledgeRef) -> Unit = {},
    readingFollow: ReadingFollowSession? = null,
    swipeIndex: Int = -1,
    swipeCount: Int = 0,
    onSwipePrev: () -> Unit = {},
    onSwipeNext: () -> Unit = {},
    avatar: ChatAvatar? = null,
    modifier: Modifier = Modifier,
) {
    var previewRef by remember(item.id) { mutableStateOf<String?>(null) }
    var openedDelivered by remember(item.id) { mutableStateOf<DeliveredFile?>(null) }
    val hasWork = item.thinking.isNotBlank() || item.tools.isNotEmpty()
    val runningTool = item.tools.any { it.status == ToolStatus.Running }
    val bodyText = item.text.takeIf { it.isNotBlank() }
    // 阶段信号按「此刻正在产出什么」判定：正文正在流式输出（撰写回答）还是思考流式输出；
    // 模型已停止写字、正在等待下一轮 / 思考 / 执行工具时不再误显示「正在撰写回答」。
    val signals = assistantStreamSignals(item, runningTool)
    val answering = signals.answering
    val thinkingStreaming = signals.thinkingStreaming
    // 工具截图已经挂到对应工具节点上进入消息流；这里只保留模型直接输出的图片，避免同一张截图在底部重复出现。
    val inlineToolImages = remember(item.tools) { item.tools.flatMap { it.images }.toSet() }
    val galleryImages = remember(item.images, inlineToolImages) {
        item.images.filterNot { it in inlineToolImages }
    }
    val hasImages = galleryImages.isNotEmpty()
    val hasAnyImages = item.images.isNotEmpty()
    val hasDelivered = item.deliveredFiles.isNotEmpty()
    val canOperateTurn = idle && !item.pending
    val fullText = if (bodyText != null && item.thinking.isNotBlank()) {
        "思考过程\n${item.thinking}\n\n回答\n$bodyText"
    } else {
        null
    }
    
    // 长按正文改为系统文本选择（可拖手柄选片段复制），整条消息的操作全部走左下角操作条。
    Box(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 气泡式布局：对方（人格）头像显示在消息上方（头像在上、消息在下）；用户消息保持原样。
            if (avatar != null) {
                ChatMessageAvatar(avatar)
                Spacer(Modifier.height(6.dp))
            }
            // 思考过程 / 工作过程统一放在消息顶部的流式过程区；模型中途输出的阶段正文进入工作过程展开区。
            Column(modifier = Modifier.fillMaxWidth()) {
            val roundViews = remember(item.rounds, item.text, item.tools) { buildAssistantRounds(item) }
            val hasRoundHistory = item.rounds.isNotEmpty()
            val lastRound = roundViews.lastOrNull()
            // 正在流式写的一轮尚未定性（可能变成阶段正文）：先放进工作过程展开区，确认是最终回答后才拿到外面。
            val streamLayout = assistantStreamLayout(
                roundCount = roundViews.size,
                lastText = lastRound?.text.orEmpty(),
                lastHasCalls = lastRound?.calls?.isNotEmpty() == true,
                hasRoundHistory = hasRoundHistory,
                hasWork = hasWork,
                pending = item.pending,
                phase = item.streamPhase,
            )
            val answerBodyVisible = streamLayout.answerBodyVisible
            val provisionalRoundIndex = streamLayout.provisionalRoundIndex
            val stageNotes = remember(roundViews) {
                if (hasRoundHistory) {
                    roundViews.mapNotNull { round ->
                        if (round.calls.isNotEmpty() && round.text.isNotBlank()) {
                            WorkStageNote(
                                callIds = round.calls.map { it.callId },
                                text = round.text.trim(),
                            )
                        } else {
                            null
                        }
                    }
                } else {
                    emptyList()
                }
            }
            // 未定性的流式正文作为工作过程展开区末尾的内容渲染：随展开 / 收起一起显隐，不会被当成回答露在过程区之外。
            var provisionalTail: (@Composable () -> Unit)? = null
            if (provisionalRoundIndex != null) {
                val index = provisionalRoundIndex
                val text = roundViews[index].text
                provisionalTail = {
                    AssistantBodyText(
                        itemId = item.id,
                        roundIndex = index,
                        text = text,
                        streaming = true,
                        pending = true,
                        readingFollow = readingFollow,
                    )
                }
            }
            if (hasWork) {
                AgentWorkProcess(
                    id = "work-${item.id}",
                    thinking = item.thinking,
                    thinkingStreaming = thinkingStreaming,
                    thinkingSeconds = null,
                    tools = item.tools,
                    active = item.pending,
                    elapsedMs = item.elapsedMs,
                    answering = answering,
                    answerBodyVisible = answerBodyVisible,
                    stageNotes = stageNotes,
                    tail = provisionalTail,
                )
            }
            roundViews.forEachIndexed { index, round ->
                val isStageRound = hasRoundHistory && round.calls.isNotEmpty()
                val isProvisionalRound = index == provisionalRoundIndex
                if (!isStageRound && !isProvisionalRound && round.text.isNotBlank()) {
                    val isLastRound = index == roundViews.lastIndex
                    AssistantBodyText(
                        itemId = item.id,
                        roundIndex = index,
                        text = round.text,
                        streaming = item.pending && isLastRound && (item.streamPhase == null || answering),
                        pending = item.pending && isLastRound,
                        readingFollow = readingFollow,
                    )
                }
            }
            // 模型输出的图片：铺满正文宽度等比展示，点击整屏预览（可保存到相册）。
            if (hasImages) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (bodyText != null) 8.dp else 2.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    galleryImages.forEach { path ->
                        VaporPhoto(
                            ref = path,
                            contentDescription = VaporI18n.localize("模型生成的图片"),
                            modifier = Modifier.fillMaxWidth(),
                            corner = 14.dp,
                            fitWidth = true,
                            maxHeight = 420.dp,
                            onClick = { previewRef = path },
                        )
                    }
                }
            }
            // 模型通过 deliver_files 交付的文件 / 图片：图片铺开预览，文件显示文件卡片（点开可打开 / 分享）。
            if (hasDelivered) {
                DeliveredFilesSection(
                    files = item.deliveredFiles,
                    onPreviewImage = { previewRef = it },
                    onOpenFile = { openedDelivered = it },
                    modifier = Modifier.padding(top = if (bodyText != null || hasImages) 8.dp else 2.dp, bottom = 2.dp),
                )
            }
            if (bodyText == null && !hasAnyImages && !hasDelivered && item.pending && !hasWork && !suppressWaiting) {
                AgentRunWaitingRow()
            }
            // 知识库引用：自动召回命中的片段，折叠成一行「参考资料 · N」，展开看列表，点某条看详情。
            if (item.knowledgeRefs.isNotEmpty()) {
                KnowledgeRefsBlock(
                    itemId = item.id,
                    refs = item.knowledgeRefs,
                    onOpenRef = onOpenKnowledgeRef,
                    modifier = Modifier.padding(top = if (bodyText != null || hasAnyImages || hasDelivered) 8.dp else 2.dp),
                )
            }
            // 操作条只挂在最终回答下面：流式进行中（pending）不出现。
            if ((bodyText != null || hasAnyImages || hasDelivered) && !item.pending) {
                MessageActionBar(
                    text = bodyText.orEmpty(),
                    fullText = fullText,
                    showTurnActions = canOperateTurn,
                    showCopy = bodyText != null,
                    showSpeak = bodyText != null,
                    speaking = speaking,
                    onSpeak = onSpeak,
                    swipeIndex = swipeIndex,
                    swipeCount = swipeCount,
                    onSwipePrev = onSwipePrev,
                    onSwipeNext = onSwipeNext,
                    elapsedMs = item.elapsedMs,
                    tokens = item.tokens,
                    onRegenerate = onRegenerate,
                    onDelete = { onDeleteTurn(item.id) },
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            }
        }
    }
    previewRef?.let { ref ->
        ChatImageViewerDialog(ref = ref, onDismiss = { previewRef = null })
    }
    openedDelivered?.let { file ->
        DeliveredFileSheet(file = file, onDismiss = { openedDelivered = null })
    }
}

/**
 * 助手消息下方的「参考资料 · N」折叠块：展开后逐条显示 `[Source N]`、条目标题与相关度、片段摘要；
 * 点某一条由上层打开引用详情弹层（[studio.unl.vapor.KnowledgeRefSheet]）。
 */
@Composable
private fun KnowledgeRefsBlock(
    itemId: Long,
    refs: List<KnowledgeRef>,
    onOpenRef: (KnowledgeRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by rememberSaveable(itemId) { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(8.dp))
                .clickable { expanded = !expanded }
                .padding(horizontal = 2.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            VaporText(
                text = "参考资料 · ${refs.size}",
                style = VaporType.Caption.copy(fontSize = 12.sp).chatLeading(),
                color = VaporColors.OnSurfaceVariant,
            )
            VaporText(
                text = if (expanded) "收起" else "展开",
                style = VaporType.Caption.copy(fontSize = 11.sp).chatLeading(),
                color = VaporColors.TextTertiary,
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                refs.forEachIndexed { index, ref ->
                    val title = ref.title.ifBlank { "未命名资料" }
                    val score = String.format(java.util.Locale.US, "%.2f", ref.score)
                    val snippet = ref.content.replace('\n', ' ').trim()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(VaporCorners.Soft)
                            .background(VaporColors.ComposerSurface)
                            .clickable { onOpenRef(ref) }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        VaporText(
                            text = "[Source ${index + 1}]  $title · 相关度 $score",
                            style = VaporType.Caption.copy(fontSize = 12.sp).chatLeading(),
                            color = VaporColors.OnSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            localize = false,
                        )
                        if (snippet.isNotEmpty()) {
                            VaporText(
                                text = snippet.take(120) + if (snippet.length > 120) "…" else "",
                                modifier = Modifier.padding(top = 2.dp),
                                style = VaporType.Caption.copy(fontSize = 11.sp).chatLeading(),
                                color = VaporColors.TextTertiary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                localize = false,
                            )
                        }
                    }
                }
            }
        }
    }
}