// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.home

import studio.unl.vapor.i18n.VaporI18n
import android.content.Context
import android.content.Intent
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.pencilcore.vapor.android.VirtualDisplayOverlayBus
import com.pencilcore.vapor.android.display.VirtualDisplayHealth
import com.pencilcore.vapor.android.display.VirtualDisplayInfo
import com.pencilcore.vapor.android.display.VirtualDisplayManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import studio.unl.vapor.AppearanceSettings
import studio.unl.vapor.MainActivity
import studio.unl.vapor.PersonaBackgrounds
import studio.unl.vapor.R
import studio.unl.vapor.VaporApplication
import studio.unl.vapor.assistant.EXTRA_OPEN_CHAT
import studio.unl.vapor.ui.theme.VaporColors
import studio.unl.vapor.ui.theme.VaporPalette
import studio.unl.vapor.ui.theme.colorSchemeFor
import studio.unl.vapor.overlay.AgentRunControl
import studio.unl.vapor.rememberResolvedAccent
import studio.unl.vapor.rememberCanvasBackdropLuminance
import studio.unl.vapor.patternAccentFor
import studio.unl.vapor.rememberRawAccent

/**
 * 从悬浮胶囊 / 胶囊里的虚拟屏画面直接调出的「虚拟屏接管」独立界面：
 * 只显示虚拟屏接管这一屏（不带 Vapor 主界面、翻页、侧栏等任何其它界面），
 * 退出即关闭本页回到调出前的应用/页面；进入与退出都走窗口缩放淡入淡出动画。
 * 背景整屏铺页面背景（跟随外观设置的壁纸 / 纯色底）再压暗一层，把调出前的小窗 / 应用整片盖住。
 */
class VirtualTakeoverActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SESSION_ID = "virtual_takeover_session_id"
        const val EXTRA_AUTO_TAKEOVER = "virtual_takeover_auto_takeover"

        fun intent(context: Context, sessionId: String, autoTakeover: Boolean = true): Intent =
            Intent(context, VirtualTakeoverActivity::class.java).apply {
                putExtra(EXTRA_SESSION_ID, sessionId)
                putExtra(EXTRA_AUTO_TAKEOVER, autoTakeover)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
    }

    private val sessionId = mutableStateOf("")
    private val autoTakeover = mutableStateOf(true)
    /** 页面内实际正在显示的会话 id（包含页内「重启」后换的新 id），退出时按它恢复悬浮球。 */
    private var activeSessionId: String = ""

    private fun currentSessionId(): String = activeSessionId.ifBlank { sessionId.value }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
        )
        // 整个窗口由页面自己的整屏背景（壁纸或纯色底 + 压暗）盖满，不再依赖跨窗口背景模糊，
        // 这样调出前是什么应用界面都不会透出来。
        val startId = intent?.getStringExtra(EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }
        if (startId == null) {
            finish()
            return
        }
        sessionId.value = startId
        autoTakeover.value = intent?.getBooleanExtra(EXTRA_AUTO_TAKEOVER, true) ?: true
        setContent {
            val vm = remember { (application as VaporApplication).chatViewModel() }
            val appearance = vm.appearance
            val isLight = appearance.effectiveLight(isSystemInDarkTheme())
            // 当前会话人格单独设置过背景时优先用它，否则回落到全局外观背景。
            val personaBackground = PersonaBackgrounds.backgroundFor(vm.activePersona?.id)
            val activeAppearance = remember(appearance, personaBackground, isLight) {
                val personaModeBackground = personaBackground?.background(isLight)
                if (personaModeBackground != null) appearance.withBackground(isLight, personaModeBackground) else appearance
            }
            val activeBackground = activeAppearance.background(isLight)
            val resolvedAccent = rememberResolvedAccent(activeAppearance, isLight)
            val rawAccent = rememberRawAccent(activeAppearance, isLight)
            val patternAccent = remember(rawAccent, isLight) { patternAccentFor(rawAccent, isLight) }
            val solidCanvas = activeBackground.solidColorArgb?.let { androidx.compose.ui.graphics.Color(0xFF000000L or it.toLong()) }
            val canvasBackdropLuminance = rememberCanvasBackdropLuminance(activeBackground, isLight)
            val palette = remember(resolvedAccent, patternAccent, activeBackground, isLight, canvasBackdropLuminance) {
                VaporPalette(
                    accent = resolvedAccent,
                    patternAccent = patternAccent,
                    surfaceAlpha = activeBackground.surfaceAlpha(),
                    isLight = isLight,
                    canvas = solidCanvas,
                    backdropLuminance = canvasBackdropLuminance,
                )
            }
            SideEffect { VaporColors.applyPalette(palette) }
            val colorScheme = remember(palette) { colorSchemeFor(palette) }
            MaterialTheme(colorScheme = colorScheme) {
                TakeoverStageHost(
                    initialSessionId = sessionId.value,
                    autoTakeoverOnEnter = autoTakeover.value,
                    appearance = activeAppearance,
                    onActiveSession = { activeSessionId = it },
                    onFinish = { finishSmooth() },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_SESSION_ID)?.takeIf { it.isNotBlank() }?.let { sessionId.value = it }
        autoTakeover.value = intent.getBooleanExtra(EXTRA_AUTO_TAKEOVER, true)
    }

    override fun onStart() {
        super.onStart()
        // 本页可见时不要悬浮球压在虚拟屏画面上：进入 / 从后台回到本页时先把虚拟屏总线收起，
        // 离开本页（退到后台或退出）再由 onStop / onDestroy 重新挂回来。
        val id = currentSessionId()
        if (id.isNotBlank()) {
            runCatching {
                val virt = VirtualDisplayOverlayBus.state.value
                if (virt.active && virt.sessionId == id) VirtualDisplayOverlayBus.dismiss()
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // 按 Home / 切到别的应用时任务还在跑：把悬浮球重新挂出来，在别的应用里也能看到球、点开胶囊。
        if (!isFinishing && !isChangingConfigurations) restoreVirtualBallAfterExit(currentSessionId())
    }

    override fun onDestroy() {
        super.onDestroy()
        // 退出接管页：进入时为了不挡住虚拟屏收起了两条总线，退出后必须由这里恢复，
        // 否则任务还在继续跑，但悬浮球一直不显示（看起来像「掉了」）。
        if (isFinishing) restoreVirtualBallAfterExit(currentSessionId())
    }

    /**
     * 虚拟屏会话还在、Agent 任务也还在跑时，重新激活虚拟屏总线让悬浮球回来。
     * 任务已结束 / 会话已关闭时不激活（控制器看到 run 不 active 也不会显示球）。
     */
    private fun restoreVirtualBallAfterExit(id: String) {
        if (id.isBlank()) return
        val running = runCatching { AgentRunControl.state.value.active }.getOrDefault(false)
        if (!running) return
        val info = runCatching { VirtualDisplayManager.get(applicationContext).info(id) }.getOrNull() ?: return
        val label = runCatching {
            val pm = packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(info.packageName, 0)).toString()
        }.getOrNull()
        runCatching { VirtualDisplayOverlayBus.activate(info.id, info.packageName, label, "继续操作") }
    }

    /** 平滑退出：内容淡出并轻微缩小后关闭本页。 */
    private fun finishSmooth() {
        if (isFinishing) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, R.anim.virtual_takeover_out)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, R.anim.virtual_takeover_out)
        }
        finish()
    }
}

@Composable
private fun TakeoverStageHost(
    initialSessionId: String,
    autoTakeoverOnEnter: Boolean,
    appearance: AppearanceSettings,
    onActiveSession: (String) -> Unit = {},
    onFinish: () -> Unit,
) {
    val context = LocalContext.current
    val manager = remember(context) { VirtualDisplayManager.get(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val sessions by manager.sessionsFlow.collectAsState()
    val runState by AgentRunControl.state.collectAsState()
    var activeId by remember { mutableStateOf(initialSessionId) }
    // 重启期间旧会话先消失、新会话随后出现：用快照兜住画面，避免闪空。
    var snapshot by remember { mutableStateOf<VirtualDisplayInfo?>(null) }
    var restarting by remember { mutableStateOf(false) }
    var health by remember { mutableStateOf<VirtualDisplayHealth?>(null) }

    LaunchedEffect(initialSessionId) {
        if (initialSessionId.isNotBlank() && activeId != initialSessionId) activeId = initialSessionId
    }
    // 把当前正在显示的会话 id 同步给 Activity（退出 / 退后台时按它恢复悬浮球）。
    LaunchedEffect(activeId) { onActiveSession(activeId) }
    val session = sessions.firstOrNull { it.id == activeId }
        ?: snapshot?.takeIf { it.id == activeId }
        ?: manager.info(activeId)

    // 只有用户明确点「接管」进入时才自动暂停 Agent 并接管；点虚拟屏预览进入时先停留在只读预览，
    // 由底部「接管」按钮再确认一次，离开时自动交还。
    DisposableEffect(activeId, autoTakeoverOnEnter) {
        val id = activeId
        val info = manager.info(id) ?: sessions.firstOrNull { it.id == id }
        if (info != null && autoTakeoverOnEnter) AgentRunControl.beginTakeover(id, info.ownerConversationId)
        onDispose { AgentRunControl.endTakeover() }
    }

    // 会话已经彻底关闭（例如在别处被关掉）：自动收起本页。
    LaunchedEffect(sessions, activeId, restarting) {
        if (!restarting && session == null && manager.info(activeId) == null) {
            delay(120L)
            onFinish()
        }
    }

    // 健康检测轮询（与虚拟屏页相同节奏，2 秒一次）。
    LaunchedEffect(activeId) {
        while (true) {
            health = runCatching { manager.health(activeId) }.getOrNull()
            delay(2000L)
        }
    }

    BackHandler {
        val current = session
        if (current != null && runState.takeover) {
            // 接管时返回键先转发给虚拟屏里的应用；仅预览/已交还时退出本页。
            scope.launch { runCatching { manager.key(current.id, KeyEvent.KEYCODE_BACK, byUser = true) } }
        } else {
            onFinish()
        }
    }

    Box(
        modifier = Modifier.fillMaxSize(),
    ) {
        // 整屏背景：跟随外观设置的壁纸 / 纯色底，再压暗一层，把调出前的小窗整片盖住。
        VirtualStageBackdrop(appearance = appearance)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            val current = session
            if (current != null) {
                VirtualScreenStage(
                    session = current,
                    runState = runState,
                    presenting = false,
                    onBack = onFinish,
                    onTakeover = { AgentRunControl.beginTakeover(current.id, current.ownerConversationId) },
                    restarting = restarting,
                    health = health,
                    onReturnToConversation = {
                        // 从悬浮接管页直接回到 Vapor 对话页（优先切到发起该虚拟屏任务的会话）。
                        runCatching {
                            context.startActivity(
                                Intent(context, MainActivity::class.java).apply {
                                    addFlags(
                                        Intent.FLAG_ACTIVITY_NEW_TASK or
                                            Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                            Intent.FLAG_ACTIVITY_SINGLE_TOP,
                                    )
                                    putExtra(EXTRA_OPEN_CHAT, true)
                                    current.ownerConversationId?.takeIf { it.isNotBlank() }
                                        ?.let { putExtra(MainActivity.EXTRA_OPEN_CONVERSATION, it) }
                                },
                            )
                        }
                        onFinish()
                    },
                    onRestart = {
                        if (!restarting) {
                            restarting = true
                            val wasTakeover = runState.takeover
                            scope.launch {
                                val old = current
                                val fresh = runCatching { manager.restart(old.id).toInfo() }.getOrNull()
                                if (fresh != null) {
                                    snapshot = fresh
                                    activeId = fresh.id
                                    delay(90L)
                                    if (autoTakeoverOnEnter || wasTakeover) {
                                        AgentRunControl.beginTakeover(fresh.id, fresh.ownerConversationId)
                                    }
                                } else {
                                    Toast.makeText(context, VaporI18n.localize("重启失败"), Toast.LENGTH_SHORT).show()
                                }
                                restarting = false
                                health = runCatching { manager.health(activeId) }.getOrNull()
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}