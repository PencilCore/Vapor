// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import studio.unl.vapor.ui.theme.VaporCorners
import studio.unl.vapor.ui.theme.VaporSize
import studio.unl.vapor.ui.components.VaporBackButton
import studio.unl.vapor.ui.components.VaporIcon
import studio.unl.vapor.ui.components.VaporIconButton
import studio.unl.vapor.ui.components.VaporIcons
import studio.unl.vapor.ui.components.VaporText
import studio.unl.vapor.ui.components.VaporSwitch
import studio.unl.vapor.ui.components.vaporClickable
import studio.unl.vapor.ui.components.vaporPressOverlay
import studio.unl.vapor.ui.components.rememberVaporInteractionSource
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporType

/**
 * 会话首页（主界面）同款视觉语言的一组基础组件：
 * - 玻璃卡片：VaporUI 12dp 圆角（VaporCorners.Soft）+ 半透明表面 + 1dp 细描边，列表内容浮在壁纸渐变上；
 * - 输入条：VaporUI 12dp 圆角 + 玻璃底 + 细描边；
 * - 底部停靠栏：24dp 圆角（VaporCorners.Bottom），其余悬浮控件统一 12dp；
 * - 开关：委托 VaporSwitch，胶囊轨道 + 圆形滑钮，开启时跟随主题强调色。
 * 设置中心与模型服务（服务商配置）页面共用这一套，和主界面保持一致。
 */
/** VaporUI surface alias for glass cards; radius is controlled by VaporCorners. */
val GlassCardShape: Shape = VaporCorners.Soft

/** 玻璃卡片容器：与首页会话卡片一致的 8dp 圆角、底色与描边。 */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = GlassCardShape,
    background: Color = VaporColors.GlassSurfaceSoft,
    borderColor: Color = VaporColors.GlassBorder,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape),
        content = content,
    )
}

/** 首页列表分组标题同款：12sp 半粗标签 + 右侧数量 / 说明。 */
@Composable
fun GlassSectionLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporText(
            text = text,
            modifier = Modifier.weight(1f),
            style = VaporType.Overline.copy(
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.4.sp,
            ),
            color = VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
        if (trailing != null) {
            VaporText(
                text = trailing,
                style = VaporType.Caption.copy(fontSize = 11.sp, lineHeight = 15.sp),
                color = VaporColors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** 玻璃卡片内的行分隔线：左侧缩进，极淡。 */
@Composable
fun GlassDivider(modifier: Modifier = Modifier, startIndent: Dp = 16.dp) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = startIndent, end = 16.dp)
            .height(1.dp)
            .background(VaporColors.Hairline),
    )
}

/** 二级页玻璃顶栏：返回键 + 可选前置（如圆形品牌头像）+ 标题 + 右侧操作，高度对齐首页 56dp 顶栏。 */
@Composable
fun GlassTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = 4.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        VaporBackButton(onClick = onBack)
        if (leading != null) {
            Spacer(Modifier.width(2.dp))
            leading()
            Spacer(Modifier.width(10.dp))
        } else {
            Spacer(Modifier.width(4.dp))
        }
        VaporText(
            text = title,
            modifier = Modifier.weight(1f),
            style = VaporType.BarTitle.copy(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold),
            color = VaporColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            content = actions,
        )
    }
}

/** VaporUI switch alias kept for existing call sites; delegates to [VaporSwitch]. */
@Composable
fun GlassSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabledDescription: String? = null,
) {
    VaporSwitch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        contentDescription = enabledDescription,
    )
}

/** VaporUI glass input: 12dp corners, glass surface, 1dp semantic border that brightens on focus. */
@Composable
fun GlassTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    enabled: Boolean = true,
    singleLine: Boolean = true,
    textStyle: TextStyle = VaporType.BodySmall.copy(fontSize = 15.sp, lineHeight = 22.sp, color = VaporColors.OnSurface),
    visualTransformation: VisualTransformation = VisualTransformation.None,
    error: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = VaporCorners.Soft
    val borderColor = when {
        error -> VaporColors.Error
        !enabled -> VaporColors.ComposerBorder
        focused -> VaporColors.Primary.copy(alpha = 0.55f)
        else -> VaporColors.ComposerBorder
    }
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused },
        enabled = enabled,
        textStyle = textStyle,
        singleLine = singleLine,
        cursorBrush = SolidColor(VaporColors.Primary),
        visualTransformation = visualTransformation,
        decorationBox = { innerTextField ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(
                        if (enabled) VaporColors.ComposerSurface.copy(alpha = 0.92f) else VaporColors.SurfaceContainer,
                        shape,
                    )
                    .border(1.dp, borderColor, shape)
                    .heightIn(min = 52.dp)
                    .padding(start = 16.dp, end = if (trailing != null) 4.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (leading != null) leading()
                Box(modifier = Modifier.weight(1f)) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) {
                        VaporText(text = placeholder, style = textStyle, color = VaporColors.Placeholder, maxLines = 1)
                    }
                    innerTextField()
                }
                if (trailing != null) trailing()
            }
        },
    )
}

/** 玻璃胶囊选项（弹层里的能力标签多选）：选中时主题淡底 + 强调色描边 + 对勾。 */
@Composable
fun GlassOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(if (selected) VaporColors.PrimaryTint else VaporColors.GlassSurfaceSoft)
            .border(1.dp, if (selected) VaporColors.Primary.copy(alpha = 0.42f) else VaporColors.GlassBorder, shape)
            .vaporPressOverlay(interaction)
            .vaporClickable(interaction, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (selected) {
            VaporIcon(
                imageVector = Icons.Outlined.Check,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
                tint = VaporColors.Primary,
            )
        }
        VaporText(
            text = label,
            style = VaporType.Caption.copy(
                fontSize = 13.sp,
                lineHeight = 17.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = if (selected) VaporColors.Primary else VaporColors.OnSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** Dialog button row: secondary outline on the left, primary fill on the right, both 48dp / 12dp corners. */
@Composable
fun GlassDialogButtons(
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    confirmText: String,
    modifier: Modifier = Modifier,
    cancelText: String = "取消",
    confirmEnabled: Boolean = true,
    confirmDanger: Boolean = false,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        GlassDialogButton(
            text = cancelText,
            onClick = onCancel,
            primary = false,
            enabled = true,
            danger = false,
            modifier = Modifier.weight(1f),
        )
        GlassDialogButton(
            text = confirmText,
            onClick = onConfirm,
            primary = true,
            enabled = confirmEnabled,
            danger = confirmDanger,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun GlassDialogButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean,
    enabled: Boolean,
    danger: Boolean,
    modifier: Modifier = Modifier,
) {
    val interaction = rememberVaporInteractionSource()
    val shape = VaporCorners.Soft
    val background = when {
        primary && danger -> VaporColors.Error
        primary -> VaporColors.Primary
        else -> Color.Transparent
    }
    val borderColor = if (primary) Color.Transparent else VaporColors.GlassBorder
    val contentColor = when {
        !enabled -> VaporColors.OnSurface.copy(alpha = 0.34f)
        primary && danger -> VaporColors.OnPrimary
        primary -> VaporColors.OnPrimary
        else -> VaporColors.OnSurface
    }
    Box(
        modifier = modifier
            .height(VaporSize.ButtonHeight)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .then(if (enabled) Modifier.vaporPressOverlay(interaction) else Modifier)
            .vaporClickable(interaction, enabled, onClick),
        contentAlignment = Alignment.Center,
    ) {
        VaporText(
            text = text,
            style = VaporType.BodySmall.copy(fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
            color = contentColor,
            maxLines = 1,
        )
    }
}