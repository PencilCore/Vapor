// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BrokenImage
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HighlightAlt
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.VolumeOff
import androidx.compose.material.icons.outlined.VolumeUp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Custom glyph frame: 24-unit viewport with rounded endpoints, built for these two actions. */
private inline fun chatGlyph(name: String, block: ImageVector.Builder.() -> Unit): ImageVector =
    ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(block).build()

/** Chat outline glyphs shared with the VaporUI outlined set; strokes use rounded caps and joins. */
internal object ChatGlyphs {
    val Copy: ImageVector = Icons.Outlined.ContentCopy
    val Copied: ImageVector = Icons.Filled.Check
    val FullCopy: ImageVector = Icons.Outlined.Article
    val Share: ImageVector = Icons.Outlined.Share

    /**
     * 重试：一笔 290° 的圆环 + 实心箭头，缺口留在正上方偏右。
     * 比双箭头的 Refresh 更干净，缩到 16dp 也不会糊成一团。
     */
    val Retry: ImageVector = chatGlyph("Retry") {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = {
                moveTo(15.67f, 6.76f)
                arcTo(6.4f, 6.4f, 0f, true, true, 8.33f, 6.76f)
            },
        )
        path(fill = SolidColor(Color.Black)) {
            moveTo(10.95f, 4.92f)
            lineTo(9.54f, 8.48f)
            lineTo(7.12f, 5.04f)
            close()
        }
    }

    val Edit: ImageVector = Icons.Outlined.Edit
    val Delete: ImageVector = Icons.Outlined.DeleteOutline
    /** 开启分支（新会话）：从这条消息复制出带上下文的新会话。 */
    val Branch: ImageVector = Icons.Outlined.AccountTree
    /** 用这条消息开新对话：把这条消息带进新建页输入框（不复制此前上下文）。 */
    val NewChatFromMessage: ImageVector = Icons.Outlined.OpenInNew
    /** 选择文字（部分选中）：用户气泡长按菜单里的入口，进入系统文本选择后拖手柄选片段。 */
    val SelectText: ImageVector = Icons.Outlined.HighlightAlt

    /**
     * 继续（续写）：两枚递进的前进折角 + 收尾圆点，第二枚半透明做层次。
     * 比播放三角更贴合「接着往下写」，在实底主按钮和描边次按钮上轮廓都够醒目。
     */
    val Continue: ImageVector = chatGlyph("Continue") {
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = {
                moveTo(4.8f, 6.4f)
                lineTo(10.4f, 12f)
                lineTo(4.8f, 17.6f)
            },
        )
        path(
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeAlpha = 0.55f,
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
            pathBuilder = {
                moveTo(11.6f, 6.4f)
                lineTo(17.2f, 12f)
                lineTo(11.6f, 17.6f)
            },
        )
        path(fill = SolidColor(Color.Black)) {
            moveTo(19f, 12f)
            arcToRelative(1.4f, 1.4f, 0f, true, true, 2.8f, 0f)
            arcToRelative(1.4f, 1.4f, 0f, true, true, -2.8f, 0f)
            close()
        }
    }
    val Error: ImageVector = Icons.Outlined.ErrorOutline
    val Warning: ImageVector = Icons.Outlined.WarningAmber
    val Stopped: ImageVector = Icons.Outlined.StopCircle
    val Info: ImageVector = Icons.Outlined.Info
    val ArrowDown: ImageVector = Icons.Outlined.KeyboardArrowDown
    val ArrowUp: ImageVector = Icons.Outlined.KeyboardArrowUp
    val Attach: ImageVector = Icons.Outlined.AttachFile
    val Image: ImageVector = Icons.Outlined.Image
    val File: ImageVector = Icons.Outlined.Description
    val BrokenImage: ImageVector = Icons.Outlined.BrokenImage
    val Close: ImageVector = Icons.Outlined.Close
    val Speak: ImageVector = Icons.Outlined.VolumeUp
    val StopSpeaking: ImageVector = Icons.Outlined.VolumeOff
}