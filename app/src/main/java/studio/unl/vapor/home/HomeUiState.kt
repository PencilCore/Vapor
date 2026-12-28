// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import studio.unl.vapor.Conversation
import studio.unl.vapor.MemoryTrashController

/**
 * 主界面（会话列表）相关的共享 UI 状态：由 VaporApp 持有，单栏时给 ChatScreen 里的主界面覆盖层用，
 * 双栏时给左侧会话栏用（两边共用同一份，旋转 / 缩放跨单双栏切换不丢多选、筛选、打开的二级页）。
 *
 * 只放纯界面状态；会话 / 项目等数据仍在 ChatViewModel 里。
 */
@Stable
class HomeUiState {
    /** 会话列表多选模式与已选会话 id。 */
    var selectionMode by mutableStateOf(false)
    var selectedIds by mutableStateOf<Set<String>>(emptySet())

    /** 顶栏筛选：人格（null 全部 / "" 默认人格 / id）、模式（false 任务 / true 聊天）、项目（null 全部 / "" 未分类 / id）。 */
    var personaFilter by mutableStateOf<String?>(null)
    var modeFilter by mutableStateOf(false)
    var projectFilter by mutableStateOf<String?>(null)

    /** 顶栏筛选入口与筛选面板之间的控制器（双栏下由侧栏搜索行左侧的筛选按钮触发）。 */
    val filterController = HomeFilterController()

    /** 「库」页顶栏回收站按钮的跨页请求控制器。 */
    val trashController = MemoryTrashController()

    /**
     * 外部请求把主界面翻到「库」分页（如底部「闪记已保存 · 点击查看」胶囊）：自增一次，
     * 单栏主界面收到后把分页 Pager 翻到第 1 页（库）——走主屏幕同款的嵌入式库界面，而不是独立二级页。
     */
    var jumpToLibraryTick by mutableIntStateOf(0)

    /** 会话管理 / 项目管理全屏二级页：单栏时由 ChatScreen 在整页上渲染，双栏时在右栏渲染（两处读同一份状态）。 */
    var sessionManagerOpen by mutableStateOf(false)
    var projectManagerOpen by mutableStateOf(false)
    var projectManagerInitialId by mutableStateOf<String?>(null)

    /** 新建项目弹层：直接盖在当前页面上，不把项目管理页拉到后面；取消后留在原页面。 */
    var projectCreateOpen by mutableStateOf(false)
    /** 从「移动到项目… → 新建项目…」进入时记住要移入新项目的会话，创建成功后自动移入。 */
    var projectCreateMoveTarget by mutableStateOf<Conversation?>(null)

    /** 退出多选（取消 / 批量操作完成后）。 */
    fun exitSelection() {
        selectionMode = false
        selectedIds = emptySet()
    }
}