// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.pencilcore.vapor.android.OverlayOcclusion
import com.pencilcore.vapor.android.VaporAccessibilityService
import studio.unl.vapor.ChatViewModel
import studio.unl.vapor.MainActivity
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.memory.FlashBank
import studio.unl.vapor.overlay.OverlayLifecycleOwner
import studio.unl.vapor.overlay.VaporAccessibilityServiceOverlayBridge

/**
 * 系统小帮手的无障碍悬浮窗宿主。
 *
 * 小帮手不再用透明 Activity 盖在别的应用上，而是和悬浮球 / 悬浮胶囊一样挂成 TYPE_ACCESSIBILITY_OVERLAY 无障碍悬浮窗：
 * - 读屏（applicationOnly）自动跳过 Vapor 自己的无障碍浮层窗口，照样读到浮层下面实时的应用界面（不是唤起那一刻的快照）；
 * - 截屏由无障碍服务按底层窗口画面把整屏补齐（见 VaporAccessibilityService.patchOwnOverlayAreas），
 *   给模型 / 闪记 / 识屏看到的仍是浮层背后的原屏幕，浮层不用藏、不闪；
 * - Agent 注入主屏手势期间整窗 FLAG_NOT_TOUCHABLE（同悬浮球），点击 / 滑动直接穿透到底层应用，不会被小帮手的空白关闭层截走；
 * - 不注册 OverlayOcclusion：读屏 / 截屏 / 闪记 / 识屏都不再把浮层临时隐藏。
 *
 * 无障碍服务未连接时 [show] 返回 false，由 [SystemHelperActivity] 退回原来的透明 Activity 浮层。
 * 所有方法都必须在主线程调用。
 */
internal object SystemHelperOverlay {
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hostView: ComposeView? = null
    private var hostOwner: OverlayLifecycleOwner? = null
    private var hostParams: WindowManager.LayoutParams? = null
    private var hostVm: ChatViewModel? = null
    private var hostApp: VaporApplication? = null
    private var injectionShieldActive = false
    /** 为 ActivityResult 拉起选择器 / 相机 / 权限弹窗期间宿主浮窗临时隐身（见 [setHostSuspended]）。 */
    private var hostSuspended = false

    private val injectionShieldListener: (Boolean) -> Unit = { active -> setInjectionShield(active) }

