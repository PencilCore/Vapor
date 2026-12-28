// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusRequesterModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.freeFocus
import androidx.compose.ui.focus.requestFocus
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.PlatformTextInputModifierNode
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.establishTextInputSession
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import com.pencilcore.vapor.android.display.VirtualImeCommand
import com.pencilcore.vapor.android.display.coalesceImeCommands
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import studio.unl.vapor.i18n.VaporI18n

/**
 * 虚拟屏接管界面的输入法桥接（重构后的输入逻辑）。
 *
 * 旧做法是接管界面底部展开一条本地「输入栏」：用 BasicTextField 镜像远端输入框的整段文字，每次文字变化再做
 * 字符级 diff 同步——输入法组合态（拼音）会被逐字写进远端，中文候选上屏 / 退格经常和同步打架，点输入框也
 * 不一定能马上弹出键盘。现在改成直接桥接系统输入法：
 * - 接管界面根容器挂一个 Compose 文本输入节点（[Modifier.virtualImeInput]，参考常见终端输入栏的做法）：
 *   不用隐藏 EditText，而是走系统的文本输入会话（establishTextInputSession + startInputMethod）获得焦点并
 *   建立 InputConnection；输入法看到的就是一个普通文本输入框，键盘由系统输入法直接弹出；
 * - 接管中点击虚拟屏里的输入框（宿主抓到落点所在的输入框后发出 userInputCaptures）→ 聚焦该节点拉起系统
 *   输入法；右侧「输入」按钮同样直接开关输入法（不再展开底部输入栏）；
 * - 自定义 InputConnection 把输入法真正提交的内容翻译成远端指令：commitText → 追加文字，
 *   deleteSurroundingText → 在光标处退格 / 向后删，发送键 / 回车 → ENTER；组合态（setComposingText）只留在
 *   本地连接的可编辑缓冲里，候选上屏后才把最终文字写进虚拟屏，组合态里的退格不会误删远端文字；
 * - 指令进串行队列，短时间排队的连续提交 / 连续退格合并后再注入，不互相超车；
 * - 点到虚拟屏里输入框以外的区域（宿主发出 userNonInputTaps）→ 自动收起输入法。
 */
@Stable
internal class VirtualImeInput(
    private val sessionId: String,
    private val manager: VirtualDisplayManager,
    private val onError: (String) -> Unit,
) {
    /** 输入法是否处于「已拉起」状态：由 [show] 置真，[hide] / 系统收起键盘 / 输入节点失焦后复位。 */
    var active by mutableStateOf(false)
        private set

    /** 已挂载的 Compose 文本输入节点：显隐键盘都向它发请求。 */
    internal var node: VirtualImeInputNode? = null

    /** 当前输入会话对应的输入框标识：键盘开着又点中另一个输入框时据此重启输入会话，不把上个框的上下文带过去。 */
    private var boundFieldKey: String? = null
    private val queue = Channel<VirtualImeCommand>(Channel.UNLIMITED)

    /**
     * 直接拉起系统输入法：聚焦文本输入节点，由系统输入法连接该节点并弹出键盘。
     * [fieldKey] 为宿主抓到的输入框标识：点中另一个输入框时清空本地组合态缓冲并重启输入会话。
     */
    fun show(fieldKey: String? = null) {
        val n = node ?: return
        val switchedField = active && fieldKey != null && fieldKey != boundFieldKey
        if (fieldKey != null) boundFieldKey = fieldKey
        active = true
        n.requestKeyboard(
            if (switchedField) VirtualImeKeyboardRequest.RestartAndShow else VirtualImeKeyboardRequest.Show,
        )
    }

    /** 收起系统输入法并结束输入会话（退出接管 / 交回 Agent / 点空白 / 再点一次「输入」按钮）。 */
    fun hide() {
        active = false
        boundFieldKey = null
        val n = node ?: return
        n.requestKeyboard(VirtualImeKeyboardRequest.Hide)
        n.releaseFocus()
    }

    /** 系统把键盘收起来了（返回键 / 输入法自己收起）：只同步状态，下次点输入框还能直接再拉起。 */
    fun onImeHiddenByWindow() {
        if (!active) return
        active = false
        boundFieldKey = null
    }

    /** 输入节点失去焦点（例如其它输入控件抢走了焦点）：输入态结束。 */
    fun onFocusLost() {
        if (!active) return
        active = false
        boundFieldKey = null
    }

    // ---------- InputConnection 回调（主线程）：翻译成远端指令进队列 ----------

    fun commitText(text: String) {
        if (text.isNotEmpty()) queue.trySend(VirtualImeCommand.Insert(text))
    }

    fun delete(before: Int, after: Int = 0) {
        val b = before.coerceAtLeast(0)
        val a = after.coerceAtLeast(0)
        if (b > 0 || a > 0) queue.trySend(VirtualImeCommand.Delete(b, a))
    }

    fun sendKey(keyCode: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_DEL -> delete(1)
            KeyEvent.KEYCODE_FORWARD_DEL -> delete(0, 1)
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> editorAction()
        }
    }

    fun editorAction() {
        queue.trySend(VirtualImeCommand.Key(KeyEvent.KEYCODE_ENTER))
    }

    /** 串行消费输入法指令：先把当前排队的指令合并（连续提交拼成一段、连续退格累加计数），再按顺序注入虚拟屏。 */
    suspend fun run() {
        while (true) {
            val pending = ArrayList<VirtualImeCommand>()
            pending.add(queue.receive())
            while (true) pending.add(queue.tryReceive().getOrNull() ?: break)
            for (cmd in coalesceImeCommands(pending)) execute(cmd)
        }
    }

    private suspend fun execute(cmd: VirtualImeCommand) {
        when (cmd) {
            is VirtualImeCommand.Insert -> {
                val ok = runCatching { manager.text(sessionId, cmd.text, byUser = true) }.getOrDefault(false)
                if (!ok) onError("无法向虚拟屏输入这段文字")
            }
            is VirtualImeCommand.Delete -> {
                if (!deleteChars(cmd.before, forward = false) || !deleteChars(cmd.after, forward = true)) {
                    onError("无法删除虚拟屏里的文字")
                }
            }
            is VirtualImeCommand.Key -> {
                // 回车等按键：转发给虚拟屏应用自己响应（发送 / 搜索 / 换行），失败不弹提示免得连按刷屏。
                runCatching { manager.key(sessionId, cmd.keyCode, byUser = true) }
            }
        }
    }

    /** 在光标处删 [count] 个字符；单次注入最多 300 个，多的分批。 */
    private suspend fun deleteChars(count: Int, forward: Boolean): Boolean {
        var left = count.coerceAtLeast(0)
        while (left > 0) {
            val n = left.coerceAtMost(MAX_DELETE_PER_CALL)
            val ok = runCatching {
                manager.deleteAtCursor(sessionId, n, forward = forward, byUser = true)
            }.getOrDefault(false)
            if (!ok) return false
            left -= n
        }
        return true
    }

    private companion object {
        const val MAX_DELETE_PER_CALL = 300
    }
}

