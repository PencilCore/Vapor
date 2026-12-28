// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.assistant

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat

/**
 * 无障碍悬浮窗宿主里的 ActivityResult 通道。
 *
 * 小帮手挂在 TYPE_ACCESSIBILITY_OVERLAY 悬浮窗里，没有 Activity 宿主：Composer 复用 [studio.unl.vapor.ChatScreen]
 * 里的相册 / 文件 / 拍照 / 麦克风权限四个 rememberLauncherForActivityResult 时，首帧合成就会抛
 * 「No ActivityResultRegistryOwner was provided via LocalActivityResultRegistryOwner」把进程带崩。
 * 这里给小帮手浮层的 Compose 树补一个 ActivityResultRegistryOwner：
 * - launch 时不自己开界面，交给透明无动画的 [SystemHelperResultProxyActivity] 代为 startActivityForResult / requestPermissions；
 * - 结果原路 [ActivityResultRegistry.dispatchResult] 回 Compose 注册的回调；
 * - 选择器 / 相机 / 权限弹窗期间宿主浮窗临时隐身（见 SystemHelperOverlay.setHostSuspended），否则整屏的无障碍浮窗会压在它们上面。
 */
internal class OverlayActivityResultRegistry(
    private val appContext: Context,
    private val onHostSuspendedChanged: (Boolean) -> Unit,
) : ActivityResultRegistry() {

    @Suppress("UNCHECKED_CAST")
    override fun <I, O> onLaunch(
        requestCode: Int,
        contract: ActivityResultContract<I, O>,
        input: I,
        options: ActivityOptionsCompat?,
    ) {
        Log.d(TAG, "onLaunch rc=$requestCode contract=${contract.javaClass.simpleName}")
        // 权限申请走代理 Activity 的 requestPermissions（结果从 onRequestPermissionsResult 回来）；
        // 其余契约走 startActivityForResult（相册 / 文件 / 拍照……）。
        val permissions: Array<String>? = when (contract) {
            is ActivityResultContracts.RequestPermission -> arrayOf(input as String)
            is ActivityResultContracts.RequestMultiplePermissions -> input as Array<String>
            else -> null
        }
        val inner: Intent? = if (permissions == null) {
            try {
                contract.createIntent(appContext, input)
            } catch (t: Throwable) {
                Log.w(TAG, "createIntent failed: ${contract.javaClass.simpleName}", t)
                null
            }
        } else {
            null
        }
        if (permissions == null && inner == null) {
            Log.w(TAG, "onLaunch: nothing to launch for ${contract.javaClass.simpleName}")
            dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
            return
        }
        val token = OverlayResultBridge.enqueue(
            OverlayResultBridge.Pending(
                registry = this,
                requestCode = requestCode,
                innerIntent = inner,
                permissions = permissions,
                onHostSuspendedChanged = onHostSuspendedChanged,
            )
        )
        onHostSuspendedChanged(true)
        val launch = Intent(appContext, SystemHelperResultProxyActivity::class.java)
            .putExtra(SystemHelperResultProxyActivity.EXTRA_TOKEN, token)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        try {
            appContext.startActivity(launch)
            Log.d(TAG, "onLaunch: proxy started for ${contract.javaClass.simpleName}")
        } catch (t: Throwable) {
            Log.w(TAG, "proxy startActivity failed for ${contract.javaClass.simpleName}", t)
            OverlayResultBridge.remove(token)
            onHostSuspendedChanged(false)
            dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
        }
    }

    private companion object {
        const val TAG = "VaporHelperOverlay"
    }
}

/** 直接把 [OverlayActivityResultRegistry] 当作 Compose 的 LocalActivityResultRegistryOwner 提供出去。 */
internal class OverlayActivityResultOwner(
    override val activityResultRegistry: ActivityResultRegistry,
) : ActivityResultRegistryOwner

/** [OverlayActivityResultRegistry] 与 [SystemHelperResultProxyActivity] 之间的一次性挂起请求表（同进程、主线程）。 */
internal object OverlayResultBridge {
    class Pending(
        val registry: ActivityResultRegistry,
        val requestCode: Int,
        val innerIntent: Intent?,
        val permissions: Array<String>?,
        val onHostSuspendedChanged: (Boolean) -> Unit,
    )

