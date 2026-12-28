// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 三页横向翻页的停靠位置（同时也是翻页进度）：虚拟屏页(0) ⇄ 对话页(1) ⇄ 工作台页(2)。
 * 对话页居中：向右滑出的是只有虚拟屏槽位的虚拟屏页，向左滑出的是工作台页。
 * 会话列表「主界面」不在翻页里：它是对话页上一层，点对话页顶栏左上角返回。
 */
object VaporPage {
    const val VIRTUAL = 0
    const val CHAT = 1
    const val WORKSPACE = 2
}

/**
 * 松手吸附用的弹簧：无回弹的临界阻尼，但会带着手指甩出的速度继续滑完剩余行程再自然收住。
 * 带入的初速度已经过 [workspaceSettleVelocity] 限幅，不会冲过整页边界再弹回来。
 */
private val SettleSpring = spring<Float>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = WorkspaceSettleStiffness,
    visibilityThreshold = 0.0004f,
)

/**
 * 三页横向翻页状态：虚拟屏页(0) ⇄ 对话页(1) ⇄ 工作台页(2)，默认停在对话页。
 * [progress] 就是页面位置：0 = 停虚拟屏页，1 = 停对话页，2 = 停工作台页。
 * 拖拽时手势直接写进度，松手按速度与位置吸附；两头边界允许轻度橡皮筋越界，松手弹回。
 */
@Stable
class VaporPagerState(
    initialPage: Int = VaporPage.CHAT,
    /** 允许停靠的最左页：低版本 Android 不支持虚拟屏时传 [VaporPage.CHAT]，翻页区间收窄为 对话页 ⇄ 工作台页。 */
    minPage: Int = VaporPage.VIRTUAL,
) {
    /** 最左可停靠页（0 = 虚拟屏页，1 = 对话页）。 */
    internal val lowestPage: Int = minPage.coerceIn(VaporPage.VIRTUAL, VaporPage.CHAT)
    private val startPage = initialPage.coerceIn(lowestPage, VaporPage.WORKSPACE)

    internal val progress = mutableFloatStateOf(startPage.toFloat())
    internal var dragging by mutableStateOf(false)

    /** 当前停靠的页面（吸附目标）；拖拽途中保持上一次的停靠页。 */
    var settledPage by mutableIntStateOf(startPage)
        internal set

    /** 工作台面板或虚拟屏槽位正全屏展开：此时横向翻页与「返回」都交给展开层自己处理。 */
    internal var fullscreenOpen by mutableStateOf(false)
    internal var settleJob: Job? = null
    internal var scope: CoroutineScope? = null

    fun openVirtual() = settleTo(VaporPage.VIRTUAL)

    fun openChat() = settleTo(VaporPage.CHAT)

    fun openWorkspace() = settleTo(VaporPage.WORKSPACE)

    /** 立刻停在对话页（不做翻页动画）：从主界面点进对话时用，翻页层从右侧滑入时直接就是对话页。 */
    fun jumpToChat() {
        cancelSettle()
        fullscreenOpen = false
        settledPage = VaporPage.CHAT
        progress.floatValue = VaporPage.CHAT.toFloat()
    }

    /** 平滑翻到指定页；停到非工作台页时清掉工作台的全屏展开标记（虚拟屏页的展开状态由该页自己跟着 active 收起）。 */
    fun settleTo(page: Int) {
        val target = page.coerceIn(lowestPage, VaporPage.WORKSPACE)
        if (target != VaporPage.WORKSPACE) fullscreenOpen = false
        if (settledPage == target && abs(progress.floatValue - target) <= 0.001f) return
        settledPage = target
        cancelSettle()
        animateProgressTo(target.toFloat())
    }

    internal fun cancelSettle() {
        settleJob?.cancel()
        settleJob = null
    }

    /**
     * 吸附到 [target]。[initialVelocity] 为 progress/秒（正 = 朝下一页），由松手时的手指速度换算而来。
     * 用弹簧而不是定长补间：甩得越猛，后半程越快，并沿原速度自然减速停住；途中再按住可随时取消续拖。
     */
    internal fun animateProgressTo(target: Float, initialVelocity: Float = 0f) {
        val s = scope ?: run {
            progress.floatValue = target
            return
        }
        settleJob?.cancel()
        val from = progress.floatValue
        if (abs(target - from) <= 0.0005f) {
            progress.floatValue = target
            return
        }
        val velocity = workspaceSettleVelocity(from, target, initialVelocity)
        settleJob = s.launch {
            animate(
                initialValue = from,
                targetValue = target,
                initialVelocity = velocity,
                animationSpec = SettleSpring,
            ) { value, _ -> progress.floatValue = value }
            progress.floatValue = target
        }
    }
}