    private val detachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) {
            // 无障碍服务断开时系统统一移除了悬浮窗（或系统把窗口移走）：把宿主状态清干净，下次唤起重新挂。
            if (hostView === v) releaseHost(hostVm)
        }
    }

    /** 当前是否有小帮手无障碍浮层在显示。 */
    val isShowing: Boolean get() = hostView?.isAttachedToWindow == true

    /**
     * 把小帮手挂成无障碍悬浮窗。返回 true 表示已接管显示（调用方直接收尾，不要再用 Activity 界面）；
     * 无障碍服务未连接 / 挂窗失败返回 false（调用方退回透明 Activity）。
     */
    fun show(context: Context, vm: ChatViewModel, autoListen: Boolean, keyboardHint: Boolean): Boolean {
        if (isShowing) return true
        // 之前挂过但窗口已经不在（比如系统移走了窗口还没回调 detach）：先把残留宿主清掉再重新挂。
        if (hostView != null) releaseHost(hostVm)
        val app = context.applicationContext
        // 挂窗 / 首帧合成前先把识别引擎预热起来，别等 Composer 组合完、开录时才现加载模型。
        if (autoListen && !keyboardHint) runCatching { vm.voice.prewarmAsr(vm.settings.voice) }
        val owner = OverlayLifecycleOwner()
        // 浮窗宿主没有 Activity：给 Compose 树补一个 ActivityResultRegistryOwner，
        // Composer 里相册 / 文件 / 拍照 / 麦克风权限四个 rememberLauncherForActivityResult 才不会在首帧合成时崩。
        val resultRegistry = OverlayActivityResultRegistry(app) { suspended -> setHostSuspended(suspended) }
        val resultOwner = OverlayActivityResultOwner(resultRegistry)
        // Compose 的 Dialog / Popup 会向 LocalContext 的 WindowManager 新开弹层窗口：没有 Activity 时统一转成无障碍浮层窗口
        // （见 OverlayRoutedContext），小帮手里的模型面板、审批弹窗、长按菜单等在悬浮窗宿主下照常弹出。
        val view = ComposeView(OverlayRoutedContext(app)).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeOnBackPressedDispatcherOwner(owner)
            // 悬浮窗要自己接返回键（没有 Activity 的 onBackPressed）：走同一套 BackHandler 逻辑（先收会话浮窗 / 识屏结果，再收小帮手）。
            isFocusable = true
            isFocusableInTouchMode = true
            setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP) owner.onBackPressedDispatcher.onBackPressed()
                    true
                } else {
                    false
                }
            }
            addOnAttachStateChangeListener(detachListener)
            setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides resultOwner) {
                    SystemHelperContent(
                        vm = vm,
                        autoListen = autoListen,
                        keyboardHint = keyboardHint,
                        onOpenVapor = { handoffToMain(app) },
                        onFlashMemory = { dismiss(flashAfterClose = true) },
                        onClose = { dismiss() },
                    )
                }
            }
        }
        owner.attach()
        val params = buildWindowParams()
        val added = VaporAccessibilityServiceOverlayBridge.add(view, params)
        if (!added) {
            runCatching { view.removeOnAttachStateChangeListener(detachListener) }
            runCatching { view.disposeComposition() }
            runCatching { owner.dispose() }
            return false
        }
        hostView = view
        hostOwner = owner
        hostParams = params
        hostVm = vm
        hostApp = app as? VaporApplication
        hostApp?.onSystemHelperOverlayVisibilityChanged(true)
        injectionShieldActive = false
        hostSuspended = false
        VaporAccessibilityService.addInjectionShieldListener(injectionShieldListener)
        return true
    }

    /** 收起小帮手浮层（只关窗口，不结束会话——正在跑的这一轮留在共用 ViewModel 里继续）。 */
    fun dismiss(flashAfterClose: Boolean = false) {
        if (hostView == null) return
        releaseHost(hostVm)
        if (flashAfterClose) {
            // 「闪记」：浮层窗口已经从屏幕上移除，等合成器刷完这几帧再截屏本屏（原界面），自动存入闪记列表。
            mainHandler.postDelayed({ FlashBank.captureNow() }, HELPER_FLASH_CAPTURE_DELAY_MS)
        }
    }

    /** 点「在 Vapor 中打开」：收起悬浮窗并切到 Vapor 主界面的对话页；共用的 ViewModel 还在，回答不会中断。 */
    private fun handoffToMain(app: Context) {
        releaseHost(hostVm)
        runCatching {
            val intent = Intent(app, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                putExtra(EXTRA_OPEN_CHAT, true)
            }
            app.startActivity(intent)
        }
    }

    /** 释放宿主：摘窗、销毁组合与生命周期、清掉注入穿透监听，并停掉本浮层发起 / 正在进行的收音与朗读。 */
    private fun releaseHost(vm: ChatViewModel?) {
        val view = hostView
        val owner = hostOwner
        val app = hostApp
        hostView = null
        hostOwner = null
        hostParams = null
        hostVm = null
        hostApp = null
        injectionShieldActive = false
        hostSuspended = false
        VaporAccessibilityService.removeInjectionShieldListener(injectionShieldListener)
        if (view != null) {
            runCatching { view.removeOnAttachStateChangeListener(detachListener) }
            runCatching { VaporAccessibilityServiceOverlayBridge.remove(view) }
            runCatching { view.disposeComposition() }
        }
        runCatching { owner?.dispose() }
        // 语音控制器与主界面共用：收起时只停掉本浮层发起 / 正在进行的收音与朗读，不释放主界面的实例。
        vm?.voice?.let { v ->
            runCatching {
                if (v.recording || v.transcribing || v.correcting) v.cancelListening()
                if (v.speaking) v.stopSpeaking()
            }
        }
        app?.onSystemHelperOverlayVisibilityChanged(false)
    }

    /** 整屏无障碍悬浮窗参数：透明底、铺满整屏（状态栏 / 导航栏区域也画得到），可获焦（输入框拿软键盘 + 接返回键）。 */
    private fun buildWindowParams(): WindowManager.LayoutParams {
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
            // 键盘避让交给 Compose 的 imePadding（与原来的 Activity 一致）：不让系统缩窗口，只把 IME insets 派发给浮层。
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
            // 截屏补图（VaporAccessibilityService.patchOwnOverlayAreas）靠这个 title 认出「整屏的小帮手宿主浮层」，
            // 整屏按底层窗口画面补齐；普通悬浮球 / 胶囊不受影响（它们仍按各自小矩形补图）。
            title = OverlayOcclusion.OVERLAY_MARKER
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    /** Agent 注入主屏手势期间整窗切成 FLAG_NOT_TOUCHABLE：点击 / 滑动直接落到底层主屏应用，不从空白层关掉小帮手。 */
    private fun setInjectionShield(active: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setInjectionShield(active) }
            return
        }
        if (injectionShieldActive == active) return
        injectionShieldActive = active
        applyHostWindowState()
    }

    /**
     * 小帮手要从浮层里拉起系统选择器 / 相机 / 权限弹窗时（见 [OverlayActivityResultRegistry]），宿主浮窗临时隐身：
     * 整屏的无障碍浮窗永远压在其他应用之上，不隐身的话选择器会开在浮层后面、点不到。
     * 只改窗口参数（alpha 0 + 不可点 + 不可聚焦），不摘窗、不销毁组合——Composer 的状态和回调都还在。
     */
    private fun setHostSuspended(suspended: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { setHostSuspended(suspended) }
            return
        }
        if (hostSuspended == suspended) return
        hostSuspended = suspended
        applyHostWindowState()
    }

    /** 按「注入穿透 / ActivityResult 隐身」两个状态统一算宿主窗口的 flags 与 alpha 并推给无障碍服务。 */
    private fun applyHostWindowState() {
        val view = hostView ?: return
        val params = hostParams ?: return
        var flags = params.flags and
            (WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).inv()
        if (injectionShieldActive || hostSuspended) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        if (hostSuspended) flags = flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        val alpha = if (hostSuspended) 0f else 1f
        if (params.flags == flags && params.alpha == alpha) return
        params.flags = flags
        params.alpha = alpha
        VaporAccessibilityServiceOverlayBridge.update(view, params)
    }
}

