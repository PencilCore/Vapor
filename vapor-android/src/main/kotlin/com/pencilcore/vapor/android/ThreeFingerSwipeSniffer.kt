// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.os.Build
import android.util.Log
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicReference

/**
 * 三指上滑全局监听器：通过 root 读取触摸屏的原始输入事件，用 [ThreeFingerSwipeDetector] 识别三指上滑并在检测到时回调 [onSwipeUp]。
 *
 * 为什么走 root 读 evdev：
 * - 普通应用拿不到全局触摸事件；无障碍服务的 onGesture 只在「触摸探索模式」下分发，会把整机交互变成读屏模式；
 * - 悬浮窗无法既穿透点击又拦截三指手势；
 * - 内核 evdev 事件流对同一设备的多个读取者只读共享，不影响系统手势与前台应用正常收到触摸。
 *
 * 省电设计（真机实测 `getevent -lt` 在设备异常时会单核空转 93.9%，改成下面这套后空闲时 CPU 为 0）：
 * - 不跑 `getevent -lt`：换成 `cat /dev/input/eventX`，每个 read() 阻塞在内核上直到有事件才返回，
 *   stdout 是二进制 `struct input_event` 流，由 [EvdevDecoder] 解析成事件；没有轮询、没有 while(true) 空转；
 * - `getevent -pl` 只在探测触摸屏时跑一次（短命子进程），只监听选中的那一个触摸屏节点，不监听全部 event*；
 * - 息屏即停：销毁 cat 子进程、释放 fd，只留守护线程挂起；亮屏后自动重新拉起（见 [setScreenOn]）；
 * - 读取中断时退避重连，[stop] 后彻底退出。
 */
object ThreeFingerSwipeSniffer {
    private const val TAG = "VaporMemory"
    private const val RECONNECT_DELAY_MS = 1200L
    private const val ERROR_DELAY_MS = 1500L

    /** 是否需要监听（由记忆库开关决定）。 */
    @Volatile
    var wanted: Boolean = false
        private set

    /** 当前是否已连上触摸屏事件流。 */
    @Volatile
    var running: Boolean = false
        private set

    /** 最近一次启动/读取失败的原因，供记忆库页面展示。 */
    @Volatile
    var lastError: String? = null
        private set

    /** 当前识别到的触摸屏设备。 */
    @Volatile
    var touchscreen: TouchscreenSpec? = null
        private set

    /** 检测到三指上滑时的回调（在监听线程上调用，调用方自行切线程）。 */
    @Volatile
    var onSwipeUp: (() -> Unit)? = null

    private var thread: Thread? = null
    private var generation = 0
    private var process: Process? = null
    private val lock = Object()

    /** 屏幕是否亮着：息屏时不读触摸事件（手势只在亮屏时有意义），并立刻结束子进程。 */
    @Volatile
    private var screenOn: Boolean = true

    /** 结构体大小覆盖值（0 = 按设备 ABI 自动判断）；发现流错位时换成另一种大小重连。 */
    @Volatile
    private var structSizeOverride: Int = 0

    /** 启动监听（幂等）。 */
    @Synchronized
    fun start() {
        wanted = true
        if (thread?.isAlive == true) return
        val gen = ++generation
        thread = Thread({ loop(gen) }, "VaporThreeFingerSniffer").apply {
            isDaemon = true
            start()
        }
        synchronized(lock) { lock.notifyAll() }
    }

    /** 停止监听并结束 su 子进程（幂等）。 */
    @Synchronized
    fun stop() {
        wanted = false
        generation++
        runCatching { process?.destroy() }
        process = null
        running = false
        thread = null
        synchronized(lock) { lock.notifyAll() }
    }

    /**
     * 亮屏 / 息屏切换：息屏立刻销毁读取子进程（不占 CPU、不占 fd），守护线程挂起等待；
     * 亮屏后自动重新拉起。重复调用同一状态无副作用。
     */
    fun setScreenOn(on: Boolean) {
        if (screenOn == on) return
        screenOn = on
        if (!on) runCatching { process?.destroy() }
        synchronized(lock) { lock.notifyAll() }
    }

    /** 清掉缓存的触摸屏设备（例如屏幕/输入设备发生变化后重新探测）。 */
    fun invalidateDevice() {
        touchscreen = null
        structSizeOverride = 0
    }

