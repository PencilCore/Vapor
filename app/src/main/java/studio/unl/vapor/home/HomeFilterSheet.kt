// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import studio.unl.vapor.PersonaStore
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ConversationFolder
import studio.unl.vapor.Persona
import studio.unl.vapor.project.Project
import studio.unl.vapor.ui.components.LocalVaporSheetController
import studio.unl.vapor.ui.components.VaporButton
import studio.unl.vapor.ui.components.VaporChip
import studio.unl.vapor.ui.components.VaporDropdownMenu
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporMenuItem
import studio.unl.vapor.ui.components.VaporSolidIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporMotion
import studio.unl.vapor.ui.theme.VaporType
import studio.unl.vapor.ui.theme.VaporCorners

/** 筛选面板当前的文件夹归类：全部 / 未分类（根目录）/ 某个文件夹。 */
internal sealed interface DrawerFolderFilter {
    data object All : DrawerFolderFilter
    data object Root : DrawerFolderFilter
    data class Folder(val id: String) : DrawerFolderFilter
}

internal enum class DrawerTimeFilter(val label: String) {
    All("全部时间"),
    Today("今天"),
    Last7("近 7 天"),
    Last30("近 30 天"),
    Older("更早"),
}

internal enum class DrawerSort(val label: String) {
    Recent("最近活跃"),
    Oldest("最早创建"),
    Title("标题"),
}

/** 主界面顶栏筛选入口与筛选面板之间的轻量控制器。 */
@Stable
class HomeFilterController {
    var label by mutableStateOf("全部对话")
    var openRequest by mutableIntStateOf(0)
    fun requestOpen() {
        openRequest += 1
    }
    /** 请求已处理：清掉标记，避免离开页面再回来时 LaunchedEffect 重放旧请求把筛选面板又弹出来。 */
    fun consumeOpen() {
        openRequest = 0
    }
}

