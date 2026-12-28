// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.pencilcore.vapor.android.AppResolver
import com.pencilcore.vapor.android.display.PhoneSeatsPolicy
import com.pencilcore.vapor.android.display.VirtualDisplaySettings
import studio.unl.vapor.assistant.SystemHelperActivity
import studio.unl.vapor.assistant.SystemHelperOverlay
import studio.unl.vapor.assistant.SystemHelperResultProxyActivity
import studio.unl.vapor.automation.ExperienceBank
import studio.unl.vapor.i18n.VaporI18n
import studio.unl.vapor.automation.LearnBank
import studio.unl.vapor.memory.MemoryBank
import studio.unl.vapor.overlay.ForegroundBallHost
import studio.unl.vapor.overlay.ForegroundScreenAwakeHost
import studio.unl.vapor.overlay.LearnCapsuleHost
import studio.unl.vapor.wake.WakeRuntime
import java.util.Collections
import java.util.WeakHashMap

/** 进程入口：把记忆库与三指上滑监听装起来（无障碍服务被系统单独拉起时也会先走这里）。 */
class VaporApplication : Application() {
    @Volatile
    private var sharedChat: ChatViewModel? = null
    @Volatile
    private var resumedActivityRef: Activity? = null
    /** 处于 started 状态的 Vapor 界面 Activity 数（不含 overlay 路径的 SystemHelperActivity 入口）。 */
    private var startedCount = 0
    /** 小帮手无障碍浮层是否正在显示：overlay 路径没有常驻 Activity，前台状态单独记一份。 */
    @Volatile
    private var helperOverlayShowing = false
    /** onActivityStarted 时被跳过计数的（overlay 路径）SystemHelperActivity，onActivityStopped 时对称跳过。 */
    private val ignoredLifecycleActivities: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap())

    private val mainHandler = Handler(Looper.getMainLooper())

    /** 应用完全退到后台后再执行挂起的桌面图标切换（引导 alias 只能在不占前台时停用，见 VaporAppIcon）。 */
    private val backgroundIconSwitch: Runnable = Runnable {
        if (WakeRuntime.appForeground) return@Runnable
        if (sharedChat?.hasActiveTurns() == true) {
            // 还有回答在后台跑：等这一轮结束再切换，避免系统回收进程时打断回答。
            mainHandler.postDelayed(backgroundIconSwitch, 3000L)
            return@Runnable
        }
        VaporAppIcon.applyPendingInBackground(this)
    }

    /** 当前处于 resumed 状态的 Activity（隐藏 WebView 挂到宿主窗口用，拿不到时返回 null）。 */
    fun currentActivity(): Activity? = resumedActivityRef

    /** 小帮手无障碍浮层显示/收起时由 [studio.unl.vapor.assistant.SystemHelperOverlay] 通知，顶替被跳过的入口 Activity。 */
    fun onSystemHelperOverlayVisibilityChanged(visible: Boolean) {
        if (helperOverlayShowing == visible) return
        helperOverlayShowing = visible
        if (visible) mainHandler.removeCallbacks(backgroundIconSwitch)
        recomputeForeground()
    }

    /** Vapor 界面（主界面 / 接管页 / 小帮手浮层）是否算在前台：统一刷新唤醒、悬浮球与前台通知状态。 */
    private fun recomputeForeground() {
        val foreground = startedCount > 0 || helperOverlayShowing
        // 回到前台：取消后台图标切换，等下次真正退到后台再执行。
        if (foreground) mainHandler.removeCallbacks(backgroundIconSwitch)
        WakeRuntime.appForeground = foreground
        // Vapor 自己的界面（含小帮手浮层）在前台时收起悬浮球，离开后再显示。
        ForegroundBallHost.onVaporUiForegroundChanged(foreground)
        // 回到前台：对话页已能直接展示提问 / 确认，收回权限请求通知。
        sharedChat?.onAppForegroundChanged(foreground)
    }

    /**
     * 进程内唯一的对话 ViewModel：主界面与系统小帮手浮层共用同一份。
     * 小帮手在浮层里直接跑完这一轮，点「在 Vapor 中打开」切到主界面时不会重建实例、不会中断正在进行的回答。
     */
    fun chatViewModel(): ChatViewModel {
        sharedChat?.let { return it }
        synchronized(this) {
            return sharedChat ?: ChatViewModel(this).also { sharedChat = it }
        }
    }

    override fun onCreate() {
        super.onCreate()
        // 全量备份恢复：用户确认后会在启动最早期落盘。这里必须先于任何 SharedPreferences / Room 访问执行
        // （它会覆盖 vapor.db 与 shared_prefs），所以放在 onCreate 的第一行。
        val restoredFromBackup = runCatching { VaporBackup.applyPendingRestoreIfAny(this) }.getOrDefault(false)
        // 界面语言：启动时装载已保存的偏好（跟随系统 / 简体中文 / English），越早越好。
        VaporI18n.init(this)
        // 费用展示币种：装载手动选择与汇率缓存（默认按界面语言分配币种）。
        DisplayCurrency.init(this)
        // 库模块（vapor-android）里的通知文案走同一个词典。
        com.pencilcore.vapor.android.VaporAndroidText.localize = { VaporI18n.localize(it) }
        // 数据解码失败提示通道：持久化层把读不出来的原文留档后经此弹一次 Toast。
        DataRecoveryNotice.install(this)
        if (restoredFromBackup) {
            DataRecoveryNotice.report(
                VaporI18n.t("已从备份恢复数据", "Data restored from backup"),
            )
        }
        // 虚拟屏需要的设置读取入口：经 SettingsStore 读，不再直读 vapor_settings 里 settings_json 的内部字段。
        val settingsStore = SettingsStore(this)
        VirtualDisplaySettings.maxSeats = {
            runCatching { settingsStore.load().virtualDisplayMaxCount }.getOrDefault(PhoneSeatsPolicy.DEFAULT_MAX)
        }
        VirtualDisplaySettings.highPerf = {
            runCatching { settingsStore.load().virtualDisplayHighPerf }.getOrDefault(false)
        }
        VirtualDisplaySettings.speedMode = {
            runCatching { settingsStore.load().speedMode }.getOrDefault(false)
        }
        MemoryBank.install(this)
        // 人格专属背景（vapor_persona_backgrounds）：按人格 id 存取深色 / 浅色两套背景，没有条目的人格跟随全局外观。
        PersonaBackgrounds.install(this)
        // 闪记只属于知识库：独立 install（三指上滑监听 / 截屏 / 知识库标签分析），与记忆库隔离。
        studio.unl.vapor.memory.FlashBank.install(this)
        // 自动化 · 经验库：本机 Room 里的可复用操作经验卡（自动提炼 / 手动勾选注入 / 反馈），独立于会话。
        ExperienceBank.install(this)
        // 自动化 · 学习：接收录制引擎的会话结果、保存学习记录（filesDir/learn/sessions.json），供界面总结为步骤。
        LearnBank.install(this)
        // 自动化 · 学习：录制胶囊悬浮层（待开始·开始 / 录制中·计时 / 暂停·继续 / 结束），跟随无障碍服务悬浮在所有应用上；要手动点「开始」才开录。
        LearnCapsuleHost.install(this)
        // 后台预建可启动应用索引（含拼音/别名），list_apps / open_app / display 搜索直接走内存。
        AppResolver.install(this)
        // 计划任务：每次进程启动按本地任务列表重建闹钟（覆盖安装 / 重启 / 权限变化后的兜底），
        // 并把上一个进程里停在「运行中」的执行记录标记为中断失败。
        runCatching { PlannedTaskRunStore.markStaleRunning(this) }
        runCatching { PlannedTaskScheduler.rescheduleAll(this) }
        ForegroundBallHost.install(this)
        // 省电策略 · 前台屏时恒亮屏：操作真实主屏期间持有屏幕常亮锁（开关 / 前台操作状态变化时自动获取与释放）。
        ForegroundScreenAwakeHost.install(this)
        // 外部 MCP Server 运行时（监听 / 前台保活 / 敏感页确认）；访问档位默认 off，由 ChatViewModel 初始化时按设置恢复。
        studio.unl.vapor.mcp.McpServerRuntime.install(this)
        // 朗读不再显示悬浮 Logo：朗读状态只保留给语音链路内部使用。
        // 维护「App 是否在前台」：语音唤醒服务据此在用户使用 Vapor（主界面 / 小帮手浮层 / 工作台等任一 Activity 可见）时暂停监听。
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (activity is SystemHelperResultProxyActivity ||
                    (activity is SystemHelperActivity && SystemHelperOverlay.isShowing)
                ) {
                    // 1) 小帮手现在是无障碍浮层，SystemHelperActivity 只是唤起入口、挂完浮层就立刻 finish：
                    //    不能当成 Vapor 界面进前台，否则悬浮球会被拆掉重建、唤醒/前台状态来回抖（呼出卡顿）。
                    //    浮层期间的前台状态改由 SystemHelperOverlay.show/dismiss 通知。
                    // 2) SystemHelperResultProxyActivity 是小帮手浮层拉相册/文件/相机/权限弹窗时的透明代理，
                    //    不是 Vapor 界面，短暂的 started/stopped 不能把前台状态带着抖一下。
                    ignoredLifecycleActivities.add(activity)
                    return
                }
                startedCount++
                recomputeForeground()
            }

            override fun onActivityStopped(activity: Activity) {
                if (ignoredLifecycleActivities.remove(activity)) return
                startedCount = (startedCount - 1).coerceAtLeast(0)
                recomputeForeground()
                if (startedCount == 0 && !helperOverlayShowing) {
                    // 稍等片刻再确认：切屏 / 配置变化会马上重新 onActivityStarted，不应被当成退到后台。
                    mainHandler.removeCallbacks(backgroundIconSwitch)
                    mainHandler.postDelayed(backgroundIconSwitch, 800L)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityResumed(activity: Activity) {
                resumedActivityRef = activity
            }
            override fun onActivityPaused(activity: Activity) {
                if (resumedActivityRef === activity) resumedActivityRef = null
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) {
                if (resumedActivityRef === activity) resumedActivityRef = null
            }
        })
    }
}