/**
 * 挂在根容器上的三页横向翻页手势（虚拟屏页 ⇄ 对话页 ⇄ 工作台页）：
 * - 停在虚拟屏页(0)只接「向左滑」，停在工作台页(2)只接「向右滑」，停在对话页(1)两个方向都能翻；
 * - 翻页 / 回弹动画途中按住会立刻停住动画，接着拖从当前进度无缝续拖；只是点一下或竖直滑动则松手后继续归位；
 * - 两头边界都有橡皮筋阻尼，松手按甩动速度 + 当前进度用弹簧吸附（反方向回甩不会跨页乱跳）；
 * - 翻页全程不触发触感反馈；
 * - 纵向拖动与子组件已消费的事件一律放行，不干扰列表滚动、卡片点击、虚拟屏触控与输入框选字。
 */
fun Modifier.vaporPagerSwipe(state: VaporPagerState): Modifier = this.pointerInput(state) {
    val touchSlop = viewConfiguration.touchSlop
    val flingThreshold = 400.dp.toPx() // 400dp/s：轻甩干净利落，又不至于把慢拖误判成翻页
    val maxOverdrag = 20.dp.toPx()
    val minPage = state.lowestPage.toFloat()
    val maxPage = VaporPage.WORKSPACE.toFloat()

    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val startX = down.position.x
        val startY = down.position.y
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        var active = false
        var released = false
        var upChange: PointerInputChange? = null
        // 激活瞬间「已翻过的宽度 + 手指位移」的基准，保证接管后第一帧不跳。
        var baseShown = 0f
        // 按住正在归位的页面：先立刻停住动画，避免「手指按着页还在自己滑」；没真正拖动就松手时再续上归位。
        var interruptedSettle = state.settleJob?.isActive == true
        if (interruptedSettle) state.cancelSettle()

        try {
            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                if (!change.pressed) {
                    released = true
                    upChange = change
                    break
                }
                if (change.isConsumed && !active) break // 子组件已接管（虚拟屏画布、输入框选字等）
                val dx = change.position.x - startX
                val dy = change.position.y - startY
                if (!active) {
                    if (abs(dx) < touchSlop && abs(dy) < touchSlop) continue
                    if (abs(dx) <= abs(dy) || abs(dx) < touchSlop) break
                    if (state.fullscreenOpen) break // 面板 / 虚拟屏全屏展开时交给展开层自己的返回手势
                    val current = state.progress.floatValue
                    // 两头的稳态各只接一个方向：虚拟屏页只接向左，工作台页只接向右；
                    // 停在两页中间（吸附动画途中 / 橡皮筋回弹途中）时两个方向都能重新按住接着拖。
                    val blocked = when {
                        current <= minPage + 0.001f -> dx >= 0f
                        current >= maxPage - 0.001f -> dx <= 0f
                        else -> false
                    }
                    if (blocked) break
                    state.cancelSettle()
                    active = true
                    state.dragging = true
                    interruptedSettle = false
                    baseShown = current * size.width.coerceAtLeast(1) + dx
                }
                val width = size.width.coerceAtLeast(1).toFloat()
                val raw = baseShown - dx
                val shown = when {
                    // 拉过最左可停靠页一侧（正常运行是虚拟屏页，低版本是对话页）：阻尼越界
                    raw < minPage * width -> minPage * width - workspaceRubberBand(minPage * width - raw, maxOverdrag)
                    raw > maxPage * width -> maxPage * width + workspaceRubberBand(raw - maxPage * width, maxOverdrag) // 拉过工作台页一侧
                    else -> raw
                }
                state.progress.floatValue = shown / width
                change.consume()
            }
        } finally {
            if (active) {
                state.dragging = false
                upChange?.consume()
                val width = size.width.coerceAtLeast(1).toFloat()
                val p = state.progress.floatValue
                val vx = if (released) tracker.calculateVelocity().x else 0f
                val targetPage = if (!released) {
                    state.settledPage
                } else {
                    vaporPagerTarget(p, vx, flingThreshold, state.lowestPage)
                }
                state.settledPage = targetPage
                if (targetPage != VaporPage.WORKSPACE) state.fullscreenOpen = false
                state.animateProgressTo(
                    target = targetPage.toFloat(),
                    // 手指左滑（vx<0）→ 进度增大，所以取负号；单位换成「屏/秒」。
                    initialVelocity = -vx / width,
                )
            } else if (interruptedSettle) {
                // 只是按住 / 竖直滑动打断了归位动画，没有横向拖动：从当前进度继续回到原来该停的那页。
                state.animateProgressTo(state.settledPage.toFloat())
            }
        }
    }
}