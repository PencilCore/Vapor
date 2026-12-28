// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.resources

/**
 * 资源分组：设置 → 资源管理 按分组展示所有「按需下载、保存在本机」的模型资源。
 * 以后新增模型（如视觉模型）只要在对应分组里加一项 [ResourceSpec]，下载 / 校验 / 删除 / 占用统计都会自动复用。
 */
enum class ResourceGroup(val label: String) {
    OCR("文字识别"),
    VOICE("离线语音"),
}

/**
 * 资源里的一个文件。所有下载线路（国内镜像、官方原站）都必须是逐字节相同的文件，
 * 下载完成后按 [sizeBytes] 与 [sha256] 校验，不一致就换下一条线路。
 */
data class ResourceFile(
    val name: String,
    val sizeBytes: Long,
    val sha256: String,
    val urls: List<String>,
)

/**
 * 一个可单独下载的本地模型资源。
 * - [dirName] 是 filesDir / cacheDir 下的分类目录名；语音模型沿用 `voice-models`，已下载的几百 MB 模型无需迁移；
 * - [usage] 说明这个资源被哪些功能使用（资源管理页副标题）。
 */
data class ResourceSpec(
    val id: String,
    val group: ResourceGroup,
    val kindLabel: String,
    val title: String,
    val subtitle: String,
    val sizeLabel: String,
    val approxBytes: Long,
    val files: List<ResourceFile>,
    /** 安装完成后必须存在且大小正确的文件（相对资源目录）。 */
    val requiredFiles: List<String>,
    val dirName: String,
    val usage: String,
)

/** 递归统计目录占用的字节数（资源管理展示占用空间用）。 */
fun dirSize(dir: java.io.File): Long {
    if (!dir.exists()) return 0L
    var total = 0L
    dir.walkTopDown().forEach { file -> if (file.isFile) total += file.length() }
    return total
}