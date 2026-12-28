// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

enum class RootState {
    UNKNOWN,
    GRANTED,
    DENIED,
    TIMEOUT,
    UNAVAILABLE,
}

data class RootResult(
    val output: String,
    val exitCode: Int,
    val timedOut: Boolean,
    val error: String? = null,
)

/**
 * Root 访问：通过设备上实际的 su 可执行文件申请授权并执行命令。
 * 不同 Root 方案（Magisk / KernelSU / APatch / 传统 su）的 su 位置不同，
 * 这里按常见路径依次探测，只有真正拿到 uid=0 才判定为已授权。
 *
 * 检测结果会通过 [RootStateStore] 持久化：进程重启后先恢复上次状态，
 * 实际调用失败时再回写为未授权，避免「重启就变回未检测」。
 */
object RootAccess {
    /** 常见 su 路径；绝对路径会先检查是否可执行，最后再尝试 PATH 中的 su。 */
    private val KNOWN_SU_PATHS = listOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/su/bin/su",
        "/debug_ramdisk/su",
        "/product/bin/su",
        "/vendor/bin/su",
        "/data/adb/ksu/bin/su",
        "/data/adb/ap/bin/su",
        "/data/adb/magisk/su",
    )

    @Volatile
    private var cached: RootState = RootState.UNKNOWN

    @Volatile
    private var workingSu: String? = null

    @Volatile
    private var checkedAt: Long = 0L

    @Volatile
    private var store: RootStateStore? = null

    /** 应用启动时调用：恢复上次持久化的 Root 状态与 su 路径。 */
    fun bind(context: Context) {
        val created = RootStateStore(context)
        store = created
        if (cached == RootState.UNKNOWN && checkedAt == 0L) {
            val snapshot = created.load()
            cached = snapshot.state
            workingSu = snapshot.suPath
            checkedAt = snapshot.checkedAt
        }
    }

    fun cachedState(): RootState = cached

    /** 上次真正探测或调用回写状态的时间；0 表示尚未验证过。 */
    fun cachedCheckedAt(): Long = checkedAt

    /** 已授权时最近一次成功使用的 su 路径。 */
    fun suBinary(): String? = workingSu

    /** 按可用性排序的 su 候选路径（工作路径优先），供需要长期保持 su 子进程的调用方选择。 */
    fun suCandidates(): List<String> =
        listOfNotNull(workingSu) + resolveSuCandidates()

    /** 检测 Root 并申请授权；默认等待 30 秒以留出授权弹窗的操作时间。 */
    suspend fun check(timeoutSeconds: Long = 30L): RootState = withContext(Dispatchers.IO) {
        val result = probe(timeoutSeconds)
        record(result.first, result.second)
        result.first
    }

    suspend fun run(command: String, timeoutSeconds: Long = 15L): RootResult = withContext(Dispatchers.IO) {
        val candidates = buildList {
            workingSu?.let(::add)
            addAll(resolveSuCandidates())
        }.distinct()
        var lastError: String? = null
        var startedAny = false
        for (su in candidates) {
            val outcome = try {
                val process = ProcessBuilder(su, "-c", command).redirectErrorStream(true).start()
                startedAny = true
                val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
                if (!finished) {
                    process.destroyForcibly()
                    RootResult("", -1, timedOut = true)
                } else {
                    val text = process.inputStream.bufferedReader().use { it.readText() }
                    RootResult(text, process.exitValue(), timedOut = false)
                }
            } catch (error: Exception) {
                lastError = error.message ?: "无法启动 su"
                continue
            }
            if (outcome.timedOut) return@withContext outcome
            if (looksLikePermissionDenied(outcome)) {
                // su 能启动但授权已被撤销/拒绝：回写状态，避免缓存里残留假的「已授权」
                record(RootState.DENIED, null)
                return@withContext RootResult(outcome.output, outcome.exitCode, false, "未获得 Root 授权")
            }
            if (cached != RootState.GRANTED) record(RootState.GRANTED, su)
            return@withContext outcome
        }
        if (!startedAny) record(if (anySuBinaryExists()) RootState.DENIED else RootState.UNAVAILABLE, null)
        RootResult("", -1, timedOut = false, error = lastError ?: "系统中找不到可用的 su")
    }

    private fun looksLikePermissionDenied(outcome: RootResult): Boolean {
        if (outcome.exitCode == 0) return false
        val text = outcome.output.lowercase()
        return text.contains("permission denied") ||
            text.contains("not allowed") ||
            text.contains("denied") ||
            (text.contains("su:") && !text.contains("uid=0"))
    }

    /** 设备上是否存在可执行的 su（只看文件，不执行、不弹授权）。 */
    fun isSuPresent(): Boolean = anySuBinaryExists()

    private fun anySuBinaryExists(): Boolean =
        KNOWN_SU_PATHS.any { runCatching { File(it).exists() }.getOrDefault(false) }

    private fun record(state: RootState, suPath: String?) {
        cached = state
        if (state == RootState.GRANTED && !suPath.isNullOrBlank()) {
            workingSu = suPath
        } else if (state == RootState.DENIED || state == RootState.UNAVAILABLE) {
            workingSu = null
        }
        checkedAt = System.currentTimeMillis()
        store?.save(RootSnapshot(state = cached, suPath = workingSu, checkedAt = checkedAt))
    }

    private fun resolveSuCandidates(): List<String> {
        val list = ArrayList<String>()
        val seenTargets = HashSet<String>()
        // 传统 su、Magisk、KernelSU、APatch 等的实际位置（符号链接指向同一文件时只留一个，避免重复弹窗）。
        for (path in KNOWN_SU_PATHS) {
            val file = File(path)
            if (runCatching { file.canExecute() }.getOrDefault(false)) {
                val identity = runCatching { file.canonicalPath }.getOrDefault(path)
                if (seenTargets.add(identity)) list += path
            }
        }
        list += "su"
        return list
    }

    /** 依次尝试所有 su 候选：某一个失败或超时也继续试下一个，直到拿到 uid=0。 */
    private fun probe(timeoutSeconds: Long): Pair<RootState, String?> {
        var anyStarted = false
        var sawTimeout = false
        for (su in resolveSuCandidates()) {
            val process = try {
                ProcessBuilder(su, "-c", "id").redirectErrorStream(true).start()
            } catch (error: Exception) {
                continue
            }
            anyStarted = true
            val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                sawTimeout = true
                continue
            }
            val output = process.inputStream.bufferedReader().use { it.readText() }
            if (process.exitValue() == 0 && output.contains("uid=0")) {
                return RootState.GRANTED to su
            }
        }
        return when {
            sawTimeout -> RootState.TIMEOUT to null
            anyStarted -> RootState.DENIED to null
            else -> RootState.UNAVAILABLE to null
        }
    }
}