/**
 * 悬浮窗宿主用的 Context：除了 WindowManager 之外一切都走原应用 Context。
 * Compose 的 Dialog / Popup 会用 LocalContext 的 WindowManager 新开弹层窗口（需要 Activity 窗口 token），
 * 这里换成 [OverlayRoutedWindowManager]，让它们以无障碍浮层窗口的身份挂到无障碍服务上。
 */
private class OverlayRoutedContext(private val base: Context) : ContextWrapper(base) {
    private val routedWindowManager: WindowManager? by lazy {
        base.getSystemService(WindowManager::class.java)?.let { OverlayRoutedWindowManager(it) }
    }

    override fun getSystemService(name: String): Any? {
        if (name == WINDOW_SERVICE) routedWindowManager?.let { return it }
        return super.getSystemService(name)
    }
}

/**
 * 把悬浮窗宿主里的 Dialog / Popup 等弹层窗口统一改挂成 TYPE_ACCESSIBILITY_OVERLAY 无障碍浮层窗口，路由到无障碍服务的窗口管理器上：
 * - 没有 Activity / 窗口 token 也能挂出来（无障碍服务的窗口管理器本来就允许无 token 挂这种窗口）；
 * - 读屏 / 截屏把弹层窗口当作 Vapor 自己的浮层跳过、按底层窗口画面补齐，和小帮手宿主本身一致——不会把弹层当成「用户屏幕」。
 */
private class OverlayRoutedWindowManager(private val base: WindowManager) : WindowManager by base {
    /**
     * Dialog / PhoneWindow 创建时由 Window.setWindowManager 调用（WindowManager 的 @hide 默认方法 createLocalWindowManager）：
     * 用来拿「绑定到该 Window 的本地窗口管理器」。SDK 桩里没有这个成员，但运行时按同名同签名虚分派会落到这里——
     * 返回代理自身，之后该窗口的 addView / updateViewLayout / removeViewImmediate 才都经过本代理挂成无障碍浮层窗口。
     * R8 由 proguard-rules.pro 里的 keepclassmembers 保留（否则被改名 → 默认实现抛 UnsupportedOperationException）。
     */
    @Suppress("unused")
    fun createLocalWindowManager(parentWindow: Window): WindowManager = this

    override fun addView(view: View, params: ViewGroup.LayoutParams?) {
        VaporAccessibilityServiceOverlayBridge.add(view, params.toAccessibilityOverlayParams())
    }

    override fun updateViewLayout(view: View, params: ViewGroup.LayoutParams?) {
        VaporAccessibilityServiceOverlayBridge.update(view, params.toAccessibilityOverlayParams())
    }

    override fun removeView(view: View) {
        VaporAccessibilityServiceOverlayBridge.remove(view)
    }

    override fun removeViewImmediate(view: View) {
        VaporAccessibilityServiceOverlayBridge.removeImmediate(view)
    }

    private fun ViewGroup.LayoutParams?.toAccessibilityOverlayParams(): WindowManager.LayoutParams {
        // Compose 弹层传进来的就是它自己持有的 WindowManager.LayoutParams：原地改 type / token，
        // 之后它再调 updateViewLayout / removeView 传回的还是同一份（字段原样保留：width/height/gravity/softInputMode/flags/title…）。
        val lp = this as? WindowManager.LayoutParams ?: WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            0,
            PixelFormat.TRANSLUCENT,
        )
        lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        lp.token = null
        return lp
    }
}