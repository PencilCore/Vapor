// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import studio.unl.vapor.voice.sha256Hex

enum class LinuxSandboxPhase { NOT_INSTALLED, INSTALLING, READY }

enum class LinuxInstallStage(val label: String, val detail: String) {
    DOWNLOAD("下载 Ubuntu 基础镜像", "从所选镜像站下载 Ubuntu Base 24.04.5（arm64）"),
    EXTRACT("解压 rootfs", "把基础镜像解包到应用私有目录"),
    CONFIGURE("配置环境与软件源", "写入 DNS、apt 源、profile 与工作目录"),
    TOOLS("安装常用环境", "apt 安装 git、Python、Node.js、curl 等"),
    CHECK("环境检查", "在沙盒内验证系统与工具版本"),
    DONE("完成", "已接入工作台终端"),
}

data class LinuxMirrorOption(
    val mirror: LinuxMirror,
    val latencyMs: Long? = null,
    val probing: Boolean = false,
    val error: String? = null,
)

data class LinuxSandboxState(
    val phase: LinuxSandboxPhase = LinuxSandboxPhase.NOT_INSTALLED,
    val running: Boolean = false,
    val paused: Boolean = false,
    val resetting: Boolean = false,
    val checking: Boolean = false,
    val stage: LinuxInstallStage? = null,
    val completedStages: Set<LinuxInstallStage> = emptySet(),
    val stageProgress: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = LinuxSandboxSpec.BASE_BYTES,
    val speedBytesPerSec: Long = 0L,
    val resumedFrom: Long = 0L,
    val selectedMirrorId: String? = null,
    val mirrors: List<LinuxMirrorOption> = LinuxSandboxSpec.MIRRORS.map { LinuxMirrorOption(it) },
    val probing: Boolean = false,
    val logLines: List<String> = emptyList(),
    val checks: List<LinuxCheckItem> = emptyList(),
    val infoLine: String = "",
    val baseReady: Boolean = false,
    val error: String? = null,
    val sandboxSizeBytes: Long = 0L,
) {
    val ready: Boolean get() = phase == LinuxSandboxPhase.READY
    val selectedMirror: LinuxMirror?
        get() = LinuxSandboxSpec.mirrorById(selectedMirrorId) ?: mirrors.firstOrNull()?.mirror
    val hasPartialDownload: Boolean get() = !ready && !baseReady && downloadedBytes > 0L
}

internal class LinuxSetupException(message: String) : Exception(message)

/**
 * Linux 沙盒控制器（进程内单例）：
 * - 管理 Ubuntu Base rootfs 的镜像探测、断点续传下载、解压、环境配置、常用组件安装与自检；
 * - 安装状态写入 `filesDir/linux/ubuntu`（`.part` / `.vapor-linux-base` / `.vapor-linux-ready`），
 *   进程重启后自动恢复断点与已完成阶段；
 * - 就绪后为工作台「Linux 沙盒」终端提供 proot 启动环境。
 */
