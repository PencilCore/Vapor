// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import studio.unl.vapor.i18n.VaporI18n
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filter

/** 把文本写入系统剪贴板；空白文本直接忽略，返回是否写入成功。 */
internal fun Context.copyToClipboard(text: String): Boolean {
    if (text.isBlank()) return false
    val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
    val ok = runCatching {
        clipboard.setPrimaryClip(ClipData.newPlainText("vapor", text))
    }.isSuccess
    // Android 13 起系统自己会弹出剪贴板预览，更早的系统补一条轻提示。
    if (ok && Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(this, VaporI18n.localize("已复制"), Toast.LENGTH_SHORT).show()
    }
    return ok
}

/** 调起系统分享面板把文本分享给其它应用；空白文本直接忽略，返回是否成功唤起。 */
internal fun Context.shareText(text: String, chooserTitle: String = "分享文本"): Boolean {
    if (text.isBlank()) return false
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_TEXT, text)
    }
    val chooser = Intent.createChooser(send, chooserTitle)
    if (this !is Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    return runCatching { startActivity(chooser) }.isSuccess
}

/** 允许交给系统打开的外链协议：网页、邮件、电话；其它协议（javascript:、file:、intent: 等）一律忽略。 */
private val OpenableLinkSchemes = setOf("http", "https", "mailto", "tel")
private val LinkSchemePattern = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")

/**
 * 把模型输出里的链接整理成可交给系统打开的形式：
 * - 已带协议（http/https/mailto/tel）的原样保留；
 * - 省略协议的（如 `example.com/a`）补上 `https://`；
 * - 其它协议或空串返回 null，不交给系统。
 */
internal fun normalizeExternalUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return null
    val candidate = if (LinkSchemePattern.containsMatchIn(trimmed)) trimmed else "https://$trimmed"
    val scheme = candidate.substringBefore(':', "").lowercase()
    if (scheme !in OpenableLinkSchemes) return null
    return candidate
}

/**
 * 用系统默认浏览器（或邮件 / 拨号应用）打开外部链接。
 * 走隐式 ACTION_VIEW，由系统按用户的默认应用设置分发；没有可处理的应用时轻提示并返回 false。
 */
internal fun Context.openExternalUrl(rawUrl: String): Boolean {
    val url = normalizeExternalUrl(rawUrl) ?: return false
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    val opened = runCatching { startActivity(intent) }.isSuccess
    if (!opened) {
        Toast.makeText(this, VaporI18n.localize("没有可以打开链接的应用"), Toast.LENGTH_SHORT).show()
    }
    return opened
}

/**
 * 复制按钮的短暂反馈：调用 [trigger] 后 [show] 变为 true，[durationMs] 后自动复位。
 * 连续点击会重新计时。
 */
@Stable
internal class CopiedFlag {
    var show by mutableStateOf(false)
        private set

    var tick by mutableIntStateOf(0)
        private set

    fun trigger() {
        tick += 1
    }

    internal fun setVisible(visible: Boolean) {
        show = visible
    }
}

@Composable
internal fun rememberCopiedFlag(durationMs: Long = 1400L): CopiedFlag {
    val flag = remember { CopiedFlag() }
    LaunchedEffect(flag) {
        snapshotFlow { flag.tick }
            .filter { it > 0 }
            .collect { tick ->
                flag.setVisible(true)
                delay(durationMs)
                if (flag.tick == tick) flag.setVisible(false)
            }
    }
    return flag
}