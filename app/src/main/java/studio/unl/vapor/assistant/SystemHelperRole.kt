// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 「默认助理」角色接入（参考 Google 助理的做法）：
 *
 * 1. 由 [SystemHelperActivity] 声明处理 [Intent.ACTION_ASSIST]（见 AndroidManifest）；
 * 2. Android 10+ 通过 [RoleManager.ROLE_ASSISTANT] 弹系统确认框申请成为默认助理，
 *    持有后系统的长按主页键 / 电源键、手势导航从底角内滑都会把 ACTION_ASSIST 发给 Vapor；
 * 3. Android 8–9 没有角色机制，只能跳到系统「语音输入与助手」设置页里手动选择。
 */
object SystemHelperRole {
    /** 当前是否已持有默认助理角色。 */
    fun isDefaultAssistant(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return runCatching {
            roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) &&
                roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
        }.getOrDefault(false)
    }

    /** 系统是否支持助理角色（Android 10+ 且该角色可用）。 */
    fun canRequestRole(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return false
        return runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
    }

    /**
     * 申请默认助理角色的系统弹窗 Intent（Android 10+，尚未持有角色时）。
     * 不可用时返回 null，调用方回退到 [createLegacySettingsIntent]。
     */
    fun createRequestIntent(context: Context): Intent? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val roleManager = context.getSystemService(RoleManager::class.java) ?: return null
        val available = runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)
        if (!available) return null
        if (runCatching { roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT) }.getOrDefault(false)) return null
        return runCatching { roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT) }.getOrNull()
    }

    /**
     * 没有角色确认弹窗时用的系统设置页：系统「数字助理应用 / 语音输入与助手」。
     * Android 8–9 只能走这里；Android 10+ 上部分系统的 ASSISTANT 角色不可弹窗申请（如原生 Android 的
     * RequestRoleActivity 会直接返回「Role is not requestable」），同样退回这里让用户手动选择 Vapor。
     */
    fun createLegacySettingsIntent(): Intent =
        Intent("android.settings.VOICE_INPUT_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 系统「默认应用」设置页（Android 10+ 也可从这里改默认助理）。 */
    fun createDefaultAppsIntent(): Intent =
        Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 最后兜底：Vapor 的系统应用详情页。 */
    fun createAppDetailsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", context.packageName, null))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}