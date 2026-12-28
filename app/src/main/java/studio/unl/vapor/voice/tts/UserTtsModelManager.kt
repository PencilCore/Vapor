// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.voice.tts

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * 用户自行导入的 TTS 模型管理：
 * - 目录：`filesDir/tts/models/<user-tts-xxx>/`，索引：`filesDir/tts/models/index.json`
 * - 支持导入模型包 ZIP（内含 model.json 或直接是模型文件）与整文件夹
 * - 模型权重完全由用户提供，Vapor 不随包分发任何角色声音
 */
class UserTtsModelManager(context: Context) {
    private val appContext = context.applicationContext
    private val resolver: ContentResolver get() = appContext.contentResolver
    private val rootDir = File(appContext.filesDir, "tts/models")
    private val indexFile = File(rootDir, TtsModelPackage.INDEX_NAME)
    private val _models = MutableStateFlow<List<ImportedTtsModel>>(emptyList())
    val models: StateFlow<List<ImportedTtsModel>> = _models.asStateFlow()

    init {
        reload()
    }

    fun reload() {
        val index = runCatching {
            if (indexFile.isFile) TtsModelPackage.JSON.decodeFromString(TtsModelIndex.serializer(), indexFile.readText(Charsets.UTF_8))
            else TtsModelIndex()
        }.getOrDefault(TtsModelIndex())
        // 只保留目录仍然存在的记录，避免用户手动清理文件后留下幽灵条目。
        _models.value = index.models.filter { File(rootDir, it.relativeDir).isDirectory }
    }

    fun byId(modelId: String?): ImportedTtsModel? =
        if (modelId == null) null else _models.value.firstOrNull { it.relativeDir == modelId }

    fun dirOf(model: ImportedTtsModel): File = File(rootDir, model.relativeDir)

    /** 导入模型包 ZIP（model.json 可位于压缩包根目录或唯一顶层目录）。 */
    suspend fun importZip(uri: Uri): Result<ImportedTtsModel> = withContext(Dispatchers.IO) {
        runCatching {
            val staging = newStagingDir()
            try {
                val contentDir = File(staging, "content").apply { mkdirs() }
                resolver.openInputStream(uri)?.use { input ->
                    extractZip(ZipInputStream(BufferedInputStream(input)), contentDir)
                } ?: throw IllegalStateException("无法读取所选文件")
                toImported(findContentRoot(contentDir), staging, "ZIP 模型包")
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /** 导入整个模型文件夹（SAF 目录选择）。 */
    suspend fun importFolder(treeUri: Uri): Result<ImportedTtsModel> = withContext(Dispatchers.IO) {
        runCatching {
            val staging = newStagingDir()
            try {
                val contentDir = File(staging, "content").apply { mkdirs() }
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                val rootDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId)
                val counter = intArrayOf(0)
                copyDocumentTree(treeUri, rootDocUri, contentDir, depth = 0, counter = counter)
                if (counter[0] == 0) throw IllegalStateException("所选文件夹是空的")
                toImported(findContentRoot(contentDir), staging, "模型文件夹")
            } finally {
                staging.deleteRecursively()
            }
        }
    }

    /** 删除一个已导入模型（同步删除索引记录与磁盘目录）。 */
    suspend fun delete(modelId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val record = byId(modelId) ?: error("找不到模型「$modelId」")
            val dir = dirOf(record)
            if (dir.exists() && !dir.deleteRecursively()) error("删除模型文件失败")
            rewriteIndex(_models.value.filter { it.relativeDir != modelId })
        }
    }

    private fun newStagingDir(): File {
        rootDir.mkdirs()
        return File(rootDir, ".staging-" + UUID.randomUUID().toString().take(8)).apply { mkdirs() }
    }

    /** ZIP 可能把模型打在一个顶层目录里：优先找含 model.json 的目录，其次找直接含模型文件的目录。 */
    private fun findContentRoot(dir: File): File {
        if (dir.listFiles().orEmpty().any { it.isFile && it.name.equals(TtsModelPackage.MANIFEST_NAME, true) }) return dir
        val subDirs = dir.listFiles().orEmpty().filter { it.isDirectory }
        subDirs.firstOrNull { sub ->
            sub.listFiles().orEmpty().any { it.name.equals(TtsModelPackage.MANIFEST_NAME, true) }
        }?.let { return it }
        subDirs.firstOrNull { looksLikeModelDir(it) }?.let { return it }
        if (looksLikeModelDir(dir)) return dir
        return dir
    }

    private fun looksLikeModelDir(dir: File): Boolean = dir.listFiles().orEmpty().any {
        it.isFile && (it.extension.lowercase() in setOf("onnx", "safetensors", "pth") || it.name == "voices.bin")
    }

    private fun toImported(contentRoot: File, staging: File, sourceLabel: String): ImportedTtsModel {
        val (info, validation) = buildPackage(contentRoot)
        if (!validation.valid) {
            throw IllegalStateException(validation.errors.joinToString("；").ifBlank { "模型包校验失败" })
        }
        rootDir.mkdirs()
        val existingIds = _models.value.map { it.relativeDir }.toSet()
        var relativeDir = TtsModelPackage.USER_TTS_PREFIX + TtsModelPackage.safeId(info.id)
        if (relativeDir in existingIds || File(rootDir, relativeDir).exists()) {
            throw IllegalStateException("已经导入过同名模型「${info.name}」，请先删除旧模型再导入")
        }
        val target = File(rootDir, relativeDir)
        if (!contentRoot.renameTo(target)) {
            // renameTo 在部分文件系统上跨目录可能失败，退回复制。
            contentRoot.copyRecursively(target, overwrite = false)
        }
        // 把补全后的清单写回模型目录，方便以后导出、迁移或人工检查。
        File(target, TtsModelPackage.MANIFEST_NAME).writeText(
            TtsModelPackage.JSON.encodeToString(TtsModelPackage.serializer(), info),
            Charsets.UTF_8,
        )
        val record = ImportedTtsModel(
            packageInfo = info,
            relativeDir = relativeDir,
            importedAtMs = System.currentTimeMillis(),
            sizeBytes = dirSize(target),
        )
        rewriteIndex(_models.value + record)
        return record
    }

    private fun buildPackage(dir: File): Pair<TtsModelPackage, TtsImportValidation> {
        val manifestFile = dir.listFiles().orEmpty()
            .firstOrNull { it.isFile && it.name.equals(TtsModelPackage.MANIFEST_NAME, true) }
        val declared = manifestFile?.let { TtsModelPackage.parse(it) }
        val onnxFiles = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("onnx", true) }
        val hasVoicesBin = File(dir, "voices.bin").isFile
        val safetensors = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("safetensors", true) }
        val pthFiles = dir.listFiles().orEmpty().filter { it.isFile && it.extension.equals("pth", true) }