@Composable
internal fun rememberVirtualImeInput(sessionId: String, manager: VirtualDisplayManager): VirtualImeInput {
    val context = LocalContext.current
    val input = remember(sessionId, manager) {
        VirtualImeInput(sessionId, manager) { message ->
            Toast.makeText(context.applicationContext, VaporI18n.localize(message), Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(input) { input.run() }
    DisposableEffect(input) {
        onDispose { input.hide() }
    }
    return input
}

/**
 * 让所在容器成为接管界面的输入目标：获得焦点后直接和系统输入法建立文本输入会话（PlatformTextInputModifierNode），
 * 不借助任何隐藏输入框；输入法把容器当成一个普通文本输入框，键盘由系统输入法自己弹出。
 */
internal fun Modifier.virtualImeInput(input: VirtualImeInput): Modifier =
    this then VirtualImeInputElement(input) then Modifier.focusTarget()

private data class VirtualImeInputElement(
    val input: VirtualImeInput,
) : ModifierNodeElement<VirtualImeInputNode>() {
    override fun create() = VirtualImeInputNode(input)

    override fun update(node: VirtualImeInputNode) {
        node.update(input)
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "virtualImeInput"
    }
}

internal enum class VirtualImeKeyboardRequest { Show, RestartAndShow, Hide }

internal class VirtualImeInputNode(
    private var input: VirtualImeInput,
) : Modifier.Node(),
    PlatformTextInputModifierNode,
    FocusRequesterModifierNode,
    FocusEventModifierNode {

    private var session: Job? = null
    private var connection: VirtualImeInputConnection? = null
    private var focused = false
    private var lastView: View? = null

    /** 只保留最近一次显隐请求；会话还没建立时留待建立后执行。 */
    private val keyboardRequests = Channel<VirtualImeKeyboardRequest>(Channel.CONFLATED)

    fun update(next: VirtualImeInput) {
        if (input === next) return
        if (input.node === this) input.node = null
        input = next
        if (isAttached) input.node = this
    }

    override fun onAttach() {
        input.node = this
    }

    override fun onDetach() {
        if (input.node === this) input.node = null
        session?.cancel()
        session = null
        connection = null
        lastView = null
    }

    fun requestKeyboard(request: VirtualImeKeyboardRequest) {
        keyboardRequests.trySend(request)
        if (request == VirtualImeKeyboardRequest.Hide) {
            lastView?.let { v ->
                v.context.getSystemService(InputMethodManager::class.java)
                    .hideSoftInputFromWindow(v.windowToken, 0)
            }
            return
        }
        if (!focused) {
            requestFocus()
        } else if (session == null) {
            // 仍持有焦点但会话已经结束：直接重开会话，避免重复 requestFocus 不触发焦点事件。
            session = startSession()
        }
    }

    /** 释放 Compose 焦点：触发 onFocusEvent(false)，结束当前文本输入会话。 */
    fun releaseFocus() {
        if (focused) freeFocus()
    }

    override fun onFocusEvent(focusState: FocusState) {
        focused = focusState.isFocused
        if (focusState.isFocused == (session != null)) return
        session?.cancel()
        if (focusState.isFocused) {
            session = startSession()
        } else {
            session = null
            connection = null
            lastView = null
            input.onFocusLost()
        }
    }

    private fun startSession(): Job = coroutineScope.launch {
        establishTextInputSession {
            val hostView = view
            lastView = hostView
            val imm = hostView.context.getSystemService(InputMethodManager::class.java)
            launch {
                for (request in keyboardRequests) {
                    when (request) {
                        VirtualImeKeyboardRequest.Show -> imm.showSoftInput(hostView, 0)
                        VirtualImeKeyboardRequest.RestartAndShow -> {
                            connection?.resetComposing()
                            imm.restartInput(hostView)
                            imm.showSoftInput(hostView, 0)
                        }
                        VirtualImeKeyboardRequest.Hide -> imm.hideSoftInputFromWindow(hostView.windowToken, 0)
                    }
                }
            }
            startInputMethod(object : PlatformTextInputMethodRequest {
                override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
                    configureEditorInfo(outAttributes)
                    return VirtualImeInputConnection(hostView, input).also { connection = it }
                }
            })
        }
    }
}

/**
 * 普通文本类型而不是密码类型，避免输入法切到英文；关闭全屏 / 抽取编辑页，发送键表现为「发送」并走 editorAction。
 */
private fun configureEditorInfo(outAttributes: EditorInfo) {
    outAttributes.inputType = InputType.TYPE_CLASS_TEXT
    outAttributes.imeOptions = EditorInfo.IME_ACTION_SEND or
        EditorInfo.IME_FLAG_NO_EXTRACT_UI or
        EditorInfo.IME_FLAG_NO_FULLSCREEN
    outAttributes.initialSelStart = 0
    outAttributes.initialSelEnd = 0
}

/**
 * 自定义 InputConnection：本地只承载输入法的组合态缓冲（拼音 / 候选），上屏后立刻发送并清空；
 * 缓冲为空时的退格 / 向后删 / 回车按对应按键转发给虚拟屏。
 */
private class VirtualImeInputConnection(
    view: View,
    private val input: VirtualImeInput,
) : BaseInputConnection(view, true) {

    /** 清空本地组合态缓冲（切换输入框 / 收起键盘时调用）。 */
    fun resetComposing() {
        editable?.clear()
    }

    /** 本地是否还有未上屏的组合文字：有的话退格删的是组合文字，不能转发给虚拟屏。 */
    private fun hasComposingBuffer(): Boolean = !editable.isNullOrEmpty()

    /** 组合态里还有未上屏文字时，先把它们上屏（回车 / 发送键先提交再执行动作）。 */
    private fun commitComposing() {
        val pending = editable?.toString().orEmpty()
        editable?.clear()
        if (pending.isNotEmpty()) input.commitText(pending)
    }

    override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
        editable?.clear()
        text?.toString()?.takeIf { it.isNotEmpty() }?.let { input.commitText(it) }
        return true
    }

    override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean {
        super.setComposingText(text, newCursorPosition)
        return true
    }

    override fun finishComposingText(): Boolean {
        commitComposing()
        return true
    }

    override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
        if (hasComposingBuffer()) return super.deleteSurroundingText(beforeLength, afterLength)
        if (beforeLength > 0 || afterLength > 0) input.delete(beforeLength, afterLength)
        return true
    }

    override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
        deleteSurroundingText(beforeLength, afterLength)

    override fun sendKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return false
        val isBackspace = event.keyCode == KeyEvent.KEYCODE_DEL
        val isForwardDelete = event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL
        if ((isBackspace || isForwardDelete) && hasComposingBuffer()) {
            // 组合态里按退格只删本地拼音缓冲，不动虚拟屏里的文字。
            if (event.action == KeyEvent.ACTION_DOWN) {
                val buf = editable ?: return true
                if (buf.isNotEmpty()) {
                    if (isBackspace) buf.delete(buf.length - 1, buf.length) else buf.delete(0, 1)
                }
            }
            return true
        }
        if (isBackspace || isForwardDelete) {
            if (event.action == KeyEvent.ACTION_DOWN) input.sendKey(event.keyCode)
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                commitComposing()
                input.editorAction()
            }
            return true
        }
        // 其它按键（硬件键盘字母等）暂不转发；输入法正常走 commitText / deleteSurroundingText。
        return true
    }

    override fun performEditorAction(actionCode: Int): Boolean {
        // 输入法的发送 / 搜索 / 完成键：先把未上屏的组合文字提交，再统一转成回车交给虚拟屏应用响应。
        commitComposing()
        input.editorAction()
        return true
    }

    // 不让输入法依据空缓冲推断句首而自动大写。
    override fun getCursorCapsMode(reqModes: Int): Int = 0
}