// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 浮层遮挡守卫（仅透明 Activity 兜底路径）。
 *
 * 无障碍服务在线时，系统小帮手优先以 TYPE_ACCESSIBILITY_OVERLAY 无障碍悬浮窗显示（app 层 SystemHelperOverlay），
 * 与悬浮球同一类窗口：applicationOnly 读屏自动跳过 Vapor 自己的无障碍浮层窗口、直接读到下面实时的应用界面；
 * 截屏由 [VaporAccessibilityService] 按底层窗口画面把浮层矩形补齐（小帮手宿主整屏补齐）。这条路径**不注册本类**。
 *
 * 只有无障碍服务未连接、退回透明 Activity 浮层时，SystemHelperActivity 才在这里注册：
 * Vapor 的透明 Activity 浮在用户原本的 App 之上作答，无障碍读屏时如果直接采集，拿到的是 Vapor 自己的界面（小帮手面板），
 * 而不是用户原本的屏幕；而小帮手作为顶层 Activity 盖住时，无障碍窗口列表里只剩它自己的窗口，底下的应用窗口已经拿不到。
 * 所以在浮层窗口挂出来之前由 SystemHelperActivity 抓一份原屏幕界面树快照（[underlyingTree]），
 * 浮层显示期间读屏直接复用这份快照——底层屏幕在浮层期间不会变化，也就不必再把浮层临时藏起来
 * （藏/显一次会让小帮手页面在屏幕上闪一下，截屏同理）。
 *
 * 前台操作悬浮球 / 悬浮面板已经不再注册 Hider（它们是无障碍悬浮窗，applicationOnly 本来就会滤掉；模型截图由无障碍服务按底层窗口画面补齐浮层矩形）。
 * 这里仍保留多 Hider 机制：采集时全部隐藏、结束后按相反顺序恢复，后注册的不会覆盖先注册的。
 */
object OverlayOcclusion {
    /** 浮层窗口标记：无障碍界面树里据此认出「这是 Vapor 自己的浮层窗口」并跳过。 */
    const val OVERLAY_MARKER = "vapor_system_helper_overlay"

    /**
     * 系统小帮手 Activity 的窗口标题（AndroidManifest 里 android:label，及英文界面标签）。
     * 浮层被临时隐藏（decorView INVISIBLE + alpha=0）后，无障碍窗口列表里仍挂着这个窗口，
     * 但它的 root 已经取不到（pkg 显示为 ?、标记也读不到）；此时只能靠窗口标题把它认出来跳过。
     */
    val HELPER_WINDOW_TITLES = setOf("系统小帮手", "System Helper")

    /** 窗口标题是否属于 Vapor 自己的系统小帮手浮层窗口。 */
    fun isHelperWindowTitle(title: String?): Boolean = title?.trim().orEmpty() in HELPER_WINDOW_TITLES

    fun interface Hider {
        /**
         * 隐藏浮层并等待画面刷新完成；返回的恢复函数会在采集结束后被调用（可能在任意线程）。
         */
        suspend fun hide(): () -> Unit
    }

    private val hiders = ArrayList<Hider>()
    private var underlyingOwner: Hider? = null

    /** 唤起小帮手之前用户正在看的应用包名（由 SystemHelperActivity 在浮层窗口挂出来之前记录）。 */
    @Volatile
    var underlyingPackage: String? = null
        private set

    /**
     * 唤起小帮手那一刻原屏幕的界面树快照（SystemHelperActivity 在浮层窗口挂出来之前抓取）。
     * 浮层显示期间无障碍拿不到它底下的应用窗口；而底层屏幕在浮层期间不会变化，读屏直接复用这份快照。
     * 浮层取消注册时清空。
     */
    @Volatile
    var underlyingTree: DisplayTreeDump? = null
        private set

    /** 当前是否有 Vapor 浮层盖在别的界面上。 */
    val isRegistered: Boolean
        get() = synchronized(hiders) { hiders.isNotEmpty() }

    fun register(h: Hider, underlying: String? = null, underlyingTree: DisplayTreeDump? = null) {
        synchronized(hiders) {
            if (hiders.none { it === h }) hiders.add(h)
            // 只有显式带原应用信息的注册（系统小帮手）才改 underlyingPackage / underlyingTree；
            // 其它注册传 null 不能把之前记下的原画面清掉。
            val pkg = underlying?.takeIf { it.isNotBlank() }
            if (pkg != null) {
                underlyingOwner = h
                underlyingPackage = pkg
                this.underlyingTree = underlyingTree
            }
        }
    }

    fun unregister(h: Hider) {
        synchronized(hiders) {
            hiders.removeAll { it === h }
            if (underlyingOwner === h) {
                underlyingOwner = null
                underlyingPackage = null
                underlyingTree = null
            }
        }
    }

    /** 小帮手浮层背后原屏幕的界面树快照；浮层不在或没抓到（如抓取时无障碍未连接）时返回 null。 */
    fun underlyingTreeSnapshot(): DisplayTreeDump? {
        synchronized(hiders) {
            if (hiders.isEmpty()) return null
            return underlyingTree
        }
    }

    /** 在浮层隐藏的状态下执行 [block]；没有浮层时直接执行。 */
    suspend fun <T> withOverlayHidden(block: suspend () -> T): T {
        val active = synchronized(hiders) { hiders.toList() }
        if (active.isEmpty()) return block()
        val restores = ArrayList<() -> Unit>(active.size)
        for (h in active) {
            runCatching { h.hide() }.getOrNull()?.let { restores.add(it) }
        }
        try {
            return block()
        } finally {
            for (i in restores.indices.reversed()) {
                runCatching { restores[i].invoke() }
            }
        }
    }
}