/**
 * 主界面「菜单与筛选」面板：项目 / 文件夹 / 标签 / 时间 / 排序 / 人格 分区直接点选。
 *
 * - 项目页签同时承担项目功能入口：切换项目筛选、新建项目、进入项目管理；
 * - 所有条件都是「即选即生效」：不关闭面板，标题下方实时显示匹配数量，方便连续组合多个条件；
 * - 顶部「筛选与排序」+ 关闭，底部固定「重置」与主按钮「查看 N 个结果」，中间内容按需滚动；
 * - 条件区高度取所有 Tab 里最高的一档并固定下来（不超过系统弹层上限），切换 Tab 或改条件时面板高度不跳变。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HomeFilterSheetContent(
    folders: List<ConversationFolder>,
    folderFilter: DrawerFolderFilter,
    totalCount: Int,
    matchCount: Int,
    rootCount: Int,
    countInFolder: Map<String, Int>,
    /** 项目列表与当前项目筛选：项目入口并入面板「项目」页签，不再在主页单占一行。 */
    projects: List<Project> = emptyList(),
    projectFilter: String? = null,
    /** 各项目名下会话数（key = 项目 id；key "" = 未归属任何项目的未分类会话）。 */
    projectCounts: Map<String, Int> = emptyMap(),
    onProjectFilterChange: (String?) -> Unit = {},
    onCreateProject: () -> Unit = {},
    onOpenProjectManager: () -> Unit = {},
    tags: List<String>,
    tagFilter: String?,
    timeFilter: DrawerTimeFilter,
    sortMode: DrawerSort,
    personaFilter: String?,
    personas: List<Persona>,
    /** 各人格名下会话数：key "" = 默认人格，其他 = 人格 id。 */
    personaCounts: Map<String, Int> = emptyMap(),
    onFolderFilterChange: (DrawerFolderFilter) -> Unit,
    onTagFilterChange: (String?) -> Unit,
    onTimeFilterChange: (DrawerTimeFilter) -> Unit,
    onSortChange: (DrawerSort) -> Unit,
    onPersonaFilterChange: (String?) -> Unit,
    onReset: () -> Unit,
    onCreateFolder: () -> Unit,
    onRenameFolder: (ConversationFolder) -> Unit,
    onDeleteFolder: (ConversationFolder) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheet = LocalVaporSheetController.current
    // 面板内按钮统一先播完收起动画再回调，和点遮罩 / 返回键的收起手感一致。
    val closeAnimated = {
        if (sheet != null) sheet.dismissThen(onDismiss) else onDismiss()
    }

    val hasActiveFilter = projectFilter != null ||
        folderFilter != DrawerFolderFilter.All ||
        tagFilter != null ||
        timeFilter != DrawerTimeFilter.All ||
        sortMode != DrawerSort.Recent ||
        personaFilter != null
    // 默认停在「项目」页签：它是面板里的第一个、也是主页的长期工作区入口。
    var activeTab by remember { mutableStateOf(FilterTab.Project) }
    fun tabHasActive(tab: FilterTab): Boolean = when (tab) {
        FilterTab.Project -> projectFilter != null
        FilterTab.Persona -> personaFilter != null
        FilterTab.Folder -> folderFilter != DrawerFolderFilter.All
        FilterTab.Tag -> tagFilter != null
        FilterTab.Time -> timeFilter != DrawerTimeFilter.All
        FilterTab.Sort -> sortMode != DrawerSort.Recent
    }

    // 单个 Tab 的条件区内容：统一内边距 + 可滚动，由外层按「所有 Tab 的最高一档」固定展示。
    @Composable
    fun FilterTabPage(tab: FilterTab) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when (tab) {
                FilterTab.Project -> Column {
                    FilterSectionLabel(text = "项目", icon = Icons.Outlined.FolderOpen)
                    Spacer(modifier = Modifier.height(8.dp))
                    FilterCard {
                        // 项目不设「所有项目」项：未归属任何项目的会话归为「未分类」，
                        // 再次点选当前项取消项目筛选，回到全部对话。
                        FilterFolderRow(
                            label = "未分类",
                            count = projectCounts[""] ?: 0,
                            selected = projectFilter == "",
                            icon = Icons.Outlined.FolderOpen,
                            onClick = { onProjectFilterChange(if (projectFilter == "") null else "") },
                        )
                        projects.forEach { project ->
                            FilterRowDivider()
                            FilterFolderRow(
                                label = "${project.icon} ${project.name}",
                                count = projectCounts[project.id] ?: 0,
                                selected = projectFilter == project.id,
                                icon = Icons.Outlined.Folder,
                                onClick = { onProjectFilterChange(if (projectFilter == project.id) null else project.id) },
                            )
                        }
                        FilterRowDivider()
                        FilterActionRow(
                            text = "新建项目",
                            icon = Icons.Outlined.Add,
                            tint = VaporColors.Primary,
                            onClick = onCreateProject,
                        )
                        FilterRowDivider()
                        FilterActionRow(
                            text = "管理项目…",
                            icon = Icons.Outlined.Settings,
                            tint = VaporColors.OnSurfaceVariant,
                            onClick = onOpenProjectManager,
                        )
                    }
                }

                FilterTab.Persona -> FilterPersonaSection(
                    personas = personas,
                    personaFilter = personaFilter,
                    personaCounts = personaCounts,
                    onPersonaFilterChange = onPersonaFilterChange,
                )

                FilterTab.Folder -> Column {
                    // 文件夹：主范围导航（对应顶栏标题），带重命名 / 删除与新建入口
                    FilterSectionLabel(text = "文件夹", icon = Icons.Outlined.Folder)
                    Spacer(modifier = Modifier.height(8.dp))
                    FilterCard {
                        FilterFolderRow(
                            label = "全部对话",
                            count = totalCount,
                            selected = folderFilter == DrawerFolderFilter.All,
                            icon = Icons.Outlined.ChatBubbleOutline,
                            onClick = { onFolderFilterChange(DrawerFolderFilter.All) },
                        )
                        FilterRowDivider()
                        FilterFolderRow(
                            label = "未分类",
                            count = rootCount,
                            selected = folderFilter == DrawerFolderFilter.Root,
                            icon = Icons.Outlined.FolderOpen,
                            onClick = { onFolderFilterChange(DrawerFolderFilter.Root) },
                        )
                        folders.forEach { folder ->
                            FilterRowDivider()
                            FilterFolderRow(
                                label = folder.name,
                                count = countInFolder[folder.id] ?: 0,
                                selected = (folderFilter as? DrawerFolderFilter.Folder)?.id == folder.id,
                                icon = Icons.Outlined.Folder,
                                onClick = { onFolderFilterChange(DrawerFolderFilter.Folder(folder.id)) },
                                onRename = { onRenameFolder(folder) },
                                onDelete = { onDeleteFolder(folder) },
                            )
                        }
                        FilterRowDivider()
                        FilterActionRow(
                            text = "新建文件夹",
                            icon = Icons.Outlined.Add,
                            tint = VaporColors.Primary,
                            onClick = onCreateFolder,
                        )
                    }
                }

                FilterTab.Tag -> Column {
                    FilterSectionLabel(text = "标签", icon = VaporIcons.Tag)
                    Spacer(modifier = Modifier.height(8.dp))
                    if (tags.isEmpty()) {
                        FilterEmptyHint("还没有标签")
                    } else {
                        FilterChipFlow {
                            VaporChip(
                                text = "不限",
                                selected = tagFilter == null,
                                onClick = { onTagFilterChange(null) },
                            )
                            tags.forEach { tag ->
                                VaporChip(
                                    text = tag,
                                    selected = tagFilter == tag,
                                    onClick = { onTagFilterChange(tag) },
                                )
                            }
                        }
                    }
                }

                FilterTab.Time -> Column {
                    FilterSectionLabel(text = "时间", icon = Icons.Outlined.Schedule)
                    Spacer(modifier = Modifier.height(8.dp))
                    FilterChipFlow {
                        DrawerTimeFilter.entries.forEach { option ->
                            VaporChip(
                                text = option.label,
                                selected = timeFilter == option,
                                onClick = { onTimeFilterChange(option) },
                            )
                        }
                    }
                }

                FilterTab.Sort -> Column {
                    FilterSectionLabel(text = "排序", icon = Icons.Outlined.Sort)
                    Spacer(modifier = Modifier.height(8.dp))
                    FilterChipFlow {
                        DrawerSort.entries.forEach { option ->
                            VaporChip(
                                text = option.label,
                                selected = sortMode == option,
                                onClick = { onSortChange(option) },
                            )
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        // ── 标题区：标题 + 实时匹配数量 + 关闭按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                VaporText(
                    text = "筛选与排序",
                    style = VaporType.SheetTitle,
                    maxLines = 1,
                )
                VaporText(
                    text = if (hasActiveFilter) {
                        "匹配 $matchCount 个对话 · 共 $totalCount 个"
                    } else {
                        "共 $totalCount 个对话"
                    },
                    modifier = Modifier.padding(top = 2.dp),
                    style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    color = VaporColors.OnSurfaceVariant,
                    maxLines = 1,
                )
            }
            VaporIconButton(
                icon = VaporIcons.Close,
                contentDescription = VaporI18n.localize("关闭筛选"),
                onClick = closeAnimated,
                buttonSize = 40.dp,
                iconSize = 18.dp,
                tint = VaporColors.OnSurfaceVariant,
            )
        }

        // ── 分类 Tab 栏：项目 / 人格 / 文件夹 / 标签 / 时间 / 排序，每次只展示一类条件
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterTab.entries.forEach { tab ->
                FilterTabChip(
                    text = tab.label,
                    selected = activeTab == tab,
                    active = tabHasActive(tab),
                    onClick = { activeTab = tab },
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(VaporColors.Hairline),
        )

        // ── 条件区：所有 Tab 都参与测量并取最高一档作为固定高度，切换 Tab 时面板高度不跳变；
        //    单个 Tab 内容超出固定高度时在条件区内滚动，内容较少时下方留白。
        SubcomposeLayout(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
        ) { constraints ->
            val measured = FilterTab.entries.map { tab ->
                subcompose(tab) { FilterTabPage(tab) }.map { it.measure(constraints) }
            }
            val stableHeight = measured.maxOfOrNull { placeables ->
                placeables.maxOfOrNull { it.height } ?: 0
            } ?: 0
            layout(constraints.maxWidth, stableHeight) {
                measured[activeTab.ordinal].forEach { it.placeRelative(0, 0) }
            }
        }

        // ── 底部操作：重置 + 主按钮（主按钮带当前匹配数量）
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(VaporColors.Hairline),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 16.dp, top = 10.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterResetAction(
                enabled = hasActiveFilter,
                onClick = onReset,
            )
            VaporButton(
                text = "查看 $matchCount 个结果",
                onClick = closeAnimated,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** 筛选面板顶部的分类 Tab：一次只显示一类条件，互不干扰。 */
private enum class FilterTab(val label: String) {
    Project("项目"),
    Persona("人格"),
    Folder("文件夹"),
    Tag("标签"),
    Time("时间"),
    Sort("排序"),
}

/** 筛选面板的分类 Tab：选中 = 主色浅底 + 主色半粗；右上角小圆点表示该分类有生效条件。 */
@Composable
private fun FilterTabChip(
    text: String,
    selected: Boolean,
    active: Boolean,
    onClick: () -> Unit,
) {
    val interaction = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (selected) VaporColors.Primary.copy(alpha = 0.14f) else VaporColors.SurfaceContainerHigh,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "filterTabBg",
    )
    val foreground by animateColorAsState(
        targetValue = if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "filterTabFg",
    )
    Row(
        modifier = Modifier
            .height(34.dp)
            .clip(VaporCorners.Soft)
            .background(background)
            .then(Modifier.vaporPressOverlay(interaction, color = VaporColors.StateOverlayPress))
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        VaporText(
            text = text,
            style = VaporType.Caption.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = foreground,
            maxLines = 1,
        )
        if (active) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant),
            )
        }
    }
}

/** 没有可选内容时的提示文字。 */
@Composable
private fun FilterEmptyHint(text: String) {
    VaporText(
        text = text,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 8.dp),
        style = VaporType.Caption.copy(fontSize = 13.sp, lineHeight = 19.sp),
        color = VaporColors.OnSurfaceVariant,
    )
}

/** 「人格」Tab：按人格分类分组，置顶优先；「全部人格」「默认人格」常驻最上方。 */
@Composable
private fun FilterPersonaSection(
    personas: List<Persona>,
    personaFilter: String?,
    personaCounts: Map<String, Int>,
    onPersonaFilterChange: (String?) -> Unit,
) {
    val ordered = remember(personas) { PersonaStore.orderPersonas(personas) }
    val groups = remember(personas) {
        val order = PersonaStore.CATEGORY_OPTIONS
        val categories = ordered.map { PersonaStore.categoryOf(it) }.distinct()
            .sortedWith(compareBy { cat -> order.indexOf(cat).let { if (it < 0) Int.MAX_VALUE else it } })
        categories.map { cat -> cat to ordered.filter { PersonaStore.categoryOf(it) == cat } }
    }
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Column {
            FilterSectionLabel(text = "按人格筛选", icon = VaporIcons.Persona)
            Spacer(modifier = Modifier.height(8.dp))
            FilterChipFlow {
                VaporChip(
                    text = "全部人格",
                    selected = personaFilter == null,
                    onClick = { onPersonaFilterChange(null) },
                )
                VaporChip(
                    text = "默认人格" + filterCountSuffix(personaCounts[""] ?: 0),
                    selected = personaFilter == "",
                    onClick = { onPersonaFilterChange("") },
                )
            }
        }
        if (groups.isEmpty()) {
            FilterEmptyHint("还没有自定义人格")
        }
        groups.forEach { (category, list) ->
            Column {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    VaporText(
                        text = category,
                        style = VaporType.Caption.copy(
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 0.3.sp,
                        ),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.dp)
                            .background(VaporColors.Hairline),
                    )
                    VaporText(
                        text = "${list.size} 个",
                        style = VaporType.Caption.copy(fontSize = 11.5.sp, lineHeight = 16.sp),
                        color = VaporColors.TextTertiary,
                        maxLines = 1,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                FilterChipFlow {
                    list.forEach { persona ->
                        VaporChip(
                            text = persona.name + filterCountSuffix(personaCounts[persona.id] ?: 0),
                            selected = personaFilter == persona.id,
                            onClick = { onPersonaFilterChange(persona.id) },
                        )
                    }
                }
            }
        }
    }
}

private fun filterCountSuffix(count: Int): String = if (count > 0) " $count" else ""

/** 分区标题：小图标 + 13sp 标签，统一左缩进 4dp。 */
@Composable
private fun FilterSectionLabel(
    text: String,
    icon: ImageVector,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = VaporColors.OnSurfaceVariant,
        )
        VaporText(
            text = text,
            style = VaporType.Caption.copy(
                fontSize = 13.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** 筛选分区卡片：比弹层底略亮一档 + 细描边，圆角沿用全局 8dp。 */
@Composable
private fun FilterCard(
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(VaporCorners.Soft)
            .background(VaporColors.SurfaceContainerHigh)
            .border(1.dp, VaporColors.BorderSubtle, VaporCorners.Soft),
        content = content,
    )
}

/** 行间细横线：左右缩进，跟随卡片圆角裁切。 */
@Composable
private fun FilterRowDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

/** 筛选 chip 的统一流式排布（标签 / 时间 / 排序 / 人格共用）。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FilterChipFlow(
    content: @Composable () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        content()
    }
}

/** 文件夹行：选中态 = 主色浅底 + 主色文字图标 + 右侧勾选；未选中态保持透明，行间用细线分隔。 */
@Composable
private fun FilterFolderRow(
    label: String,
    count: Int,
    selected: Boolean,
    icon: ImageVector,
    onClick: () -> Unit,
    onRename: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val interactionSource = rememberVaporInteractionSource()
    val background by animateColorAsState(
        targetValue = if (selected) VaporColors.PrimaryTint else Color.Transparent,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "filterFolderRowBg",
    )
    val accent by animateColorAsState(
        targetValue = if (selected) VaporColors.Primary else VaporColors.OnSurface,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "filterFolderRowAccent",
    )
    val iconTint by animateColorAsState(
        targetValue = if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant,
        animationSpec = tween(durationMillis = VaporMotion.DurationTabTint, easing = VaporMotion.Standard),
        label = "filterFolderRowIcon",
    )
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 50.dp)
                .background(background)
                .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayHover))
                .vaporClickable(interactionSource, onClick = onClick)
                .padding(start = 12.dp, end = if (onRename != null || onDelete != null) 2.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            VaporIcon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = iconTint,
            )
            VaporText(
                text = label,
                modifier = Modifier.weight(1f),
                style = VaporType.BodySmall.copy(
                    fontSize = 15.sp,
                    lineHeight = 20.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (selected) {
                VaporIcon(
                    imageVector = VaporIcons.Check,
                    contentDescription = VaporI18n.localize("已选中"),
                    modifier = Modifier.size(16.dp),
                    tint = VaporColors.Primary,
                )
            }
            VaporText(
                text = count.toString(),
                style = VaporType.Caption.copy(fontSize = 12.5.sp, lineHeight = 17.sp),
                color = if (selected) VaporColors.Primary.copy(alpha = 0.78f) else VaporColors.TextTertiary,
                maxLines = 1,
            )
            if (onRename != null || onDelete != null) {
                // 按钮 + 菜单放同一个 Box：菜单锚定到按钮本身，右对齐贴在按钮正下方。
                Box(contentAlignment = Alignment.Center) {
                    VaporIconButton(
                        icon = VaporSolidIcons.More,
                        contentDescription = VaporI18n.localize("文件夹更多"),
                        onClick = { menuOpen = true },
                        buttonSize = 40.dp,
                        iconSize = 20.dp,
                        tint = VaporColors.OnSurfaceVariant,
                    )
                    VaporDropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        if (onRename != null) {
                            VaporMenuItem(
                                text = "重命名",
                                icon = Icons.Outlined.Edit,
                                onClick = { menuOpen = false; onRename() },
                            )
                        }
                        if (onDelete != null) {
                            VaporMenuItem(
                                text = "删除",
                                icon = Icons.Outlined.Delete,
                                onClick = { menuOpen = false; onDelete() },
                                isDanger = true,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 列表收尾的轻量动作行：新建文件夹 / 新建项目 / 管理项目共用。 */
@Composable
private fun FilterActionRow(
    text: String,
    icon: ImageVector,
    tint: Color,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(Modifier.vaporPressOverlay(interactionSource, color = VaporColors.StateOverlayHover))
            .vaporClickable(interactionSource, onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        VaporIcon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = tint,
        )
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = tint,
            maxLines = 1,
        )
    }
}

/** 底部左侧的「重置」：次要文字按钮，没有生效筛选时置灰不可点。 */
@Composable
private fun FilterResetAction(
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interactionSource = rememberVaporInteractionSource()
    Box(
        modifier = Modifier
            .height(48.dp)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(VaporCorners.Soft)
            .then(Modifier.vaporPressOverlay(interactionSource, enabled, color = VaporColors.StateOverlayPress))
            .vaporClickable(interactionSource, enabled, onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = "重置",
            style = VaporType.TextButton,
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}