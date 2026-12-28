// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import studio.unl.vapor.ui.theme.VaporMotion

/**
 * 页面切换转场：滑入滑出叠加交叉淡化。
 *
 * 新页从 1/12 屏宽外轻推到位并淡入，旧页同时向反方向轻推 1/12 并淡出。
 */
fun vaporPageTransition(forward: Boolean): ContentTransform {
    val enterOffset: (Int) -> Int = { width -> if (forward) width / 12 else -width / 12 }
    val exitOffset: (Int) -> Int = { width -> if (forward) -width / 12 else width / 12 }
    return (slideInHorizontally(
        animationSpec = tween(VaporMotion.DurationPageSlide, easing = VaporMotion.EmphDecelerate),
        initialOffsetX = enterOffset,
    ) + fadeIn(tween(VaporMotion.DurationPageFade, easing = VaporMotion.Decelerate))) togetherWith
        (slideOutHorizontally(
            animationSpec = tween(VaporMotion.DurationPageSlide, easing = VaporMotion.EmphDecelerate),
            targetOffsetX = exitOffset,
        ) + fadeOut(tween(VaporMotion.DurationPageFade, easing = VaporMotion.Decelerate)))
}

/** 页面容器：按状态切换页面并套用 [vaporPageTransition]，不加任何额外垫层。 */
@Composable
fun <S> VaporPageHost(
    targetState: S,
    label: String,
    modifier: Modifier = Modifier,
    forward: (initial: S, target: S) -> Boolean,
    content: @Composable AnimatedContentScope.(S) -> Unit,
) {
    // 每个页面独立保存 rememberSaveable 状态（列表滑动位置等）：离开页面时保存、回到该页时恢复，
    // 这样设置页进子页再返回、退出设置页再进来都不会回到列表顶部。
    val stateHolder = rememberSaveableStateHolder()
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = { vaporPageTransition(forward = forward(initialState, targetState)) },
        label = label,
    ) { state ->
        stateHolder.SaveableStateProvider(state.toString()) {
            content(state)
        }
    }
}

/**
 * 页签内容切换转场：短促交叉淡化叠加轻微横移（1/24 屏宽），比整页转场更轻快。
 * 新内容沿切换方向轻推到位并淡入，旧内容向反方向轻移并更快淡出。
 */
fun vaporTabTransition(forward: Boolean): ContentTransform {
    val enterOffset: (Int) -> Int = { width -> if (forward) width / 24 else -width / 24 }
    val exitOffset: (Int) -> Int = { width -> if (forward) -width / 24 else width / 24 }
    return (fadeIn(tween(VaporMotion.DurationTabFade, easing = VaporMotion.Standard)) +
        slideInHorizontally(
            animationSpec = tween(VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
            initialOffsetX = enterOffset,
        )) togetherWith
        (fadeOut(tween(VaporMotion.DurationTabFadeOut, easing = VaporMotion.Standard)) +
            slideOutHorizontally(
                animationSpec = tween(VaporMotion.DurationTabSlide, easing = VaporMotion.Standard),
                targetOffsetX = exitOffset,
            ))
}

/** 页签容器：按选中的页签切换内容并套用 [vaporTabTransition]。 */
@Composable
fun <S> VaporTabHost(
    targetState: S,
    label: String,
    modifier: Modifier = Modifier,
    forward: (initial: S, target: S) -> Boolean,
    content: @Composable AnimatedContentScope.(S) -> Unit,
) {
    AnimatedContent(
        targetState = targetState,
        modifier = modifier,
        transitionSpec = { vaporTabTransition(forward = forward(initialState, targetState)) },
        label = label,
        content = content,
    )
}