        val inferredModelFile = when {
            declared?.modelFile?.isNotBlank() == true -> declared.modelFile
            onnxFiles.any { it.name == "model.onnx" } -> "model.onnx"
            onnxFiles.size == 1 -> onnxFiles.first().name
            onnxFiles.isNotEmpty() -> onnxFiles.maxByOrNull { it.length() }?.name.orEmpty()
            else -> ""
        }
        val inferredEngine = when {
            hasVoicesBin -> TtsModelPackage.ENGINE_SHERPA_KOKORO
            safetensors.isNotEmpty() && File(dir, "style_vectors.npy").isFile -> TtsModelPackage.ENGINE_STYLE_BERT_VITS2
            safetensors.isNotEmpty() -> TtsModelPackage.ENGINE_BERT_VITS2
            pthFiles.isNotEmpty() && onnxFiles.isEmpty() -> TtsModelPackage.ENGINE_BERT_VITS2
            onnxFiles.isNotEmpty() && File(dir, "tokens.txt").isFile -> TtsModelPackage.ENGINE_SHERPA_VITS
            onnxFiles.isNotEmpty() -> TtsModelPackage.ENGINE_PIPER
            else -> TtsModelPackage.ENGINE_CUSTOM
        }
        val fallbackName = dir.name.ifBlank { "未命名模型" }
        val baseName = declared?.name?.takeIf { it.isNotBlank() } ?: fallbackName
        val baseId = declared?.id?.takeIf { it.isNotBlank() } ?: TtsModelPackage.safeId(baseName)
        val info = (declared ?: TtsModelPackage(id = baseId, name = baseName)).copy(
            id = baseId,
            name = baseName,
            engine = declared?.engine?.takeIf { it.isNotBlank() && it != TtsModelPackage.ENGINE_CUSTOM } ?: inferredEngine,
            format = declared?.format?.takeIf { it.isNotBlank() && it != TtsModelPackage.FORMAT_UNKNOWN } ?: when {
                onnxFiles.isNotEmpty() -> TtsModelPackage.FORMAT_ONNX
                safetensors.isNotEmpty() -> TtsModelPackage.FORMAT_SAFETENSORS
                pthFiles.isNotEmpty() -> TtsModelPackage.FORMAT_PTH
                else -> TtsModelPackage.FORMAT_DIR
            },
            modelFile = inferredModelFile,
            tokensFile = declared?.tokensFile?.takeIf { it.isNotBlank() } ?: "tokens.txt",
            lexiconFile = declared?.lexiconFile?.takeIf { it.isNotBlank() } ?: "lexicon.txt",
        )
        val warnings = mutableListOf<String>()
        val errors = mutableListOf<String>()
        when (info.engine) {
            TtsModelPackage.ENGINE_STYLE_BERT_VITS2, TtsModelPackage.ENGINE_BERT_VITS2 -> {
                if (safetensors.isEmpty() && pthFiles.isEmpty()) {
                    errors += "模型包声明为 ${info.engine}，但没有找到 .safetensors 或 .pth 权重"
                }
                warnings += "该模型包是 Bert-VITS2 / Style-Bert-VITS2 权重，需在 PC 端由 AGPL 服务加载；在 Vapor 中仅保存清单，朗读请配置远端服务地址"
            }
            TtsModelPackage.ENGINE_SHERPA_KOKORO -> {
                if (!hasVoicesBin) errors += "Kokoro 模型包缺少 voices.bin"
                if (onnxFiles.isEmpty()) errors += "Kokoro 模型包缺少 .onnx 模型"
                if (!File(dir, info.tokensFile).isFile) errors += "Kokoro 模型包缺少 ${info.tokensFile}"
            }
            else -> {
                val modelFile = File(dir, info.modelFile)
                if (info.modelFile.isBlank() || !modelFile.isFile) errors += "缺少 ONNX 模型文件"
                if (!File(dir, info.tokensFile).isFile) errors += "缺少 ${info.tokensFile}（Sherpa-ONNX / Piper 推理必需）"
                val lexicon = File(dir, info.lexiconFile)
                if (!lexicon.isFile && !File(dir, "lexicon.txt").isFile) {
                    warnings += "未找到 lexicon.txt：英文/日文可用，中文可能需要附带词典"
                }
            }
        }
        if (info.license.isBlank()) warnings += "模型清单没有填写许可证字段，请自行确认模型权重与角色声音的授权"
        // 自动统计音色数量（若清单未写 speakers）。
        val speakerCount = info.speakers.maxOfOrNull { it.id + 1 } ?: 0
        val finalInfo = if (info.speakerCount == 0 && speakerCount > 0) info.copy(speakerCount = speakerCount) else info
        return finalInfo to TtsImportValidation(errors.isEmpty(), errors, warnings)
    }

    private fun rewriteIndex(models: List<ImportedTtsModel>) {
        rootDir.mkdirs()
        val index = TtsModelIndex(models = models)
        indexFile.writeText(TtsModelPackage.JSON.encodeToString(TtsModelIndex.serializer(), index), Charsets.UTF_8)
        _models.value = models
    }

    private fun extractZip(input: ZipInputStream, destDir: File) {
        var totalBytes = 0L
        var entries = 0
        val canonicalDest = destDir.canonicalFile
        while (true) {
            val entry = input.nextEntry ?: break
            entries += 1
            if (entries > MAX_ZIP_ENTRIES) throw IllegalStateException("压缩包文件数量过多，已中止导入")
            val rawName = entry.name.replace('\\', '/')
            if (rawName.startsWith("/") || rawName.contains("..") || rawName.contains(":")) {
                throw IllegalStateException("压缩包包含不安全路径：${entry.name}")
            }
            val outFile = File(canonicalDest, rawName)
            if (!outFile.canonicalPath.startsWith(canonicalDest.path)) {
                throw IllegalStateException("压缩包包含非法路径：${entry.name}")
            }
            if (entry.isDirectory) {
                outFile.mkdirs()
            } else {
                outFile.parentFile?.mkdirs()
                FileOutputStream(outFile).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        totalBytes += n
                        if (totalBytes > MAX_ZIP_BYTES) throw IllegalStateException("模型包超过 2 GB，已中止导入")
                        out.write(buf, 0, n)
                    }
                }
            }
            input.closeEntry()
        }
        if (entries == 0) throw IllegalStateException("压缩包是空的")
    }

    private fun copyDocumentTree(treeUri: Uri, docUri: Uri, destDir: File, depth: Int, counter: IntArray) {
        if (depth > MAX_FOLDER_DEPTH) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri,
            DocumentsContract.getDocumentId(docUri),
        )
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                counter[0] += 1
                if (counter[0] > MAX_ZIP_ENTRIES) throw IllegalStateException("文件夹内文件数量过多，已中止导入")
                val docId = cursor.getString(0)
                val name = (cursor.getString(1) ?: continue).replace('/', '_')
                val mime = cursor.getString(2).orEmpty()
                val childUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                    val sub = File(destDir, name).apply { mkdirs() }
                    copyDocumentTree(treeUri, childUri, sub, depth + 1, counter)
                } else {
                    val target = File(destDir, name)
                    resolver.openInputStream(childUri)?.use { input ->
                        FileOutputStream(target).use { out -> input.copyTo(out, 64 * 1024) }
                    }
                }
            }
        }
    }

    private fun dirSize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    companion object {
        private const val MAX_ZIP_ENTRIES = 20_000
        private const val MAX_ZIP_BYTES = 2L * 1024 * 1024 * 1024
        private const val MAX_FOLDER_DEPTH = 8
    }
}