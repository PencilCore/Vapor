// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.data.AttachmentRecord

const val ATTACHMENT_KIND_IMAGE = "image"
const val ATTACHMENT_KIND_FILE = "file"

/**
 * 用户附加到一条消息的图片或文件（界面层模型）。
 * - 图片：localPath 指向私有目录里重新编码后的 JPEG/PNG 副本，发送时读成 base64 交给视觉模型；
 * - 文件（文本 / 代码 / docx 抽取 / PDF 逐页渲染）：文本类 localPath 指向抽取出的 UTF-8 纯文本，
 *   PDF 每一页是一条 [ATTACHMENT_KIND_IMAGE] 附件。
 */
data class ChatAttachment(
    val id: String,
    val kind: String,
    val name: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    /** Canonical copy stored under files/attachments/<id>/original.<ext>; empty for legacy records. */
    val originalPath: String = "",
    val textChars: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
) {
    val isImage: Boolean get() = kind == ATTACHMENT_KIND_IMAGE
    val isFile: Boolean get() = kind == ATTACHMENT_KIND_FILE

    /** All files owned by this attachment, used for cleanup/pruning. */
    val storagePaths: List<String>
        get() = listOf(localPath, originalPath).filter { it.isNotBlank() }.distinct()

    /** 输入框上方小标签里的副标题，如「图片 · 1024×768」「文档 · 1.2 万字」。 */
    val summary: String
        get() = when {
            isImage && width > 0 && height > 0 -> "$width×$height"
            isImage -> formatAttachmentSize(sizeBytes)
            isFile && textChars > 0 -> "${textChars} 字"
            else -> formatAttachmentSize(sizeBytes)
        }
}

fun formatAttachmentSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

internal fun ChatAttachment.toRecord(): AttachmentRecord = AttachmentRecord(
    id = id,
    kind = kind,
    name = name,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    localPath = localPath,
    originalPath = originalPath,
    textChars = textChars,
    width = width,
    height = height,
)

internal fun AttachmentRecord.toUi(): ChatAttachment = ChatAttachment(
    id = id,
    kind = kind,
    name = name,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    localPath = localPath,
    originalPath = originalPath,
    textChars = textChars,
    width = width,
    height = height,
)