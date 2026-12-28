// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import studio.unl.vapor.ChatViewModel

/**
 * 主界面（会话列表）的共享接线：把 HomeScreen 需要的全部数据 / 回调一次性接好。
 *
 * - 单栏（竖屏）：由 [studio.unl.vapor.ChatScreen] 的主界面覆盖层调用（sidebar = false）；
 * - 双栏（宽屏）：由 [HomeSidebar] 作为左侧常驻会话栏调用（sidebar = true）。
 *
 * 两边共用同一份 [HomeUiState] 与同一个 ChatViewModel，行为与筛选状态完全一致。
 */
@Composable
fun HomeSurface(
    viewModel: ChatViewModel,
    home: HomeUiState,
    /** 主界面当前是否停在屏内（控制运行流光与离开时的多选清理）；侧栏常驻传 true。 */
    active: Boolean,
    /** 是否作为双栏左侧会话栏渲染（只组合会话列表页，底部 dock 走右栏导航）。 */
    sidebar: Boolean,
    /** 选定会话 / 新建对话 / 复用配置后进入对话：单栏 = 翻到对话页并收起主界面；双栏 = 右栏切回对话。 */
    onEnterConversation: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenProviders: () -> Unit,
    onOpenMemory: () -> Unit,
    activeModelLabel: String,
    onTabChange: (Int) -> Unit = {},
    jumpToTabTick: Int = 0,
    currentConversationId: String = "",
    dockSelectedTab: Int? = null,
    onDockSelect: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    HomeScreen(
        modifier = modifier,
        // 临时会话离开即弃，任何情况下都不进主界面会话列表（即使刚返回的过渡帧也先滤掉）。
        conversations = remember(viewModel.conversations) {
            viewModel.conversations.filterNot { it.ephemeral }
        },
        folders = viewModel.folders,
        projects = viewModel.projects,
        projectFilter = home.projectFilter,
        onProjectFilterChange = { home.projectFilter = it },
        onOpenProjectManager = {
            home.projectManagerInitialId = null
            home.projectManagerOpen = true
        },
        onCreateProject = {
            home.projectCreateMoveTarget = null
            home.projectCreateOpen = true
        },
        onCreateProjectForConversation = { conversation ->
            home.projectCreateMoveTarget = conversation
            home.projectCreateOpen = true
        },
        onConversationMoveToProject = { conversation, projectId ->
            viewModel.moveConversationToProject(conversation.id, projectId)
        },
        runningConversationIds = viewModel.runningConversationIds,
        active = active,
        selectionMode = home.selectionMode,
        onSelectionModeChange = { home.selectionMode = it },
        selectedIds = home.selectedIds,
        onSelectedIdsChange = { home.selectedIds = it },
        onNewConversation = {
            // 主页正在按某个项目筛选时，新建对话默认归属到该项目；
            // 对话模式跟随主页顶栏当前选中的「任务 / 聊天」分页，不再沿用上次新建会话留下的模式。
            viewModel.newConversation(home.projectFilter, chatOnlyOverride = home.modeFilter)
            onEnterConversation()
        },
        onConversationSelected = { conversation, _ ->
            viewModel.selectConversation(conversation.id)
            onEnterConversation()
        },
        // 手指按到会话条目就先懒加载正文（还没抬手）：把读库 / 解码与点开后的页面转场重叠。
        onConversationPrefetch = { conversation -> viewModel.ensureConversationLoaded(conversation.id) },
        onConversationTogglePin = { conversation -> viewModel.togglePinConversation(conversation.id) },
        onConversationRename = { conversation, title -> viewModel.renameConversation(conversation.id, title) },
        onConversationReuseConfig = { conversation ->
            if (viewModel.reuseConversationConfig(conversation.id)) onEnterConversation()
        },
        onConversationDelete = { conversation -> viewModel.deleteConversation(conversation.id) },
        onConversationsDelete = { list -> viewModel.deleteConversations(list.map { it.id }) },
        onConversationArchive = { conversation -> viewModel.archiveConversation(conversation.id) },
        onConversationsArchive = { list -> viewModel.archiveConversations(list.map { it.id }) },
        memoryTrashController = home.trashController,
        onConversationMoveToFolder = { conversation, folderId ->
            viewModel.moveConversationToFolder(conversation.id, folderId)
        },
        onFolderCreate = { name -> viewModel.createFolder(name) },
        onFolderRename = { folder, name -> viewModel.renameFolder(folder.id, name) },
        onFolderDelete = { folder -> viewModel.deleteFolder(folder.id) },
        onConversationSetTags = { conversation, tags ->
            viewModel.setConversationTags(conversation.id, tags)
        },
        onConversationExtractExperience = { conversation ->
            viewModel.requestExtractExperience(conversation.id)
        },
        onConversationSummarizeTitle = { conversation ->
            viewModel.summarizeConversationTitle(conversation.id)
        },
        onConversationsAddTag = { list, tag ->
            viewModel.addTagToConversations(list.map { it.id }, tag)
        },
        onTagRename = { oldName, newName -> viewModel.renameConversationTag(oldName, newName) },
        onTagDelete = { name -> viewModel.deleteConversationTag(name) },
        onOpenSettings = onOpenSettings,
        onOpenProviders = onOpenProviders,
        onOpenMemory = onOpenMemory,
        activeModelLabel = activeModelLabel,
        personaFilter = home.personaFilter,
        filterController = home.filterController,
        personas = viewModel.allPersonas,
        onPersonaFilterChange = { home.personaFilter = it },
        modeFilter = home.modeFilter,
        conversationsLoaded = viewModel.restoreDone,
        viewModel = viewModel,
        onTabChange = onTabChange,
        jumpToTabTick = jumpToTabTick,
        jumpToLibraryTick = home.jumpToLibraryTick,
        onJumpToLibraryHandled = { home.jumpToLibraryTick = 0 },
        sidebar = sidebar,
        currentConversationId = currentConversationId,
        dockSelectedTab = dockSelectedTab,
        onDockSelect = onDockSelect,
    )
}