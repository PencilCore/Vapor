// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.ui.theme.LocalVaporTextStyle
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporLocaleList
import studio.unl.vapor.ui.theme.VaporSans

/**
 * Vapor 文字：默认读取 Vapor 内容色与正文样式，不依赖 Material/Miuix 主题。
 * 默认按当前界面语言做词典本地化（[localize] = true）；展示用户输入 / 模型输出 / 代码等原始内容时传 false。
 */
@Composable
fun VaporText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalVaporTextStyle.current,
    color: Color = VaporColors.OnSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    softWrap: Boolean = true,
    textAlign: TextAlign? = null,
    /** 文字排版结果回调：需要把按压点换算成字符位置（如按词预选）时使用。 */
    onTextLayout: ((TextLayoutResult) -> Unit)? = null,
    /** 是否按当前界面语言本地化（英文模式下查词典）；原始内容（代码、用户文本）传 false。 */
    localize: Boolean = true,
) {
    val merged = style.copy(
        fontFamily = style.fontFamily ?: VaporSans,
        color = color,
        textAlign = textAlign ?: style.textAlign,
        // 按当前界面语言设置 locale：简体固定 zh-Hans-CN 保证字形与全角标点；繁中 / 日 / 韩 / 西 / 英各用对应 locale，
        // 以便使用正确的断词、字体回退与标点。
        localeList = LocaleList(VaporI18n.localeTag),
    )
    BasicText(
        text = if (localize) VaporI18n.localize(text) else text,
        modifier = modifier,
        style = merged,
        onTextLayout = onTextLayout ?: {},
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
    )
}

/** AnnotatedString 版本，供富文本、样式片段使用。 */
@Composable
fun VaporText(
    text: AnnotatedString,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalVaporTextStyle.current,
    color: Color = VaporColors.OnSurface,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    softWrap: Boolean = true,
    textAlign: TextAlign? = null,
) {
    val merged = style.copy(
        fontFamily = style.fontFamily ?: VaporSans,
        color = color,
        textAlign = textAlign ?: style.textAlign,
    )
    BasicText(
        text = text,
        modifier = modifier,
        style = merged,
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
    )
}
