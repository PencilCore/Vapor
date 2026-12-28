// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import studio.unl.vapor.memory.FlashBank
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.Stable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.components.LocalEmbeddedTopExtra
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporSearchField
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.components.VaporSubBar
import studio.unl.vapor.ui.components.VaporTabHost
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/**
 * 库：顶部固定一条分段切换（记忆｜闪记｜知识库），
 * 下面嵌入各自原有页面（列表、详情、设置全部保留）。「记录」并入「闪记」页签，与闪记列表在同一页展示。
 * 记忆页签 = 一份 memory.md（总开关 + 全文 + 编辑 / 清空 + 拼装字数上限），不再有记忆列表 / 筛选 / 回收站；
 * 知识库页签恢复入口，采用简化机制：只有一份知识库，就是知识条目的列表（新增 / 编辑 / 删除）。
 *
 * 闪记页签做懒加载：只有首次切到「闪记」后才组合它的内容
 * （记录、闪记列表、标签模板与已记入状态都在那时才读取），停留在记忆库时不加载闪记相关的数据；
 * 知识库页签同样在首次切到时才读取知识条目。
 *
 * - embedded = true：嵌在主界面分页里，顶栏由主界面常驻顶栏承载（标题即「库」）；
 * - embedded = false：设置页 / 应用内导航打开的独立页，自己画返回顶栏（标题「库」）。
 */
/**
 * 「库」页顶栏回收站按钮的跨页请求：主界面常驻顶栏点击回收站时自增 [openRequest]，
 * 库页打开全屏回收站（[VaultTrashScreen]），消费后清零。
 */
@Stable
class MemoryTrashController {
    var openRequest by mutableIntStateOf(0)
        private set

    fun requestOpen() {
        openRequest += 1
    }

    fun consumeOpen() {
        openRequest = 0
    }
}

@Composable
fun MemoryKnowledgeScreen(
    viewModel: ChatViewModel,
    onBack: () -> Unit,
    embedded: Boolean = false,
    initialTab: Int = 0,
    trashController: MemoryTrashController = remember { MemoryTrashController() },
) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab.coerceIn(0, MemoryKnowledgeTabLabels.lastIndex)) }
    // 全屏回收站（只收闪记）：由顶栏回收站按钮打开；BackHandler 与返回箭头都能关掉。
    var showTrash by remember { mutableStateOf(false) }
    LaunchedEffect(trashController.openRequest) {
        if (trashController.openRequest > 0) {
            showTrash = true
            trashController.consumeOpen()
        }
    }
    // 懒加载开关：闪记页签首次被选中之前一直是 false，不组合它的内容。
    var flashVisited by rememberSaveable { mutableStateOf(tab == 1) }
    // 懒加载开关：知识库页签首次被选中之前一直是 false，不读取知识条目。
    var knowledgeVisited by rememberSaveable { mutableStateOf(tab == 2) }
    // 刚捕获的闪记自动入库后，自动切到「闪记」页签（由闪记页打开它的详情）。
    val pendingFlashId = FlashBank.pendingOpenFlashId
    LaunchedEffect(pendingFlashId) {
        if (pendingFlashId != null) tab = 1
    }
    // 通过小帮手添加的闪记直接进入「待整理」：同样切到「闪记」页签（由闪记页落到待整理列表并清搜索）。
    val pendingRevealFlashId = FlashBank.pendingRevealFlashId
    LaunchedEffect(pendingRevealFlashId) {
        if (pendingRevealFlashId != null) tab = 1
    }
    LaunchedEffect(tab) {
        if (tab == 1) flashVisited = true
        if (tab == 2) knowledgeVisited = true
    }
    val density = LocalDensity.current
    val statusTopDp = with(density) { WindowInsets.statusBars.getTop(density).toDp() }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (embedded) Modifier else Modifier.background(VaporColors.Surface)),
    ) {
        CompositionLocalProvider(LocalEmbeddedTopExtra provides EmbeddedPillTabsExtra) {
            VaporTabHost(
                targetState = tab,
                label = "memoryKnowledgeContent",
                modifier = Modifier.fillMaxSize(),
                forward = { initial, target -> target > initial },
            ) { current ->
                when (current) {
                    0 -> MemoryBankScreen(
                        viewModel = viewModel,
                        onBack = onBack,
                        embedded = true,
                    )
                    else -> when {
                        current == 1 && flashVisited -> FlashWorkspaceScreen(viewModel = viewModel, onBack = onBack)
                        current == 2 && knowledgeVisited -> KnowledgeVaultScreen(viewModel = viewModel, onBack = onBack)
                        else -> Unit
                    }
                }
            }
        }
        if (embedded) {
            // 分段切换条固定在常驻顶栏（56dp）正下方，不随各子页列表滚动；子页内容通过 LocalEmbeddedTopExtra 让出高度。
            EmbeddedPinnedPillTabs(
                labels = MemoryKnowledgeTabLabels,
                selectedIndex = tab,
                onSelect = { tab = it },
                modifier = Modifier.align(Alignment.TopStart),
            )
        } else {
            // 独立页（设置入口 / 应用内导航）：实色底自绘「返回顶栏 + 分段条」，与隐私页同款；不再把页签叠在顶栏上。
            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(VaporColors.Surface)
                    .windowInsetsPadding(WindowInsets.statusBars),
            ) {
                VaporSubBar(
                    title = "库",
                    onBack = onBack,
                    actions = {
                        // 回收站入口：嵌在主界面分页时这个按钮在主界面常驻顶栏上；独立页（含双栏右栏的「库」）在这里自带一个。
                        VaporIconButton(
                            icon = VaporSolidIcons.Trash,
                            contentDescription = VaporI18n.localize("回收站"),
                            onClick = { trashController.requestOpen() },
                        )
                    },
                )
                MemoryKnowledgeTabs(
                    tab = tab,
                    onTabChange = { tab = it },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp, bottom = 4.dp),
                )
            }
        }
        if (showTrash) {
            VaultTrashScreen(viewModel = viewModel, onBack = { showTrash = false })
        }
    }
}

