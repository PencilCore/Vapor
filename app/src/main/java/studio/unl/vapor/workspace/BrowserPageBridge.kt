// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace

import com.pencilcore.vapor.bridge.PageObservationStore
import kotlinx.coroutines.sync.Mutex

/** 子帧元素引用：属于哪个 iframe（fid）以及它在子帧 snapshot 里的局部编号。 */
internal data class FrameTargetRef(val fid: String, val localIndex: Int)

/**
 * 单个标签页的页面桥（参照常见的 page-scoped agent bridge 设计）：
 *
 * - [queue]：每页一条串行队列。同一页的 AI 工具调用与外部 CDP 命令排队执行，不同页面互不阻塞
 *   （替代原来一个会话一把、覆盖所有页面的全局长事务锁）；
 * - [generation]：页面代次。主文档开始加载 / WebView 回收 / 渲染进程重建时递增，
 *   旧的观察结果与元素引用随即失效，任何引用动作都必须重新观察当前文档；
 * - [observations]：最近一次页面观察（稳定元素编号 + 增量 / 失效校验）；
 * - [frameTargets]：当前观察对应的 iframe 全局编号映射，与观察同生命周期；
 * - [agentDriving]：智能体（含外部 CDP）驱动期间为 true，此时 WebView 里触发的非 http(s) 跳转会按
 *   PagePolicy 被拦截，不会唤起外部 App，被拦下的 scheme 记在 [blockedExternalScheme]。
 */
internal class PageBridge(val session: BrowserSession, val tab: BrowserTab) {
    val queue = Mutex()

    val observations = PageObservationStore()

    var generation: Int = 0
        private set

    var frameTargets: Map<Int, FrameTargetRef> = emptyMap()

    @Volatile
    var agentDriving: Boolean = false

    @Volatile
    var blockedExternalScheme: String? = null

    /** 新的主文档开始加载：代次 +1，旧观察与旧引用全部失效。 */
    fun bumpDocument() {
        generation++
        observations.invalidate()
        frameTargets = emptyMap()
    }

    /** WebView 被回收 / 销毁 / 渲染进程重建：代次 +1 并清空观察现场。 */
    fun invalidate() {
        generation++
        observations.invalidate()
        frameTargets = emptyMap()
        blockedExternalScheme = null
    }

    fun consumeBlockedScheme(): String? = blockedExternalScheme?.also { blockedExternalScheme = null }
}