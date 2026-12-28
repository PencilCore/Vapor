// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import android.content.Intent
import android.net.Uri
import android.os.Build

/**
 * 系统分享（ACTION_SEND / ACTION_SEND_MULTIPLE）带进来的内容：
 * [uris] 是分享的文件（按分享方给出的顺序去重），[text] 是分享的文字（网页链接、文本片段等，空串视为没有）。
 */
data class SharedPayload(
    val uris: List<Uri> = emptyList(),
    val text: String? = null,
) {
    val isEmpty: Boolean get() = uris.isEmpty() && text == null
}

/**
 * 解析系统分享 Intent：
 * - ACTION_SEND：EXTRA_STREAM 是单个 Uri；
 * - ACTION_SEND_MULTIPLE：EXTRA_STREAM 是 Uri 列表（个别分享方仍只塞单个 Uri，按单个兜底）；
 * - 部分分享方只把流放在 clipData 里，两处都收并按 Uri 去重；
 * - EXTRA_TEXT：去掉首尾空白后的分享文字。
 * 不是分享 action 或没有内容时返回空 [SharedPayload]。
 */
fun Intent.parseSharedPayload(): SharedPayload {
    if (action != Intent.ACTION_SEND && action != Intent.ACTION_SEND_MULTIPLE) return SharedPayload()
    val uris = ArrayList<Uri>()
    uris += extraStreamUris()
    clipData?.let { clip ->
        for (index in 0 until clip.itemCount) {
            clip.getItemAt(index)?.uri?.let { uris += it }
        }
    }
    val text = normalizeSharedText(getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString())
    return SharedPayload(uris.distinct(), text)
}

@Suppress("DEPRECATION")
private fun Intent.extraStreamUris(): List<Uri> {
    val out = ArrayList<Uri>()
    // EXTRA_STREAM 按 action 约定是单个 Uri 或 ArrayList<Uri>；两种都试一次（取错类型时系统返回 null /
    // 抛类型异常，被 runCatching 吞掉），兼容把单个 Uri 塞进 SEND_MULTIPLE 的分享方。
    runCatching {
        val single = if (Build.VERSION.SDK_INT >= 33) {
            getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        }
        if (single != null) out += single
    }
    runCatching {
        val list = if (Build.VERSION.SDK_INT >= 33) {
            getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        }
        list?.filterNotNull()?.forEach { uri -> if (uri !in out) out += uri }
    }
    return out
}

/** 分享文字去掉首尾空白，空白串视为没有；中间的换行与缩进保持原样。 */
internal fun normalizeSharedText(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }
