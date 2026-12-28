// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 桌面图标（自适应图标）底色：跟随「外观 → 主题色」的强调色切换（外观设置里可关闭）。
 *
 * 系统不允许运行时改写自适应图标资源，所以每个颜色各准备一套 mipmap 自适应图标
 * （`ic_launcher_<color>`，前景共用 `ic_launcher_foreground`），并在 AndroidManifest 里用
 * activity-alias 各暴露成一个启动器入口；换色时只切换启用哪个 alias（DONT_KILL_APP，不重启进程）。
 *
 * 切换方式（避免把应用踢回桌面）：
 * - 运行期各版本的 alias 在清单里都默认 `enabled="false"`。停用旧版本时把它设回
 *   [PackageManager.COMPONENT_ENABLED_STATE_DEFAULT]（恢复清单默认的停用），而不是显式写
 *   [PackageManager.COMPONENT_ENABLED_STATE_DISABLED]：只有后者这种「显式启用 → 显式停用」的迁移
 *   会让系统结束当前应用 / 任务，表现为退回桌面。
 * - 清单里必须保留一个默认 `enabled="true"` 的引导入口（新装后桌面上才有图标），它无法用上面的方法
 *   在前台停用，所以运行期不再选择它：默认图标由克隆 alias（[DEFAULT]，清单默认停用）承担。
 *   若当前仍是引导入口在显示，换色请求先记到 [pendingVariant]，等应用真正退到后台再由
 *   [applyPendingInBackground] 执行，修改主题色时停留在应用内不会被踢回桌面。
 *
 * - 默认强调色是近白 / 无彩（白色预设、自动取色回落）→ [DEFAULT] 默认蓝（沿用原 `ic_launcher` 的 #00B0FF）。
 * - 8 个彩色预设 → 与 [AccentColor] 同名同色的一套图标（莫兰迪配色；蓝色预设是 Logo 蓝 #00B0FF）。
 * - 自定义色 / 自动取色 → 映射到 HSV 距离最近的一个彩色版本。
 */
enum class VaporAppIcon(
    val id: String,
    /** AndroidManifest 中对应的 activity-alias 全名（ComponentName 用）。 */
    val alias: String,
    /** 该版本图标底板的 ARGB 颜色（与 colors.xml 的 ic_launcher_bg_* 一致）。 */
    val argb: Long,
) {
    /** 默认蓝（#00B0FF）：默认强调色为近白 / 无彩时的回落，使用清单默认停用的克隆入口，可随时安全切换。 */
    DEFAULT("default", "studio.unl.vapor.icon.VaporIconDefaultClone", 0xFF00B0FF),
    BLUE("blue", "studio.unl.vapor.icon.VaporIconBlue", 0xFF00B0FF),
    TEAL("teal", "studio.unl.vapor.icon.VaporIconTeal", 0xFF6E9C97),
    GREEN("green", "studio.unl.vapor.icon.VaporIconGreen", 0xFF85A283),
    YELLOW("yellow", "studio.unl.vapor.icon.VaporIconYellow", 0xFFC9B071),
    ORANGE("orange", "studio.unl.vapor.icon.VaporIconOrange", 0xFFC99470),
    RED("red", "studio.unl.vapor.icon.VaporIconRed", 0xFFB5736B),
    PINK("pink", "studio.unl.vapor.icon.VaporIconPink", 0xFFC7959B),
    PURPLE("purple", "studio.unl.vapor.icon.VaporIconPurple", 0xFF9C8BA8);

    companion object {
        /** 清单里默认启用（enabled="true"）的引导 alias：只在安装后首次启动时显示，运行期不再作为切换目标。 */
        private const val BOOTSTRAP_ALIAS = "studio.unl.vapor.icon.VaporIconDefault"

        /** 参与「最接近颜色」匹配的彩色版本（不含默认回落蓝）；首次使用时才取 entries，避免枚举初始化顺序问题。 */
        private val chromatic: List<VaporAppIcon> by lazy { entries.filter { it != DEFAULT } }

        /** 待切换的图标版本：当前仍是引导 alias 在显示时先记下，等应用退到后台再切。 */
        @Volatile
        private var pendingVariant: VaporAppIcon? = null

        /**
         * 强调色（原始色，不做浅色模式的压暗适配）→ 图标版本：
         * 近白 / 灰度等无彩色（色度 < 0.10）→ [DEFAULT] 默认蓝；
         * 其余彩色 → HSV 距离最近的彩色版本（预设色会精确命中自己那一套）。
         */
        fun variantFor(color: Color): VaporAppIcon {
            val r = (color.red.coerceIn(0f, 1f) * 255f).roundToInt()
            val g = (color.green.coerceIn(0f, 1f) * 255f).roundToInt()
            val b = (color.blue.coerceIn(0f, 1f) * 255f).roundToInt()
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            if ((max - min) / 255f < 0.10f) return DEFAULT
            val hsv = argbToHsv((0xFF shl 24) or (r shl 16) or (g shl 8) or b)
            var best = BLUE
            var bestDist = Float.MAX_VALUE
            for (v in chromatic) {
                val vhsv = argbToHsv((0xFF000000L or v.argb).toInt())
                var dh = abs(hsv[0] - vhsv[0])
                if (dh > 180f) dh = 360f - dh
                val ds = hsv[1] - vhsv[1]
                val dv = hsv[2] - vhsv[2]
                val dist = (dh / 180f) * (dh / 180f) + ds * ds + dv * dv
                if (dist < bestDist) {
                    bestDist = dist
                    best = v
                }
            }
            return best
        }

        /**
         * 把桌面图标同步成 [variant] 对应的那一套。
         * 运行期 alias 之间切换是幂等的，状态一致时不发任何调用；
         * 若当前仍是安装时默认启用的引导 alias，只登记待切换版本，等应用退到后台再执行（见 [applyPendingInBackground]）。
         */
        fun apply(context: Context, variant: VaporAppIcon) {
            val app = context.applicationContext
            runCatching {
                val pm = app.packageManager
                if (isBootstrapActive(pm, app.packageName)) {
                    pendingVariant = variant
                    return@runCatching
                }
                pendingVariant = null
                switchTo(app, variant)
            }
        }

        /**
         * 应用退到后台（没有任何 Vapor 界面可见）时调用：执行挂起的图标切换。
         * 此时停用引导 alias 可能会回收挂在它名下的旧任务，但用户当前不在应用内，不会看到被踢回桌面。
         */
        fun applyPendingInBackground(context: Context) {
            val variant = pendingVariant ?: return
            val app = context.applicationContext
            runCatching {
                switchTo(app, variant)
                pendingVariant = null
            }
        }

        /** 引导 alias 是否仍在桌面显示：清单默认 enabled=true，只要没被显式停用就算启用。 */
        private fun isBootstrapActive(pm: PackageManager, pkg: String): Boolean {
            val state = pm.getComponentEnabledSetting(ComponentName(pkg, BOOTSTRAP_ALIAS))
            return state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }

        private fun switchTo(app: Context, variant: VaporAppIcon) {
            val pm = app.packageManager
            val pkg = app.packageName
            val target = ComponentName(pkg, variant.alias)
            if (pm.getComponentEnabledSetting(target) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) {
                pm.setComponentEnabledSetting(
                    target,
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
            for (v in entries) {
                if (v != variant) disableQuietly(pm, ComponentName(pkg, v.alias))
            }
            // 引导 alias 清单默认启用，必须显式写 DISABLED 才能停用；只在后台路径（applyPendingInBackground）里走到这一步。
            val bootstrap = ComponentName(pkg, BOOTSTRAP_ALIAS)
            if (pm.getComponentEnabledSetting(bootstrap) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                pm.setComponentEnabledSetting(
                    bootstrap,
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }

        /**
         * 停用运行期 alias：只有「显式启用中」的才需要处理，把它恢复成清单默认状态（即停用）。
         * 这条状态迁移不会让系统结束应用；显式写 [PackageManager.COMPONENT_ENABLED_STATE_DISABLED] 才会。
         */
        private fun disableQuietly(pm: PackageManager, component: ComponentName) {
            if (pm.getComponentEnabledSetting(component) != PackageManager.COMPONENT_ENABLED_STATE_ENABLED) return
            pm.setComponentEnabledSetting(
                component,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
            )
        }
    }
}