// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/**
 * 虚拟屏标志位与校验规则（Vapor 独立实现）。
 *
 * 思路参考 dsh-Go（AGPL-3.0）的 BackgroundDisplayPurpose：任务屏与一次性辅助屏的可移除策略不同，
 * 任务屏不应请求 DESTROY_CONTENT_ON_REMOVAL / SECURE。上游为 AGPL-3.0，本文件按 AOSP 常量自行组织
 * 标志位与校验规则，未复制其源码。
 *
 * 关键变化：
 * - 标志位值一律通过反射读取系统常量（DisplayManager.VIRTUAL_DISPLAY_FLAG_* / Display.FLAG_*），
 *   解析不到的必需位直接判定系统不支持，不再硬编码位值「自建自检」；
 * - 任务屏（供 App 在里面运行）**不请求** DESTROY_CONTENT_ON_REMOVAL（异常移除/显式释放时由
 *   helper 先清空该屏任务再释放，避免系统把应用任务挪回主屏或残留）、不请求 SECURE；
 * - 默认（可信）请求位：PUBLIC | OWN_CONTENT_ONLY | SUPPORTS_TOUCH，
 *   Android 13+ 加 TRUSTED，Android 14+ 加 OWN_FOCUS | STEAL_TOP_FOCUS_DISABLED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED。
 * - OWN_DISPLAY_GROUP（独立显示组/电源组）+ ALWAYS_UNLOCKED（系统不在这块屏上显示锁屏、也不被锁屏遮挡）：
 *   手机锁屏/主屏息屏后，虚拟屏仍保持解锁、继续渲染并可被读取；helper 的保活 poke 也只作用于这块屏自己的
 *   显示组，不会把主屏点亮。系统要求 ALWAYS_UNLOCKED 必须搭配独立显示组，缺一会被忽略。
 */
object DisplayFlags {
    const val VIRTUAL_DISPLAY_NAME = "Built-in Screen"

    /** WindowManager 的 IME 策略：0=LOCAL，1=FALLBACK_DISPLAY，2=HIDE。 */
    const val IME_POLICY_HIDE = 2

    /** 建屏必需的最低系统版本（与 PhoneSeatsPolicy.MIN_SDK 一致）：Android 14 起才有独立焦点。 */
    const val MIN_SDK = 34

    /** 解析结果：[flags] 为可解析到的位之和；[unresolved] 为解析不到（反射失败）的名字。 */
    data class Resolution(val flags: Int, val unresolved: List<String>, val requested: List<String>)

    /**
     * 一次建屏标志位策略（客户端按 [createAttempts] 顺序降级重试）：
     * [trusted] 是否请求 TRUSTED/OWN_FOCUS/STEAL_TOP_FOCUS_DISABLED，[public] 是否请求 PUBLIC。
     */
    data class CreateAttempt(val trusted: Boolean, val public: Boolean, val label: String)

    /**
     * 建屏降级重试顺序：
     * 1. trusted：完整策略（root / system uid 下的默认行为，与之前一致）；
     * 2. untrusted：不请求可信屏/独立焦点（Shizuku shell uid 可能缺少 ADD_TRUSTED_DISPLAY）；
     * 3. minimal：连 PUBLIC 也不请求（只需要 OWN_CONTENT_ONLY 就能建一块私有虚拟屏）。
     */
    fun createAttempts(): List<CreateAttempt> = listOf(
        CreateAttempt(trusted = true, public = true, label = "trusted"),
        CreateAttempt(trusted = false, public = true, label = "untrusted"),
        CreateAttempt(trusted = false, public = false, label = "minimal"),
    )

