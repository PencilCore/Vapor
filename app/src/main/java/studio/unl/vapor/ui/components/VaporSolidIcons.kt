// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Handyman
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Timeline
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 聊天页顶栏与右上角展开面板专用的实心图标组。
 * 同一套 Material Filled 血统、同一视觉重量，和全局的 Outlined 细线图标区分开；
 * 面板里每个入口各占一枚不同图标，不再复用同一个开关图形。
 */
object VaporSolidIcons {
    /** 顶栏右上角多选项入口。 */
    val Menu: ImageVector = Icons.Filled.Menu
    /** 列表行右侧「更多」竖排三点：实心圆点比细线版更清晰，小尺寸下也一眼看清。 */
    val More: ImageVector = Icons.Filled.MoreVert
    /** 人格入口。 */
    val Persona: ImageVector = Icons.Filled.Person
    /** 对话模式（Task 标准模式）。 */
    val Task: ImageVector = Icons.Filled.AutoAwesome
    /** 安全 / 隐私分区图标。 */
    val Shield: ImageVector = Icons.Filled.Shield
    /** 临时会话入口 / 开关（新建页右上角与对话页下拉）。 */
    val Ephemeral: ImageVector = Icons.Filled.HourglassEmpty
    /** 编排入口。 */
    val Orchestration: ImageVector = Icons.Filled.Hub
    /** 会话树入口（对话页多选面板里，排在编排下方）。 */
    val Tree: ImageVector = Icons.Filled.AccountTree
    /** 设置入口。 */
    val Settings: ImageVector = Icons.Filled.Settings
    /** 路线图入口。 */
    val Roadmap: ImageVector = Icons.Filled.Timeline
    /** 能力开关入口。 */
    val Tune: ImageVector = Icons.Filled.Tune
    /** 网络搜索入口。 */
    val Globe: ImageVector = Icons.Filled.Language
    /** 新对话页「屏幕」入口（前台实现倾向 / 虚拟屏）：手机轮廓样式。 */
    val Screen: ImageVector = Icons.Filled.Smartphone
    /** 新对话页「工具」入口（工具与能力开关）。 */
    val Tools: ImageVector = Icons.Filled.Handyman
    /** 工具菜单「知识库」入口。 */
    val Knowledge: ImageVector = Icons.Filled.Bookmarks
    /** 工具菜单「经验库」入口。 */
    val Experience: ImageVector = Icons.Filled.Lightbulb
    /** 主页面顶栏「会话管理」入口。 */
    val SessionManage: ImageVector = Icons.Filled.Inventory2
    /** 主页面顶栏「多选」入口（放在「会话管理」左侧）。 */
    val MultiSelect: ImageVector = Icons.Filled.Checklist
    /** 主页面 / 库顶栏「回收站」入口。 */
    val Trash: ImageVector = Icons.Filled.Delete
    /** 会话管理「归档」。 */
    val Archive: ImageVector = Icons.Filled.Archive
    /** 会话管理「取消归档」。 */
    val Unarchive: ImageVector = Icons.Filled.Unarchive
}