    private fun loop(gen: Int) {
        while (wanted && gen == generation) {
            if (!screenOn) {
                running = false
                lastError = null
                waitForScreenOn(gen)
                continue
            }
            var child: Process? = null
            try {
                val su = resolveSu()
                if (su == null) {
                    running = false
                    lastError = "找不到可用的 su（需要 Root 授权）"
                    sleep(ERROR_DELAY_MS)
                    continue
                }
                var spec = touchscreen
                if (spec == null) {
                    // 仅探测用的一次性短命调用；真正监听不依赖 getevent。
                    val probe = runBlocking { RootAccess.run("getevent -pl", timeoutSeconds = 8L) }
                    spec = parseTouchscreen(probe.output)
                    if (spec == null) {
                        running = false
                        lastError = "找不到触摸屏设备：${probe.output.take(80).ifBlank { probe.error ?: "无输出" }}"
                        sleep(1800)
                        continue
                    }
                    touchscreen = spec
                    Log.i(TAG, "touchscreen=${spec.path} name=${spec.name} xMax=${spec.xMax} yMax=${spec.yMax}")
                }
                if (!wanted || gen != generation) break
                if (!screenOn) continue

                val structSize = structSizeOverride.takeIf { it > 0 } ?: Evdev.structSize(is64BitDevice())
                // 阻塞读：cat 的 read() 睡在内核上，有触摸事件才被唤醒；不再用可能空转的 getevent -lt。
                val proc = ProcessBuilder(su, "-c", "exec cat ${spec.path}")
                    .redirectErrorStream(false)
                    .start()
                child = proc
                process = proc
                val errorText = collectError(proc)
                val detector = ThreeFingerSwipeDetector(yMax = spec.yMax, xMax = spec.xMax)
                val decoder = EvdevDecoder(structSize)
                val input = proc.inputStream
                val buffer = ByteArray(4096)
                var events = 0
                var garbled = false
                running = true
                lastError = null
                Log.i(TAG, "sniffer running on ${spec.path} (raw evdev, struct=$structSize, blocking read)")
                try {
                    while (wanted && gen == generation && screenOn) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        if (read == 0) continue
                        decoder.feed(buffer, read) { event ->
                            events++
                            if (detector.onEvent(event.timeMs, event.type, event.code, event.value)) {
                                Log.i(TAG, "three-finger swipe up detected (events=$events)")
                                runCatching { onSwipeUp?.invoke() }
                                    .onFailure { Log.w(TAG, "onSwipeUp failed: ${it.message}") }
                            }
                        }
                        if (decoder.looksGarbled) {
                            // 结构体大小猜错（例如 32 位 cat 跑在 64 位内核上）：换另一种大小重连。
                            structSizeOverride = if (structSize == 24) 16 else 24
                            Log.w(TAG, "evdev stream garbled with struct=$structSize, retry with $structSizeOverride")
                            garbled = true
                            break
                        }
                    }
                } finally {
                    running = false
                    runCatching { proc.destroy() }
                    if (process === proc) process = null
                }
                if (wanted && gen == generation) {
                    // 息屏主动断开：不算异常，直接回到循环顶部等待亮屏。
                    if (!screenOn) continue
                    val detail = errorText()
                    val suffix = if (detail.isNotBlank()) "（${detail.take(80)}）" else ""
                    lastError = (if (garbled) "读取格式异常，正在重连…" else "读取已中断，正在重连…") + suffix
                    sleep(RECONNECT_DELAY_MS)
                }
            } catch (error: Throwable) {
                running = false
                runCatching { child?.destroy() }
                if (process === child) process = null
                if (!wanted || gen != generation) break
                if (!screenOn) continue
                lastError = "监听失败：${error.message ?: error.javaClass.simpleName}"
                Log.w(TAG, lastError, error)
                sleep(ERROR_DELAY_MS)
            }
        }
        running = false
    }

    /** 息屏期间挂起等待（可被 [setScreenOn] / [stop] 立刻唤醒），不轮询、不占 CPU。 */
    private fun waitForScreenOn(gen: Int) {
        synchronized(lock) {
            while (wanted && gen == generation && !screenOn) {
                runCatching { lock.wait(1000L) }
            }
        }
    }

    /** 后台读走子进程 stderr（不能并进二进制 stdout），只保留最后一行非空文本用于报错。 */
    private fun collectError(child: Process): () -> String {
        val latest = AtomicReference("")
        Thread({
            runCatching {
                child.errorStream.bufferedReader().use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) latest.set(line.trim())
                    }
                }
            }
        }, "VaporThreeFingerStderr").apply { isDaemon = true }.start()
        return { latest.get() }
    }

    /** 系统 cat 是系统主 ABI 的可执行文件：64 位设备上是 64 位 ELF（input_event 24 字节），32 位设备 16 字节。 */
    private fun is64BitDevice(): Boolean =
        runCatching { Build.SUPPORTED_64_BIT_ABIS.isNotEmpty() }.getOrDefault(true)

    private fun resolveSu(): String? {
        val candidates = RootAccess.suCandidates()
        return candidates.firstOrNull { path ->
            path == "su" || runCatching { java.io.File(path).canExecute() }.getOrDefault(false)
        } ?: "su"
    }

    private fun sleep(ms: Long) {
        runCatching { Thread.sleep(ms) }
    }
}