    /**
     * 按 SDK 与用途解析建屏标志（纯函数，[resolve] 注入以便单测）。
     * 必需位解析失败不抛异常而是记入 [Resolution.unresolved]，由调用方判定为系统不支持。
     * [public] 为 false 时不请求 PUBLIC（最小权限兜底，仅 OWN_CONTENT_ONLY）。
     */
    fun resolve(sdk: Int, trusted: Boolean = true, public: Boolean = true, resolve: (String) -> Int?): Resolution {
        val plan = ArrayList<String>()
        if (public) plan.add("PUBLIC")
        plan.add("OWN_CONTENT_ONLY")
        plan.add("SUPPORTS_TOUCH")
        if (trusted) {
            if (sdk >= 33) plan.add("TRUSTED")
            if (sdk >= 34) {
                // 独立焦点 + 防抢焦点 + 独立显示组 + 屏上不显示锁屏（缺独立显示组时 ALWAYS_UNLOCKED 会被忽略）。
                plan.addAll(listOf("OWN_FOCUS", "STEAL_TOP_FOCUS_DISABLED", "OWN_DISPLAY_GROUP", "ALWAYS_UNLOCKED"))
            }
        }
        var mask = 0
        val missing = ArrayList<String>()
        plan.forEach { name ->
            val bit = resolve(name) ?: 0
            if (bit == 0) missing.add(name) else mask = mask or bit
        }
        return Resolution(mask, missing, plan)
    }

    /** 用真实系统常量反射解析建屏标志。 */
    fun build(sdk: Int, trusted: Boolean = true, public: Boolean = true): Resolution =
        resolve(sdk, trusted, public) { resolveVirtualFlag(it) }

    /** 反射读取 DisplayManager.VIRTUAL_DISPLAY_FLAG_<name>（隐藏常量）；读不到返回 null。 */
    fun resolveVirtualFlag(name: String): Int? = reflectInt(
        "android.hardware.display.DisplayManager",
        "VIRTUAL_DISPLAY_FLAG_$name",
    )

    /** 反射读取 Display.FLAG_<name>（Display.getFlags() 返回的那套位，与 VIRTUAL_DISPLAY_FLAG_* 不同）。 */
    fun resolveDisplayFlag(name: String): Int? = reflectInt("android.view.Display", "FLAG_$name")

    private fun reflectInt(className: String, fieldName: String): Int? = runCatching {
        val f = Class.forName(className).getDeclaredField(fieldName)
        f.isAccessible = true
        f.getInt(null)
    }.getOrNull()

    /**
     * 建屏后自检：返回 Display.getFlags() 上缺失的必需位名字（只检查能反射解析到的位，解析不到视为已满足）。
     * 注意：OWN_DISPLAY_GROUP / ALWAYS_UNLOCKED 故意不列为必需位——个别 ROM 会自行剥离，
     * 此时建屏仍可用，只是退化为「锁屏后不可读」，不能因此把建屏整体判失败。同样也不请求 SECURE。
     */
    fun missingDisplayFlags(displayFlags: Int, sdk: Int = MIN_SDK, trusted: Boolean = true): List<String> =
        missingDisplayFlags(displayFlags, sdk, trusted) { resolveDisplayFlag(it) }

    /** 可注入解析器的自检（纯函数，单测用）。 */
    private val SELF_CHECK_13_PLUS = listOf("TRUSTED")
    private val SELF_CHECK_14_PLUS = listOf("OWN_FOCUS", "STEAL_TOP_FOCUS_DISABLED")

    fun missingDisplayFlags(displayFlags: Int, sdk: Int, trusted: Boolean, resolveDisplayFlag: (String) -> Int?): List<String> {
        if (!trusted) return emptyList()
        val expectations = ArrayList<String>()
        if (sdk >= 33) expectations.addAll(SELF_CHECK_13_PLUS)
        if (sdk >= 34) expectations.addAll(SELF_CHECK_14_PLUS)
        return expectations.filter { name ->
            val bit = resolveDisplayFlag(name) ?: return@filter false
            displayFlags and bit == 0
        }
    }

    fun hasRequiredDisplayFlags(displayFlags: Int, sdk: Int = MIN_SDK, trusted: Boolean = true): Boolean =
        missingDisplayFlags(displayFlags, sdk, trusted).isEmpty()
}