class LinuxSandboxController private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val paths = LinuxSandboxPaths(appContext.filesDir, appContext.cacheDir)
    private val nativeDir = File(appContext.applicationInfo.nativeLibraryDir)
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val http = LinuxRootfsDownloader.defaultClient()
    private val downloader = LinuxRootfsDownloader(http)
    private val probeClient = LinuxMirrorProber.probeClient()

    private val _state = MutableStateFlow(loadInitialState())
    val state: StateFlow<LinuxSandboxState> = _state.asStateFlow()

    private var installJob: Job? = null
    private var probeJob: Job? = null
    private var checkJob: Job? = null
    @Volatile
    private var pauseRequested = false
    /** 已创建的 Linux 终端 shell 释放回调：重装/删除 rootfs 前先让各会话的 proot 进程退出。 */
    private val shellReleasers = CopyOnWriteArrayList<() -> Unit>()

    /** 工作台各会话创建 Linux 终端时登记，重装前统一释放，避免旧 proot 进程仍持有已删除的 rootfs。 */
    fun registerShellReleaser(releaser: () -> Unit) {
        if (releaser !in shellReleasers) shellReleasers += releaser
    }

    init {
        if (_state.value.ready) {
            scope.launch {
                val size = dirSize(paths.rootfs)
                _state.update { it.copy(sandboxSizeBytes = size) }
            }
        }
    }

    // ───────────── 状态恢复 ─────────────

    private fun loadInitialState(): LinuxSandboxState {
        val savedMirror = prefs.getString(KEY_SELECTED_MIRROR, null)?.takeIf { LinuxSandboxSpec.mirrorById(it) != null }
        val base = LinuxSandboxState(selectedMirrorId = savedMirror ?: LinuxSandboxSpec.MIRRORS.first().id)
        if (paths.readyMarker.isFile && paths.rootfs.isDirectory) {
            val parsed = readInfo(paths.rootfs)
            return base.copy(
                phase = LinuxSandboxPhase.READY,
                stage = LinuxInstallStage.DONE,
                completedStages = LinuxInstallStage.entries.toSet(),
                stageProgress = 1f,
                downloadedBytes = LinuxSandboxSpec.BASE_BYTES,
                totalBytes = LinuxSandboxSpec.BASE_BYTES,
                baseReady = true,
                checks = parsed.first,
                infoLine = parsed.second,
                logLines = listOf("Ubuntu 24.04.5 LTS 已就绪"),
            )
        }
        if (paths.baseMarker.isFile && paths.rootfs.isDirectory) {
            return base.copy(
                baseReady = true,
                downloadedBytes = LinuxSandboxSpec.BASE_BYTES,
                totalBytes = LinuxSandboxSpec.BASE_BYTES,
                completedStages = setOf(LinuxInstallStage.DOWNLOAD, LinuxInstallStage.EXTRACT, LinuxInstallStage.CONFIGURE),
                logLines = listOf("基础 rootfs 已解压，继续安装常用环境"),
            )
        }
        val partial = if (paths.partFile.isFile) paths.partFile.length().coerceIn(0L, LinuxSandboxSpec.BASE_BYTES) else 0L
        return base.copy(
            downloadedBytes = partial,
            resumedFrom = partial,
            logLines = if (partial > 0L) {
                listOf("发现未完成的下载（${formatBytes(partial)} / ${formatBytes(LinuxSandboxSpec.BASE_BYTES)}），可继续断点续传")
            } else {
                emptyList()
            },
        )
    }

    private fun readInfo(rootfs: File): Pair<List<LinuxCheckItem>, String> {
        val checks = mutableListOf<LinuxCheckItem>()
        var infoLine = ""
        runCatching {
            val file = File(rootfs, LinuxSandboxPaths.INFO_FILE)
            if (!file.isFile) return@runCatching
            file.readLines().forEach { raw ->
                when {
                    raw.startsWith("info=") -> infoLine = raw.removePrefix("info=")
                    raw.startsWith("check=") -> {
                        val parts = raw.removePrefix("check=").split('|')
                        if (parts.size >= 3) checks += LinuxCheckItem(parts[0], parts[1], parts[2] == "1")
                    }
                }
            }
        }
        if (infoLine.isBlank()) {
            val os = checks.firstOrNull { it.name == "系统" }?.value ?: LinuxSandboxSpec.DISTRO_LABEL
            infoLine = os
        }
        return checks to infoLine
    }

    // ───────────── 镜像测速与选择 ─────────────

    /** 并行测量所有镜像源的延迟，按延迟从低到高排序；首次自动选择最快的镜像。 */
    fun probeMirrors() {
        if (_state.value.ready || probeJob?.isActive == true) return
        _state.update { st ->
            st.copy(
                probing = true,
                mirrors = st.mirrors.map { it.copy(probing = true, error = null) },
            )
        }
        probeJob = scope.launch {
            val results = runCatching { LinuxMirrorProber.probeAll(client = probeClient) }.getOrNull()
            if (results == null) {
                _state.update { st -> st.copy(probing = false, mirrors = st.mirrors.map { it.copy(probing = false, error = "测速失败") }) }
                return@launch
            }
            val sorted = LinuxMirrorProber.orderByLatency(results)
            _state.update { st ->
                val options = sorted.map { p -> LinuxMirrorOption(p.mirror, p.latencyMs, false, p.error) }
                val previous = st.selectedMirrorId
                val previousStillGood = options.firstOrNull { it.mirror.id == previous && it.latencyMs != null }
                val fastest = options.firstOrNull { it.latencyMs != null }
                val chosen = previousStillGood?.mirror?.id ?: fastest?.mirror?.id ?: previous
                st.copy(mirrors = options, probing = false, selectedMirrorId = chosen)
            }
            _state.value.selectedMirrorId?.let { saveSelectedMirror(it) }
        }
    }

    fun selectMirror(mirrorId: String) {
        if (_state.value.running) return
        if (LinuxSandboxSpec.mirrorById(mirrorId) == null) return
        _state.update { it.copy(selectedMirrorId = mirrorId) }
        saveSelectedMirror(mirrorId)
    }

    private fun saveSelectedMirror(id: String) {
        runCatching { prefs.edit().putString(KEY_SELECTED_MIRROR, id).apply() }
    }

    /** 下载顺序：用户所选镜像优先，其余按已测延迟从低到高，最后是其余内置镜像。 */
    private fun orderedMirrors(): List<LinuxMirror> {
        val st = _state.value
        val list = st.mirrors.map { it.mirror }.toMutableList()
        LinuxSandboxSpec.MIRRORS.forEach { if (it !in list) list += it }
        val selected = LinuxSandboxSpec.mirrorById(st.selectedMirrorId)
        if (selected != null) {
            list.remove(selected)
            list.add(0, selected)
        }
        return list
    }

    // ───────────── 安装 / 暂停 / 重装 ─────────────

    fun startInstall() {
        val st = _state.value
        if (st.ready || st.running || st.resetting) return
        pauseRequested = false
        _state.update {
            it.copy(
                phase = LinuxSandboxPhase.INSTALLING,
                running = true,
                paused = false,
                error = null,
                speedBytesPerSec = 0L,
                completedStages = if (it.baseReady) {
                    setOf(LinuxInstallStage.DOWNLOAD, LinuxInstallStage.EXTRACT, LinuxInstallStage.CONFIGURE)
                } else {
                    emptySet()
                },
                logLines = emptyList(),
            )
        }
        installJob = scope.launch { runInstall() }
    }

    fun pauseInstall() {
        val st = _state.value
        if (!st.running || st.stage != LinuxInstallStage.DOWNLOAD) return
        pauseRequested = true
        installJob?.cancel()
    }

    /** 删除已安装/未完成的 Linux 环境，回到初始安装页（镜像测速结果保留）。 */
    fun reinstall() {
        pauseRequested = false
        shellReleasers.forEach { runCatching { it() } }
        val old = installJob
        installJob = null
        probeJob?.cancel()
        checkJob?.cancel()
        _state.update {
            it.copy(
                phase = LinuxSandboxPhase.NOT_INSTALLED,
                running = false,
                paused = false,
                resetting = true,
                error = null,
                stage = null,
                completedStages = emptySet(),
                stageProgress = 0f,
                downloadedBytes = 0L,
                resumedFrom = 0L,
                speedBytesPerSec = 0L,
                checking = false,
                checks = emptyList(),
                infoLine = "",
                baseReady = false,
                sandboxSizeBytes = 0L,
                logLines = emptyList(),
            )
        }
        scope.launch {
            runCatching { old?.cancelAndJoin() }
            runCatching { paths.baseDir.deleteRecursively() }
            runCatching { paths.prootTmp.deleteRecursively() }
            _state.update { it.copy(resetting = false) }
        }
    }

    private suspend fun runInstall() {
        try {
            checkNativeAndDevice()
            val wasBaseReady = paths.baseMarker.isFile && paths.rootfs.isDirectory
            if (!wasBaseReady) {
                checkFreeSpace()
                installBaseAndConfigure()
            }
            currentCoroutineContext().ensureActive()
            installTools()
            currentCoroutineContext().ensureActive()
            runCheckStage()
        } catch (e: CancellationException) {
            if (pauseRequested) {
                pauseRequested = false
                val partial = if (paths.partFile.isFile) paths.partFile.length().coerceIn(0L, LinuxSandboxSpec.BASE_BYTES) else 0L
                _state.update { st ->
                    st.copy(
                        phase = LinuxSandboxPhase.INSTALLING,
                        running = false,
                        paused = true,
                        stage = LinuxInstallStage.DOWNLOAD,
                        stageProgress = (partial.toFloat() / LinuxSandboxSpec.BASE_BYTES).coerceIn(0f, 1f),
                        downloadedBytes = partial,
                        resumedFrom = partial,
                        speedBytesPerSec = 0L,
                        logLines = (st.logLines + "已暂停，已缓存 ${formatBytes(partial)}；点击继续将从断点续传").takeLast(MAX_LOG_LINES),
                    )
                }
            } else {
                _state.update { it.copy(running = false, speedBytesPerSec = 0L) }
            }
        } catch (e: Exception) {
            val message = e.message?.takeIf { it.isNotBlank() } ?: "安装失败"
            Log.i(LOG_TAG, "runInstall failed: $message")
            val baseReady = paths.baseMarker.isFile && paths.rootfs.isDirectory
            _state.update { st ->
                st.copy(
                    phase = LinuxSandboxPhase.NOT_INSTALLED,
                    running = false,
                    paused = false,
                    baseReady = baseReady,
                    speedBytesPerSec = 0L,
                    error = message,
                    logLines = (st.logLines + "✗ $message").takeLast(MAX_LOG_LINES),
                )
            }
        }
    }

    private fun checkNativeAndDevice() {
        if (Build.SUPPORTED_ABIS.none { it == "arm64-v8a" }) {
            throw LinuxSetupException("当前设备不是 arm64 架构，Linux 沙盒仅支持 arm64-v8a")
        }
        if (!LinuxProot.available(nativeDir)) {
            throw LinuxSetupException("proot 组件缺失或不可执行（libproot_exec.so / libproot_loader.so）")
        }
    }

    private fun checkFreeSpace() {
        val available = appContext.filesDir.usableSpace
        if (available in 1 until LinuxSandboxSpec.REQUIRED_FREE_BYTES) {
            val need = formatBytes(LinuxSandboxSpec.REQUIRED_FREE_BYTES)
            throw LinuxSetupException("内部存储空间不足：至少需要 $need 可用空间，当前 ${formatBytes(available)}")
        }
    }

    private suspend fun installBaseAndConfigure() {
        val st0 = _state.value
        val mirror = LinuxSandboxSpec.mirrorById(st0.selectedMirrorId) ?: LinuxSandboxSpec.MIRRORS.first()
        // 1. 下载（支持暂停/断点续传；下载完成后校验大小与 SHA-256）
        setStage(LinuxInstallStage.DOWNLOAD, progress = (st0.downloadedBytes.toFloat() / LinuxSandboxSpec.BASE_BYTES).coerceIn(0f, 1f))
        val partComplete = paths.partFile.isFile && paths.partFile.length() == LinuxSandboxSpec.BASE_BYTES
        if (partComplete && sha256Hex(paths.partFile) == LinuxSandboxSpec.BASE_SHA256) {
            logLine("基础镜像已下载并通过校验")
            markStageDone(LinuxInstallStage.DOWNLOAD)
        } else {
            logLine("正在从 ${mirror.name} 下载 ${LinuxSandboxSpec.BASE_FILE_NAME}")
            var resumeAnnounced = false
            val used = downloader.download(orderedMirrors(), paths.partFile) { downloaded, speed, resumedFrom, activeMirror ->
                if (resumedFrom > 0L && !resumeAnnounced) {
                    resumeAnnounced = true
                    logLine("检测到断点，从 ${formatBytes(resumedFrom)} 处续传（${activeMirror.name}）")
                }
                _state.update { st ->
                    st.copy(
                        stage = LinuxInstallStage.DOWNLOAD,
                        stageProgress = (downloaded.toFloat() / LinuxSandboxSpec.BASE_BYTES).coerceIn(0f, 1f),
                        downloadedBytes = downloaded,
                        resumedFrom = if (resumedFrom > 0L) resumedFrom else st.resumedFrom,
                        speedBytesPerSec = speed,
                        selectedMirrorId = activeMirror.id,
                    )
                }
            }
            if (used.id != _state.value.selectedMirrorId) _state.update { it.copy(selectedMirrorId = used.id) }
            saveSelectedMirror(used.id)
            markStageDone(LinuxInstallStage.DOWNLOAD)
            logLine("基础镜像下载完成，SHA-256 校验通过（${formatBytes(LinuxSandboxSpec.BASE_BYTES)}）")
        }
        currentCoroutineContext().ensureActive()
        // 2. 解压
        setStage(LinuxInstallStage.EXTRACT, 0f)
        if (paths.staging.exists()) paths.staging.deleteRecursively()
        paths.staging.mkdirs()
        logLine("正在解压 rootfs 到应用私有目录…")
        var lastExtractLog = 0L
        LinuxRootfsExtractor.extract(paths.partFile, paths.staging) { entries, bytes, _ ->
            val now = System.currentTimeMillis()
            if (now - lastExtractLog >= 400L) {
                lastExtractLog = now
                _state.update { st ->
                    st.copy(
                        stage = LinuxInstallStage.EXTRACT,
                        stageProgress = (bytes.toFloat() / ESTIMATED_ROOTFS_BYTES).coerceIn(0f, 0.99f),
                        logLines = replaceTrailingLine(st.logLines, "解压中：$entries 个条目 · ${formatBytes(bytes)}"),
                    )
                }
            }
        }
        markStageDone(LinuxInstallStage.EXTRACT)
        logLine("rootfs 解压完成")
        currentCoroutineContext().ensureActive()
        // 3. 配置环境与软件源，然后把暂存目录切换为正式 rootfs
        setStage(LinuxInstallStage.CONFIGURE, 0f)
        configureRootfs(paths.staging, LinuxSandboxSpec.mirrorById(_state.value.selectedMirrorId) ?: mirror)
        if (paths.rootfs.exists()) paths.rootfs.deleteRecursively()
        if (!paths.staging.renameTo(paths.rootfs)) {
            throw LinuxSetupException("无法启用 rootfs 目录，请检查存储空间后重试")
        }
        markStageDone(LinuxInstallStage.CONFIGURE)
        logLine("环境配置完成（DNS / apt 源 / profile / 工作目录）")
        currentCoroutineContext().ensureActive()
        // 4. 清理下载缓存（保留 .part 直到正式 rootfs 就绪后再删）
        runCatching { paths.partFile.delete() }
        _state.update { it.copy(downloadedBytes = LinuxSandboxSpec.BASE_BYTES, resumedFrom = 0L, baseReady = true, stageProgress = 1f) }
    }

    private suspend fun configureRootfs(rootfs: File, mirror: LinuxMirror): Unit = withContext(Dispatchers.IO) {
        listOf(
            "proc", "sys", "dev", "dev/shm", "tmp", "root",
            LinuxSandboxPaths.WORK_DIR, LinuxSandboxPaths.L2S_DIR,
            "usr/local/bin", "etc/apt/apt.conf.d", "etc/profile.d",
            LinuxSandboxPaths.EMPTY_BIND_DIR, LinuxSandboxPaths.SHM_BIND_DIR,
        ).forEach { File(rootfs, it).mkdirs() }
        writeResolvConf(rootfs)
        File(rootfs, "etc/hosts").writeText("127.0.0.1 localhost\n::1 localhost ip6-localhost ip6-loopback\n")
        File(rootfs, "etc/hostname").writeText("vapor-ubuntu\n")
        writeAptSources(rootfs, mirror)
        File(rootfs, "etc/apt/apt.conf.d/99vapor-proot").writeText(
            "// proot 下 root 只是 UID 映射，取消 apt 的 _apt 降权避免权限噪音。\n" +
                "APT::Sandbox::User \"root\";\nAcquire::Retries \"3\";\n",
        )
        File(rootfs, "usr/sbin/policy-rc.d").apply {
            writeText("#!/bin/sh\nexit 101\n")
            setExecutable(true, false)
        }
        File(rootfs, "etc/profile.d/vapor-linux.sh").writeText(PROFILE_SCRIPT)
        File(rootfs, "root/.npmrc").writeText("registry=https://registry.npmmirror.com\nfund=false\naudit=false\nupdate-notifier=false\n")
        File(rootfs, "etc/pip.conf").writeText(
            "[global]\nindex-url = https://pypi.tuna.tsinghua.edu.cn/simple\ndisable-pip-version-check = true\n",
        )
        File(rootfs, "root/.bashrc").takeIf { !it.exists() || it.length() == 0L }?.writeText(BASHRC_SCRIPT)
        File(rootfs, "root/.profile").takeIf { !it.exists() || it.length() == 0L }?.writeText(ROOT_PROFILE_SCRIPT)
        listOf("tmp", LinuxSandboxPaths.SHM_BIND_DIR).forEach { rel ->
            val dir = File(rootfs, rel)
            dir.setReadable(true, false)
            dir.setWritable(true, false)
            dir.setExecutable(true, false)
        }
        File(rootfs, ".vapor-linux-base").writeText("version=${LinuxSandboxSpec.UBUNTU_VERSION}\nmirror=${mirror.id}\n")
    }

    // ───────────── 常用环境安装 ─────────────

    private suspend fun installTools() {
        val rootfs = paths.rootfs
        val mirrors = orderedMirrors()
        setStage(LinuxInstallStage.TOOLS, 0f)
        var aptMirror: LinuxMirror? = null
        for (mirror in mirrors) {
            currentCoroutineContext().ensureActive()
            writeAptSources(rootfs, mirror)
            logLine("更新软件源：${mirror.name}")
            val updateExit = runGuest(
                rootfs,
                "export DEBIAN_FRONTEND=noninteractive\napt-get update -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o Acquire::Retries=1",
                timeoutMs = 4 * 60_000L,
                onLine = { logLine(it) },
            )
            if (updateExit == 0) {
                aptMirror = mirror
                break
            }
            logLine("${mirror.name} 软件源更新失败（退出码 $updateExit），换下一个镜像")
        }
        val mirror = aptMirror ?: throw LinuxSetupException("所有镜像源的 apt-get update 均失败，请检查网络后重试")
        if (mirror.id != _state.value.selectedMirrorId) {
            _state.update { it.copy(selectedMirrorId = mirror.id) }
            saveSelectedMirror(mirror.id)
            logLine("软件源已切换为 ${mirror.name}")
        }
        val packages = LinuxSandboxSpec.APT_PACKAGES.joinToString(" ")
        logLine("安装常用环境：$packages")
        val installScript = buildString {
            appendLine("export DEBIAN_FRONTEND=noninteractive")
            appendLine("apt-get install -y --no-install-recommends -o Acquire::http::Timeout=20 -o Acquire::https::Timeout=20 -o Acquire::Retries=2 $packages")
        }
        var exit = runGuest(rootfs, installScript, timeoutMs = 25 * 60_000L, onLine = { logLine(it) })
        if (exit != 0) {
            currentCoroutineContext().ensureActive()
            logLine("首次安装返回 $exit，尝试修复 dpkg 后重试…")
            runGuest(
                rootfs,
                "export DEBIAN_FRONTEND=noninteractive\ndpkg --configure -a --force-confold || true",
                timeoutMs = 5 * 60_000L,
                onLine = { logLine(it) },
            )
            exit = runGuest(rootfs, installScript, timeoutMs = 15 * 60_000L, onLine = { logLine(it) })
        }
        if (exit != 0) throw LinuxSetupException("常用环境安装失败（apt 退出码 $exit）")
        markStageDone(LinuxInstallStage.TOOLS)
        runGuest(rootfs, "apt-get clean >/dev/null 2>&1; rm -rf /var/lib/apt/lists/* >/dev/null 2>&1", timeoutMs = 60_000L, onLine = {})
        logLine("常用环境安装完成")
        currentCoroutineContext().ensureActive()
    }

    // ───────────── 环境检查 ─────────────

    private suspend fun runCheckStage() {
        setStage(LinuxInstallStage.CHECK, 0f)
        logLine("正在沙盒内执行环境检查…")
        val checks = runEnvironmentCheck(paths.rootfs)
        val infoLine = buildInfoLine(checks)
        writeInfoFiles(paths.rootfs, checks, infoLine)
        paths.readyMarker.writeText(
            "version=${LinuxSandboxSpec.UBUNTU_VERSION}\nreadyAt=${System.currentTimeMillis()}\n",
        )
        val size = dirSize(paths.rootfs)
        markStageDone(LinuxInstallStage.CHECK)
        logLine("✓ 环境检查通过：$infoLine")
        _state.update {
            it.copy(
                phase = LinuxSandboxPhase.READY,
                running = false,
                paused = false,
                stage = LinuxInstallStage.DONE,
                completedStages = LinuxInstallStage.entries.toSet(),
                stageProgress = 1f,
                speedBytesPerSec = 0L,
                checks = checks,
                infoLine = infoLine,
                sandboxSizeBytes = size,
                error = null,
            )
        }
    }

    /** 对已就绪的沙盒重新执行一次环境检查（结果刷新到状态与信息文件）。 */
    fun recheck() {
        if (_state.value.phase != LinuxSandboxPhase.READY || checkJob?.isActive == true) return
        _state.update { it.copy(checking = true, error = null) }
        checkJob = scope.launch {
            try {
                val checks = runEnvironmentCheck(paths.rootfs)
                val infoLine = buildInfoLine(checks)
                writeInfoFiles(paths.rootfs, checks, infoLine)
                _state.update { it.copy(checking = false, checks = checks, infoLine = infoLine) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _state.update { it.copy(checking = false, error = e.message ?: "环境检查失败") }
            }
        }
    }

    private suspend fun runEnvironmentCheck(rootfs: File): List<LinuxCheckItem> {
        val collected = mutableListOf<String>()
        val exit = runGuest(rootfs, checkScript(), timeoutMs = 90_000L, onLine = { line -> synchronized(collected) { collected += line } })
        val checks = mutableListOf<LinuxCheckItem>()
        synchronized(collected) {
            for (line in collected) {
                if (!line.startsWith(CHECK_MARK)) continue
                val parts = line.removePrefix(CHECK_MARK).split('|')
                if (parts.size >= 3) checks += LinuxCheckItem(parts[0], parts[1].trim(), parts[2].trim() == "1")
            }
        }
        if (checks.isEmpty()) {
            throw LinuxSetupException("环境检查没有返回结果（退出码 $exit）")
        }
        val failed = checks.filter { !it.ok }
        if (failed.isNotEmpty()) {
            throw LinuxSetupException("环境检查未通过：" + failed.joinToString("、") { "${it.name}（${it.value}）" })
        }
        return checks
    }

    private fun checkScript(): String {
        val lines = mutableListOf<String>()
        lines += "set +e"
        lines += "OS=\$(. /etc/os-release 2>/dev/null; echo \"\$PRETTY_NAME\")"
        lines += "echo \"${CHECK_MARK}系统|\$OS|\$(echo \"\$OS\" | grep -q Ubuntu && echo 1 || echo 0)\""
        lines += "ARCH=\$(uname -m)"
        lines += "echo \"${CHECK_MARK}架构|\$ARCH|\$([ \"\$ARCH\" = aarch64 ] && echo 1 || echo 0)\""
        for ((command, _) in LinuxSandboxSpec.CHECK_TOOLS) {
            val versionExpr = when (command) {
                "bash" -> "bash --version 2>/dev/null | head -n1 | sed 's/.*version //;s/ .*//'"
                "git" -> "git --version 2>/dev/null | awk '{print \$3}'"
                "python3" -> "python3 --version 2>&1 | awk '{print \$2}'"
                "pip3" -> "pip3 --version 2>&1 | awk '{print \$2}'"
                "node" -> "node --version 2>&1"
                "npm" -> "npm --version 2>&1"
                "curl" -> "curl --version 2>/dev/null | head -n1 | awk '{print \$2}'"
                "unzip" -> "unzip -v 2>/dev/null | head -n1 | awk '{print \$2}'"
                else -> "echo ok"
            }
            lines += "if command -v $command >/dev/null 2>&1; then V=\$($versionExpr); echo \"${CHECK_MARK}$command|\$V|1\"; " +
                "else echo \"${CHECK_MARK}$command|未安装|0\"; fi"
        }
        lines += "APT=\$(apt-get --version 2>/dev/null | head -n1 | awk '{print \$2}')"
        lines += "echo \"${CHECK_MARK}apt|\$APT|\$([ -n \"\$APT\" ] && echo 1 || echo 0)\""
        lines += "DISK=\$(df -h / | tail -n1 | awk '{print \$4}')"
        lines += "echo \"${CHECK_MARK}可用空间|\$DISK|1\""
        lines += "echo \"@@CHECKDONE@@\""
        return lines.joinToString("\n")
    }

    private fun buildInfoLine(checks: List<LinuxCheckItem>): String {
        fun value(name: String): String = checks.firstOrNull { it.name == name }?.value.orEmpty()
        val os = value("系统").ifBlank { LinuxSandboxSpec.DISTRO_LABEL }
        val git = value("git")
        val python = value("python3")
        val node = value("node")
        val npm = value("npm")
        val parts = mutableListOf(os)
        if (git.isNotBlank()) parts += "git $git"
        if (python.isNotBlank()) parts += "Python $python"
        if (node.isNotBlank()) parts += "Node.js $node"
        if (npm.isNotBlank()) parts += "npm $npm"
        return parts.joinToString(" · ")
    }

    private fun writeInfoFiles(rootfs: File, checks: List<LinuxCheckItem>, infoLine: String) {
        runCatching {
            val info = File(rootfs, LinuxSandboxPaths.INFO_FILE)
            info.parentFile?.mkdirs()
            info.writeText(buildString {
                appendLine("info=$infoLine")
                checks.forEach { appendLine("check=${it.name}|${it.value}|${if (it.ok) 1 else 0}") }
            })
            fun value(name: String): String = checks.firstOrNull { it.name == name }?.value.orEmpty()
            val os = value("系统").ifBlank { LinuxSandboxSpec.DISTRO_LABEL }
            val git = value("git")
            val python = value("python3")
            val node = value("node")
            val npm = value("npm")
            val curl = value("curl")
            File(rootfs, "etc/vapor-linux-banner").writeText(
                "$os · Vapor Linux 沙盒（proot 免 Root）\n" +
                    "git $git · Python $python · Node.js $node · npm $npm · curl $curl\n\n",
            )
        }
    }

    // ───────────── 沙盒内命令执行（供安装与检查复用） ─────────────

    private suspend fun runGuest(
        rootfs: File,
        script: String,
        timeoutMs: Long,
        onLine: suspend (String) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        paths.prootTmp.mkdirs()
        File(rootfs, LinuxSandboxPaths.L2S_DIR).mkdirs()
        File(rootfs, LinuxSandboxPaths.EMPTY_BIND_DIR).mkdirs()
        File(rootfs, LinuxSandboxPaths.SHM_BIND_DIR).mkdirs()
        writeResolvConf(rootfs)
        val args = LinuxProot.args(
            rootfs = rootfs,
            nativeLibraryDir = nativeDir,
            cwd = "/root",
            guestCommand = listOf("/bin/bash", "-lc", script),
            term = "dumb",
        )
        val builder = ProcessBuilder(args).redirectErrorStream(true)
        builder.environment().putAll(LinuxProot.environment(nativeDir, paths.prootTmp, File(rootfs, LinuxSandboxPaths.L2S_DIR)))
        builder.directory(File("/"))
        val process = try {
            builder.start()
        } catch (e: Exception) {
            throw LinuxSetupException("无法启动 proot：${e.message ?: e.javaClass.simpleName}")
        }
        val reader = launch(Dispatchers.IO) {
            runCatching {
                process.inputStream.bufferedReader(Charsets.UTF_8).use { input ->
                    val buffer = CharArray(4096)
                    val line = StringBuilder()
                    val ready = ArrayDeque<String>()
                    fun flushLine() {
                        if (line.isEmpty()) return
                        val text = sanitizeLine(line.toString())
                        line.setLength(0)
                        if (text.isNotEmpty()) ready.addLast(text)
                    }
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        for (i in 0 until n) {
                            val ch = buffer[i]
                            when {
                                ch == '\n' || ch == '\r' -> flushLine()
                                ch == '\b' -> if (line.isNotEmpty()) line.setLength(line.length - 1)
                                ch == '\u0007' || ch == '\u0000' -> Unit
                                else -> line.append(ch)
                            }
                        }
                        while (ready.isNotEmpty()) onLine(ready.removeFirst())
                    }
                    flushLine()
                    while (ready.isNotEmpty()) onLine(ready.removeFirst())
                }
            }
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        val startedAt = System.currentTimeMillis()
        var exitCode: Int
        while (true) {
            if (process.waitFor(150, TimeUnit.MILLISECONDS)) {
                exitCode = process.exitValue()
                break
            }
            if (!currentCoroutineContext().isActive) {
                terminate(process)
                throw CancellationException()
            }
            if (System.currentTimeMillis() > deadline) {
                terminate(process)
                throw LinuxSetupException("沙盒命令执行超时（${timeoutMs / 60_000} 分钟）")
            }
        }
        reader.join()
        Log.i(LOG_TAG, "guest exit=$exitCode elapsed=${System.currentTimeMillis() - startedAt}ms cmd=${script.lineSequence().last().take(90)}")
        exitCode
    }

    private fun terminate(process: Process) {
        runCatching { val pid = process.javaClass.getMethod("pid").invoke(process) as? Int; if (pid != null) android.system.Os.kill(pid, 3) } // SIGQUIT：让 proot 连带结束 tracee
        runCatching { process.destroy() }
        runCatching { if (!process.waitFor(400, TimeUnit.MILLISECONDS)) process.destroyForcibly() }
    }

    private fun sanitizeLine(raw: String): String {
        val stripped = raw.replace(ANSI_OSC_REGEX, "").replace(ANSI_REGEX, "").filter { it == '\t' || it.code >= 0x20 }
        return stripped.trim().take(300)
    }

    // ───────────── 终端对接 ─────────────

    /** 启动 Linux 终端前刷新 DNS 并确保 proot 需要的目录存在。 */
    fun prepareForLaunch() {
        runCatching {
            if (paths.rootfs.isDirectory) {
                writeResolvConf(paths.rootfs)
                paths.prootTmp.mkdirs()
                File(paths.rootfs, LinuxSandboxPaths.L2S_DIR).mkdirs()
                File(paths.rootfs, LinuxSandboxPaths.EMPTY_BIND_DIR).mkdirs()
                File(paths.rootfs, LinuxSandboxPaths.SHM_BIND_DIR).mkdirs()
            }
        }
    }

    internal fun rootfsDir(): File = paths.rootfs
    internal fun prootTmpDir(): File = paths.prootTmp
    internal fun nativeLibraryDir(): File = nativeDir

    private fun writeResolvConf(rootfs: File) {
        val servers = mutableListOf<String>()
        runCatching {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val props = cm?.getLinkProperties(cm.activeNetwork)
            props?.dnsServers?.forEach { addr ->
                val host = addr.hostAddress?.substringBefore('%')?.trim()
                if (!host.isNullOrBlank()) servers += host
            }
        }
        servers += listOf("223.5.5.5", "119.29.29.29", "8.8.8.8")
        val distinct = servers.distinct().take(4)
        val file = File(rootfs, "etc/resolv.conf")
        runCatching {
            file.parentFile?.mkdirs()
            if (file.exists()) file.delete()
            file.writeText(distinct.joinToString("") { "nameserver $it\n" } + "options timeout:2 attempts:2\n")
        }
    }

    private fun writeAptSources(rootfs: File, mirror: LinuxMirror) {
        val dir = File(rootfs, "etc/apt")
        dir.mkdirs()
        File(dir, "sources.list").writeText(LinuxSandboxSpec.aptSources(mirror))
        val ubuntuSources = File(dir, "sources.list.d/ubuntu.sources")
        if (ubuntuSources.exists()) runCatching { ubuntuSources.delete() }
    }

    // ───────────── 状态更新辅助 ─────────────

    private fun setStage(stage: LinuxInstallStage, progress: Float) {
        _state.update { it.copy(stage = stage, stageProgress = progress.coerceIn(0f, 1f), speedBytesPerSec = if (stage == LinuxInstallStage.DOWNLOAD) it.speedBytesPerSec else 0L) }
    }

    private fun markStageDone(stage: LinuxInstallStage) {
        _state.update { it.copy(completedStages = it.completedStages + stage) }
    }

    private fun logLine(line: String) {
        val clean = sanitizeLine(line)
        if (clean.isEmpty()) return
        // logcat 环形缓冲只有 256 KB：apt 的逐包下载日志只留在界面日志里，只把关键行写到 logcat。
        if (LOGCAT_KEY_LINES.containsMatchIn(clean)) Log.i(LOG_TAG, clean)
        _state.update { st -> st.copy(logLines = (st.logLines + clean).takeLast(MAX_LOG_LINES)) }
    }

    private fun replaceTrailingLine(lines: List<String>, line: String): List<String> {
        val prefix = if (lines.isNotEmpty() && lines.last().startsWith("解压中：")) lines.dropLast(1) else lines
        return (prefix + line).takeLast(MAX_LOG_LINES)
    }

    companion object {
        private const val PREFS_NAME = "vapor_linux_sandbox"
        private const val LOG_TAG = "VaporLinux"
        private val LOGCAT_KEY_LINES = Regex(
            "(?i)(^E: |^dpkg[: ]|error setting|unable to|failed|失败|完成|解压|下载|超时|cannot|not found|环境检查|exit=|^DIAG)",
        )
        private const val KEY_SELECTED_MIRROR = "selected_mirror"
        private const val CHECK_MARK = "@@CHECK@@"
        private const val MAX_LOG_LINES = 30
        private const val ESTIMATED_ROOTFS_BYTES = 110f * 1024 * 1024
        private val ANSI_REGEX = Regex("\\u001B\\[[0-9;?]*[ -/]*[@-~]")
        private val ANSI_OSC_REGEX = Regex("\\u001B\\][^\\u0007]*(\\u0007|\\u001B\\\\)")

        private val PROFILE_SCRIPT = """
            # Vapor Linux 沙盒的登录环境（proot 免 Root）
            export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin
            export LANG=${'$'}{LANG:-C.UTF-8}
            export TERM=${'$'}{TERM:-xterm-256color}
            export npm_config_registry=${'$'}{npm_config_registry:-https://registry.npmmirror.com}
            export PIP_INDEX_URL=${'$'}{PIP_INDEX_URL:-https://pypi.tuna.tsinghua.edu.cn/simple}
            if [ -t 1 ] && [ -f /etc/vapor-linux-banner ]; then
              cat /etc/vapor-linux-banner
            fi
        """.trimIndent() + "\n"

        private val BASHRC_SCRIPT = "[ -f /etc/bash.bashrc ] && . /etc/bash.bashrc\n" +
            "export PS1='\\u@vapor:\\w\\${'$'} '\n"

        private val ROOT_PROFILE_SCRIPT = "if [ -n \"${'$'}BASH_VERSION\" ] && [ -f \"${'$'}HOME/.bashrc\" ]; then . \"${'$'}HOME/.bashrc\"; fi\n"

        fun formatBytes(bytes: Long): String = when {
            bytes >= 1024L * 1024L * 1024L -> String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
            bytes >= 1024L * 1024L -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
            bytes >= 1024L -> String.format("%.0f KB", bytes / 1024.0)
            else -> "$bytes B"
        }

        fun formatSpeed(bytesPerSecond: Long): String =
            if (bytesPerSecond <= 0L) "" else formatBytes(bytesPerSecond) + "/s"

        private fun dirSize(dir: File): Long {
            if (!dir.exists()) return 0L
            var total = 0L
            // 不能用 File.walkTopDown()：它会对符号链接做 isDirectory 判断并继续向下遍历，
            // Ubuntu rootfs 里的 /bin → usr/bin、/lib → usr/lib 等目录软链会让它无限循环。
            runCatching {
                java.nio.file.Files.walk(dir.toPath()).use { paths ->
                    paths.forEach { path ->
                        if (java.nio.file.Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                            total += runCatching { java.nio.file.Files.size(path) }.getOrDefault(0L)
                        }
                    }
                }
            }
            return total
        }

        @Volatile
        private var instance: LinuxSandboxController? = null

        fun get(context: Context): LinuxSandboxController =
            instance ?: synchronized(this) {
                instance ?: LinuxSandboxController(context.applicationContext).also { instance = it }
            }
    }
}



