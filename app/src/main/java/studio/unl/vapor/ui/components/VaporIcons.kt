// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.Image
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CenterFocusWeak
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Handyman
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.SupportAgent
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import studio.unl.vapor.i18n.VaporI18n
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import studio.unl.vapor.ui.theme.VaporColors

/** Vapor 图标渲染：ImageVector + 纯色 tint，替代 Miuix/Material 的 Icon 组合项。默认走功能图标色（浅色强调色 / 深色墨白）。 */
@Composable
fun VaporIcon(
    imageVector: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = VaporColors.IconAccent,
) {
    Image(
        painter = rememberVectorPainter(imageVector),
        contentDescription = contentDescription?.let { VaporI18n.localize(it) },
        modifier = modifier,
        colorFilter = ColorFilter.tint(tint),
    )
}

/**
 * VaporUI icon entry point: 24dp outlined glyphs with rounded joins and caps.
 * 新组件一律从这里或 `Icons.Outlined.*` 取图标，不再使用 Rounded 系。
 */
object VaporIcons {
    val Back: ImageVector = Icons.AutoMirrored.Outlined.ArrowBack
    val ChevronRight: ImageVector = Icons.Outlined.ChevronRight
    /** 下箭头：人格选择器等下拉入口。 */
    val ExpandMore: ImageVector = Icons.Outlined.ExpandMore
    val Close: ImageVector = Icons.Outlined.Close
    val Add: ImageVector = Icons.Outlined.Add
    val Search: ImageVector = Icons.Outlined.Search
    val More: ImageVector = Icons.Outlined.MoreVert
    /** 三条横线：对话页右上角多选项面板的开关图标。 */
    val Menu: ImageVector = Icons.Outlined.Menu
    /** 人格入口（人物轮廓）：对话页右上角多选下拉里的图标按钮。 */
    val Persona: ImageVector = Icons.Outlined.Person
    val Settings: ImageVector = Icons.Outlined.Settings
    /** 会话树入口，排在记忆库按钮左侧。 */
    val Tree: ImageVector = Icons.Outlined.AccountTree
    /** 记忆库入口（书签），排在编排按钮左侧。 */
    val Memory: ImageVector = Icons.Outlined.Bookmarks
    /** 编排页入口（滑杆），排在设置按钮左侧。 */
    val Orchestration: ImageVector = Icons.Outlined.Hub
    val Roadmap: ImageVector = Icons.Outlined.Timeline
    val Check: ImageVector = Icons.Filled.Check
    val Send: ImageVector = Icons.Filled.Send
    val Mic: ImageVector = Icons.Outlined.Mic
    /** 会话标签（吊牌）。 */
    val Tag: ImageVector = Icons.Outlined.LocalOffer
    /** 机器人 / 模型占位图标。 */
    val Bot: ImageVector = Icons.Outlined.SmartToy
    /** 历史会话入口（时钟箭头）。 */
    val History: ImageVector = Icons.Outlined.History
    /** 闪记入口（闪电）：系统小帮手右上角一键收起并闪记当前屏幕。 */
    val Flash: ImageVector = Icons.Outlined.Bolt
    /** 回收站入口（废纸篓）：记忆库列表右上角。 */
    val Trash: ImageVector = Icons.Outlined.Delete
    /** 从回收站恢复（还原纸篓）：回收站条目操作。 */
    val Restore: ImageVector = Icons.Outlined.RestoreFromTrash
    /** 压缩上下文（相向箭头）：上下文用量面板右下角的悬浮压缩按钮。 */
    val Compress: ImageVector = Icons.Outlined.Compress
    /** 开源许可/安全标识（盾牌勾）。 */
    val Shield: ImageVector = Icons.Outlined.VerifiedUser
    /** 信息提示（圆圈 i）。 */
    val Info: ImageVector = Icons.Outlined.Info
    /** 警告提示（三角感叹号）。 */
    val Warning: ImageVector = Icons.Outlined.Warning
}

/**
 * 设置窗口分组标题右侧的幽灵图标，对应 Vapor 设计稿中各分组的 icon 字段。
 */
object VaporGhostIcons {
    val Widgets: ImageVector = Icons.Outlined.Widgets
    val Hub: ImageVector = Icons.Outlined.Hub
    val Assistant: ImageVector = Icons.Outlined.SupportAgent
    val Group: ImageVector = Icons.Outlined.Group
    val Tune: ImageVector = Icons.Outlined.Tune
    val Shield: ImageVector = Icons.Outlined.VerifiedUser
    val Info: ImageVector = Icons.Outlined.Info
    val Search: ImageVector = Icons.Outlined.Search
    val Screen: ImageVector = Icons.Outlined.CenterFocusWeak
    val Sparkle: ImageVector = Icons.Outlined.AutoAwesome
    val Cloud: ImageVector = Icons.Outlined.Cloud
    val Mic: ImageVector = Icons.Outlined.Mic
    val Handyman: ImageVector = Icons.Outlined.Handyman
    val Download: ImageVector = Icons.Outlined.Download
    val FolderOpen: ImageVector = Icons.Outlined.FolderOpen
    val Folder: ImageVector = Icons.Outlined.Folder
    val Warning: ImageVector = Icons.Outlined.Warning
    val History: ImageVector = Icons.Outlined.History
    val Refresh: ImageVector = Icons.Outlined.Refresh
    val Chat: ImageVector = Icons.Outlined.ChatBubbleOutline
    val Code: ImageVector = Icons.Outlined.Code
    val Link: ImageVector = Icons.Outlined.Link
    val Edit: ImageVector = Icons.Outlined.Edit
    val Globe: ImageVector = Icons.Outlined.Language
    val Terminal: ImageVector = Icons.Outlined.Terminal
    val Bolt: ImageVector = Icons.Outlined.Bolt
    val Key: ImageVector = Icons.Outlined.Key
    val Flag: ImageVector = Icons.Outlined.Flag
    val Bot: ImageVector = Icons.Outlined.SmartToy
}
