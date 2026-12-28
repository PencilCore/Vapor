// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.chat

import com.pencilcore.vapor.data.DeliveredFileRecord

const val DELIVERED_KIND_IMAGE = "image"
const val DELIVERED_KIND_FILE = "file"

/**
 * 模型通过 deliver_files 交付给用户的一个文件或图片（界面层模型）。
 * - 图片（kind = image）：聊天里铺满正文宽度预览，点击整屏查看（可保存到相册）；
 * - 文件（kind = file）：聊天里展示为文件卡片（图标 + 文件名 + 「扩展名 · 大小」），点开可选用其他应用打开或分享；
 * - localPath 指向应用私有交付目录 files/delivered/<id>/<name> 里的副本，原始产物被改动 / 删除也不影响已交付内容。
 */
data class DeliveredFile(
    val id: String,
    val kind: String,
    val name: String,
    val mimeType: String = "application/octet-stream",
    val sizeBytes: Long = 0L,
    val localPath: String = "",
    /** 模型给出（规范化后）的来源路径，仅用于排查。 */
    val sourcePath: String = "",
    val width: Int = 0,
    val height: Int = 0,
) {
    val isImage: Boolean get() = kind == DELIVERED_KIND_IMAGE

    /** 文件卡片与详情弹层的副标题：扩展名 + 大小，如「DOCX · 24.5 KB」「PNG · 1.2 MB」。 */
    val subtitle: String
        get() {
            val ext = name.substringAfterLast('.', "").uppercase()
            val label = ext.ifBlank { "FILE" }
            return "$label · ${formatAttachmentSize(sizeBytes)}"
        }
}

internal fun DeliveredFile.toRecord(): DeliveredFileRecord = DeliveredFileRecord(
    id = id,
    kind = kind,
    name = name,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    localPath = localPath,
    sourcePath = sourcePath,
    width = width,
    height = height,
)

internal fun DeliveredFileRecord.toUi(): DeliveredFile = DeliveredFile(
    id = id,
    kind = kind,
    name = name,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    localPath = localPath,
    sourcePath = sourcePath,
    width = width,
    height = height,
)

/** 把一次工具结果里交付的文件合并进消息已有的列表（同 id 覆盖、其余按到达顺序追加）。 */
internal fun mergeDeliveredFiles(existing: List<DeliveredFile>, incoming: List<DeliveredFile>): List<DeliveredFile> {
    if (incoming.isEmpty()) return existing
    val result = existing.toMutableList()
    for (file in incoming) {
        val index = result.indexOfFirst { it.id == file.id }
        if (index >= 0) result[index] = file else result += file
    }
    return result
}