    private var seq = 1
    private val pending = HashMap<Int, Pending>()

    @Synchronized
    fun enqueue(item: Pending): Int {
        val token = seq++
        if (seq == Int.MAX_VALUE) seq = 1
        pending[token] = item
        return token
    }

    @Synchronized
    fun take(token: Int): Pending? = pending.remove(token)

    @Synchronized
    fun remove(token: Int) {
        pending.remove(token)
    }
}

/**
 * 透明代理 Activity：只做一件事——替小帮手无障碍浮层发起 startActivityForResult / requestPermissions，
 * 拿到结果后回传 [OverlayActivityResultRegistry] 并结束自己。不自带任何界面（主题透明、无动画、不进最近任务）。
 * 生命周期不计入 Vapor 前台判定（见 VaporApplication 的 ActivityLifecycleCallbacks）。
 */
class SystemHelperResultProxyActivity : Activity() {
    private var pending: OverlayResultBridge.Pending? = null
    private var delivered = false
    private var launched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = intent.getIntExtra(EXTRA_TOKEN, -1)
        Log.d(TAG, "proxy onCreate token=$token")
        val item = OverlayResultBridge.take(token)
        if (item == null) {
            finishNoAnim()
            return
        }
        pending = item
        if (savedInstanceState != null) {
            // 被系统重建（进程还在、Activity 重建）：不重复拉起选择器 / 相机，直接按取消回传。
            deliver(RESULT_CANCELED, null)
            return
        }
        val perms = item.permissions
        if (perms != null) {
            launched = true
            requestPermissions(perms, REQUEST_CODE)
            return
        }
        val inner = item.innerIntent
        if (inner == null) {
            deliver(RESULT_CANCELED, null)
            return
        }
        launched = true
        val ok = runCatching { startActivityForResult(inner, REQUEST_CODE) }.onFailure {
            Log.w(SystemHelperResultProxyActivity.TAG, "proxy startActivityForResult failed: $inner", it)
        }.isSuccess
        if (!ok) deliver(RESULT_CANCELED, null)
    }

    @Deprecated("Activity#onActivityResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_CODE) {
            @Suppress("DEPRECATION")
            super.onActivityResult(requestCode, resultCode, data)
            return
        }
        deliver(resultCode, data)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode != REQUEST_CODE) {
            @Suppress("DEPRECATION")
            super.onRequestPermissionsResult(requestCode, permissions, grantResults)
            return
        }
        // 与 ComponentActivity.onRequestPermissionsResult 喂给 ActivityResultRegistry 的数据格式一致，
        // RequestPermission / RequestMultiplePermissions 契约的 parseResult 靠这个 extra 解析授权结果。
        deliver(RESULT_OK, Intent().putExtra(EXTRA_PERMISSION_GRANT_RESULTS, grantResults))
    }

    override fun onDestroy() {
        // 还没回传就被销毁（用户返回键关掉选择器、系统回收等）：按取消回传，
        // 别让 Compose 的回调一直挂着、宿主浮窗一直停在隐身状态。
        if (!delivered && launched) deliver(RESULT_CANCELED, null)
        super.onDestroy()
    }

    private fun deliver(resultCode: Int, data: Intent?) {
        if (delivered) return
        delivered = true
        val item = pending ?: return
        pending = null
        Log.d(TAG, "deliver rc=${item.requestCode} resultCode=$resultCode")
        runCatching { item.registry.dispatchResult(item.requestCode, resultCode, data) }
        runCatching { item.onHostSuspendedChanged(false) }
        finishNoAnim()
    }

    private fun finishNoAnim() {
        if (!isFinishing) finish()
        runCatching {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    companion object {
        const val TAG = "VaporHelperOverlay"
        const val EXTRA_TOKEN = "studio.unl.vapor.assistant.extra.RESULT_TOKEN"
        private const val EXTRA_PERMISSION_GRANT_RESULTS =
            "androidx.activity.result.contract.extra.PERMISSION_GRANT_RESULTS"
        private const val REQUEST_CODE = 0x4845
    }
}