private val MemoryKnowledgeTabLabels = listOf("记忆", "闪记", "知识库")

/**
 * 「库」页三个页签（记忆 / 闪记 / 知识库）统一的搜索行：
 * 搜索框占据左侧全部剩余宽度，页签操作按钮统一排在右侧；行高与底部间距以闪记页签的搜索行为准。
 */
@Composable
internal fun VaultSearchRow(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    buttons: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporSearchField(
            value = query,
            onValueChange = onQueryChange,
            modifier = Modifier.weight(1f),
            placeholder = placeholder,
        )
        buttons()
    }
}

/** 嵌在主界面分页顶部的固定胶囊分段条占位：分段条 36dp + 上下各 4dp = 44dp，再留 4dp 呼吸。 */
internal val EmbeddedPillTabsExtra = 48.dp

/**
 * 固定在主界面常驻顶栏（56dp）正下方的胶囊分段条：左右 16dp、上下各 4dp，高 36dp。
 * 「库」（记忆库｜闪记｜知识库）与「自动化」（经验库｜学习）共用同一个组件，保证两页页签同款、同高、同位置。
 */
@Composable
internal fun EmbeddedPinnedPillTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.statusBars)
            .padding(top = VaporSize.BarHeight),
    ) {
        VaporPillTabs(
            labels = labels,
            selectedIndex = selectedIndex,
            onSelect = onSelect,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

@Composable
private fun MemoryKnowledgeTabs(
    tab: Int,
    onTabChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    VaporPillTabs(
        labels = MemoryKnowledgeTabLabels,
        selectedIndex = tab,
        onSelect = onTabChange,
        modifier = modifier,
    )
}

/** 设置类页面顶部的胶囊分段切换（底：Surface1 + 描边；选中块：SurfaceContainerHigh 滑动高亮），与「记忆库｜闪记」同款。 */
@Composable
internal fun VaporPillTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = VaporCorners.Soft
    val activeIndex = selectedIndex.coerceIn(0, labels.lastIndex)
    // 选中高亮块按页签序号在各项之间平滑滑动（短促缓动，与全局分段页签动效一致）。
    val slide by animateFloatAsState(
        targetValue = activeIndex.toFloat(),
        animationSpec = tween(durationMillis = VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
        label = "memoryKnowledgeTabSlide",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(shape)
            .background(VaporColors.Surface1)
            .border(1.dp, VaporColors.ComposerBorder, shape)
            .drawBehind {
                val inset = 2.dp.toPx()
                val pillWidth = (size.width - inset * 2f) / labels.size
                if (pillWidth > 0f) {
                    val radius = VaporCorners.SoftRadius.toPx()
                    drawRoundRect(
                        color = VaporColors.SurfaceContainerHigh,
                        topLeft = Offset(inset + slide * pillWidth, inset),
                        size = Size(pillWidth, size.height - inset * 2f),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            },
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            labels.forEachIndexed { index, label ->
                val selected = index == activeIndex
                val interaction = rememberVaporInteractionSource()
                val textColor by animateColorAsState(
                    targetValue = if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant,
                    animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
                    label = "memoryKnowledgeTabText",
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(shape)
                        .vaporClickable(interaction) { onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    VaporText(
                        text = label,
                        style = VaporType.BodySmall.copy(
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        ),
                        color = textColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}