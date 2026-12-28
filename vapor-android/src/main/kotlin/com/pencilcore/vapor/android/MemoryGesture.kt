// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

/**
 * 触摸屏设备信息，来自 root 执行的 `getevent -pl` 输出。
 * xMax / yMax 是 ABS_MT_POSITION_X / Y 的设备坐标上限（不是屏幕像素），用于把位移归一化成比例。
 */
data class TouchscreenSpec(
    val path: String,
    val name: String,
    val xMax: Int,
    val yMax: Int,
)

/**
 * 从 `getevent -pl` 的文本输出中解析出主触摸屏设备。
 *
 * 只考虑同时具备 ABS_MT_POSITION_X / ABS_MT_POSITION_Y 且带 INPUT_PROP_DIRECT 的设备块
 * （排除按键、耳机孔、指纹、虚拟 uinput 等设备）。优先名字里带 touch / tp / panel 的设备。
 * 设备节点路径或坐标上限缺失时返回 null。
 */
fun parseTouchscreen(geteventOutput: String): TouchscreenSpec? {
    val candidates = ArrayList<TouchscreenSpec>()
    var path: String? = null
    var name = ""
    var xMax = -1
    var yMax = -1
    var direct = false

    fun flush() {
        val currentPath = path
        if (currentPath != null && direct && xMax > 0 && yMax > 0) {
            candidates += TouchscreenSpec(currentPath, name, xMax, yMax)
        }
        path = null
        name = ""
        xMax = -1
        yMax = -1
        direct = false
    }

    val addDevice = Regex("""^\s*add device \d+:\s*(\S+)\s*$""")
    val deviceName = Regex("""^\s*name:\s*"(.*)"\s*$""")
    val maxValue = Regex("""max\s+(\d+)""")
    for (rawLine in geteventOutput.lineSequence()) {
        val line = rawLine.trimEnd()
        val added = addDevice.find(line)
        if (added != null) {
            flush()
            path = added.groupValues[1]
            continue
        }
        if (path == null) continue
        val named = deviceName.find(line)
        if (named != null) {
            name = named.groupValues[1]
            continue
        }
        if (line.contains("ABS_MT_POSITION_X")) {
            maxValue.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { xMax = it }
        } else if (line.contains("ABS_MT_POSITION_Y")) {
            maxValue.find(line)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { yMax = it }
        } else if (line.contains("INPUT_PROP_DIRECT")) {
            direct = true
        }
    }
    flush()

    if (candidates.isEmpty()) return null
    return candidates.firstOrNull { spec ->
        val lower = spec.name.lowercase()
        lower.contains("touch") || lower.contains("panel") || lower.contains("tp")
    } ?: candidates.first()
}

/** 一条原始 evdev 事件（内核 `struct input_event` 反序列化后的字段）。 */
data class EvdevEvent(
    val timeMs: Long,
    val type: Int,
    val code: Int,
    val value: Int,
)

/** evdev 事件协议常量与 `struct input_event` 布局。 */
object Evdev {
    const val EV_SYN = 0
    const val EV_KEY = 1
    const val EV_ABS = 3
    const val SYN_REPORT = 0
    const val ABS_MT_SLOT = 0x2f
    const val ABS_MT_POSITION_X = 0x35
    const val ABS_MT_POSITION_Y = 0x36
    const val ABS_MT_TRACKING_ID = 0x39

    /** 内核 EV_MAX（type 字段合法上限）。 */
    const val EV_MAX_TYPE = 0x1f

    /**
     * `struct input_event` 的字节数：64 位 ABI（arm64 / x86_64）下 timeval 是两个 8 字节 long，
     * 加上 u16 type + u16 code + s32 value 共 24 字节；32 位 ABI 下 timeval 是两个 4 字节 int，共 16 字节。
     */
    fun structSize(is64Bit: Boolean): Int = if (is64Bit) 24 else 16
}

/**
 * 把 `cat /dev/input/eventX` 输出的二进制 evdev 流拆成一条条 [EvdevEvent]。
 *
 * 每次 read() 的字节数不保证正好是事件大小的整数倍，不足一个事件的尾巴会留在内部缓冲里，
 * 等下一次 [feed] 拼接后再解析。
 */
class EvdevDecoder(private val structSize: Int) {
    init {
        require(structSize == 16 || structSize == 24) { "unsupported input_event size: $structSize" }
    }

    private val pending = ByteArray(structSize)
    private var pendingLen = 0

    /** 已解析的事件条数。 */
    var parsedEvents: Int = 0
        private set

    /** type 字段超出 EV_MAX 的条数：用来识别结构体大小猜错（流错位）的情况。 */
    var invalidEvents: Int = 0
        private set

    /** 已解析足够多条却有四分之一以上是非法 type：基本可以断定结构体大小猜错或流不是 evdev。 */
    val looksGarbled: Boolean
        get() = parsedEvents >= 8 && invalidEvents * 4 >= parsedEvents

    fun reset() {
        pendingLen = 0
        parsedEvents = 0
        invalidEvents = 0
    }

    /** 喂入一段刚读到的字节，按顺序回调每一条完整事件。 */
    fun feed(chunk: ByteArray, length: Int, onEvent: (EvdevEvent) -> Unit) {
        var offset = 0
        if (pendingLen > 0) {
            while (pendingLen < structSize && offset < length) {
                pending[pendingLen++] = chunk[offset++]
            }
            if (pendingLen == structSize) {
                val event = decode(pending, 0)
                pendingLen = 0
                emit(event, onEvent)
            }
        }
        while (length - offset >= structSize) {
            emit(decode(chunk, offset), onEvent)
            offset += structSize
        }
        while (offset < length) {
            pending[pendingLen++] = chunk[offset++]
        }
    }

    private fun emit(event: EvdevEvent, onEvent: (EvdevEvent) -> Unit) {
        parsedEvents++
        if (event.type !in 0..Evdev.EV_MAX_TYPE) invalidEvents++
        onEvent(event)
    }

    private fun decode(buf: ByteArray, offset: Int): EvdevEvent = if (structSize == 24) {
        val sec = littleEndianLong(buf, offset)
        val usec = littleEndianLong(buf, offset + 8)
        EvdevEvent(
            timeMs = sec * 1000L + usec / 1000L,
            type = littleEndianU16(buf, offset + 16),
            code = littleEndianU16(buf, offset + 18),
            value = littleEndianInt(buf, offset + 20),
        )
    } else {
        val sec = littleEndianInt(buf, offset).toLong()
        val usec = littleEndianInt(buf, offset + 4).toLong()
        EvdevEvent(
            timeMs = sec * 1000L + usec / 1000L,
            type = littleEndianU16(buf, offset + 8),
            code = littleEndianU16(buf, offset + 10),
            value = littleEndianInt(buf, offset + 12),
        )
    }

    private companion object {
        fun littleEndianU16(buf: ByteArray, o: Int): Int =
            (buf[o].toInt() and 0xff) or ((buf[o + 1].toInt() and 0xff) shl 8)

        fun littleEndianInt(buf: ByteArray, o: Int): Int =
            (buf[o].toInt() and 0xff) or
                ((buf[o + 1].toInt() and 0xff) shl 8) or
                ((buf[o + 2].toInt() and 0xff) shl 16) or
                ((buf[o + 3].toInt() and 0xff) shl 24)

        fun littleEndianLong(buf: ByteArray, o: Int): Long =
            (littleEndianInt(buf, o).toLong() and 0xffffffffL) or (littleEndianInt(buf, o + 4).toLong() shl 32)
    }
}

/**
 * 三指上滑检测器：逐条喂入触摸屏的 evdev 原始事件（类型 B 多点触控协议），识别「三根手指同时向上滑动」。
 *
 * 输入既可以是 [EvdevDecoder] 解出的二进制事件（生产路径：[ThreeFingerSwipeSniffer] 用 `cat` 阻塞读设备节点），
 * 也可以是 `getevent -lt` 的文本行（[onLine]，保留给测试与排查用）。
 *
 * 判定条件（全部满足）：
 * 1. 当前至少 3 根手指按着；
 * 2. 其中至少 3 根手指各自从起始位置上移 ≥ [minFingerRiseFraction]（相对 yMax），且上移量明显大于横向位移；
 * 3. 这 3 根手指平均上移 ≥ [minMeanRiseFraction]；
 * 4. 三根手指按下的时间跨度 ≤ [maxFingerSpreadMs]，整个手势从最早按下到判定 ≤ [maxGestureDurationMs]。
 *
 * 同一次触摸序列（手指没全部抬起前）只触发一次。
 */
class ThreeFingerSwipeDetector(
    private val yMax: Int,
    private val xMax: Int = 0,
    private val minMeanRiseFraction: Float = 0.12f,
    private val minFingerRiseFraction: Float = 0.05f,
    private val maxFingerSpreadMs: Long = 800L,
    private val maxGestureDurationMs: Long = 3000L,
) {
    private class Pointer(
        var trackingId: Int = -1,
    ) {
        var x: Float? = null
        var y: Float? = null
        var startX: Float? = null
        var startY: Float? = null
        var startedAt: Long = 0L
    }

    private val slots = HashMap<Int, Pointer>()
    private var currentSlot = 0
    private var triggered = false

    /** 是否已经在本轮三指手势里触发过（供测试/调试查看）。 */
    val isTriggered: Boolean get() = triggered

    private val lineRegex = Regex("""^\[\s*([0-9]+(?:\.[0-9]+)?)\]\s+(\S+)\s+(\S+)\s+(\S+)\s*$""")

    /** 喂入一条原始 evdev 事件；识别到三指上滑时返回 true（同一次触摸只返回一次 true）。 */
    fun onEvent(timeMs: Long, type: Int, code: Int, value: Int): Boolean = when (type) {
        Evdev.EV_ABS -> {
            handleAbs(code, value, timeMs)
            false
        }
        Evdev.EV_SYN -> code == Evdev.SYN_REPORT && evaluate(timeMs)
        else -> false
    }

    /**
     * 喂入一行 getevent 输出（`getevent -lt` 文本格式）。识别到三指上滑时返回 true（同一次触摸只返回一次 true）。
     * 生产路径已改走二进制流，这里保留给测试和 `getevent` 文本排查。
     */
    fun onLine(line: String): Boolean {
        val match = lineRegex.find(line.trim()) ?: return false
        val timeMs = (match.groupValues[1].toDouble() * 1000.0).toLong()
        val type = when (match.groupValues[2]) {
            "EV_ABS" -> Evdev.EV_ABS
            "EV_SYN" -> Evdev.EV_SYN
            else -> return false
        }
        val code = when (match.groupValues[3]) {
            "SYN_REPORT" -> Evdev.SYN_REPORT
            "ABS_MT_SLOT" -> Evdev.ABS_MT_SLOT
            "ABS_MT_TRACKING_ID" -> Evdev.ABS_MT_TRACKING_ID
            "ABS_MT_POSITION_X" -> Evdev.ABS_MT_POSITION_X
            "ABS_MT_POSITION_Y" -> Evdev.ABS_MT_POSITION_Y
            else -> return false
        }
        val value = parseHex(match.groupValues[4]) ?: return false
        return onEvent(timeMs, type, code, value)
    }

    private fun handleAbs(code: Int, value: Int, timeMs: Long) {
        when (code) {
            Evdev.ABS_MT_SLOT -> currentSlot = value
            Evdev.ABS_MT_TRACKING_ID -> {
                if (value < 0) {
                    slots.remove(currentSlot)
                } else {
                    slots[currentSlot] = Pointer(trackingId = value).also { it.startedAt = timeMs }
                }
            }
            Evdev.ABS_MT_POSITION_X -> {
                val pointer = slots[currentSlot] ?: return
                val x = value.toFloat()
                pointer.x = x
                if (pointer.startX == null) pointer.startX = x
            }
            Evdev.ABS_MT_POSITION_Y -> {
                val pointer = slots[currentSlot] ?: return
                val y = value.toFloat()
                pointer.y = y
                if (pointer.startY == null) pointer.startY = y
            }
        }
    }

    private fun evaluate(timeMs: Long): Boolean {
        val active = slots.values.filter {
            it.trackingId >= 0 && it.x != null && it.y != null && it.startX != null && it.startY != null
        }
        if (active.size < 3) {
            // 手指不足三根：本轮手势结束，允许下一次重新触发。
            triggered = false
            return false
        }
        if (triggered) return false

        val movingUp = active.filter { pointer ->
            val rise = pointer.startY!! - pointer.y!!
            val lateral = kotlin.math.abs(pointer.x!! - pointer.startX!!)
            rise > 0f &&
                rise >= yMax * minFingerRiseFraction &&
                rise > lateral * 1.15f
        }
        if (movingUp.size < 3) return false

        val top = movingUp
            .sortedByDescending { (it.startY!! - it.y!!) / yMax }
            .take(3)
        val meanRise = top.sumOf { ((it.startY!! - it.y!!) / yMax).toDouble() } / 3.0
        if (meanRise < minMeanRiseFraction) return false

        val started = top.map { it.startedAt }
        val spread = started.max() - started.min()
        if (spread > maxFingerSpreadMs) return false
        val duration = timeMs - started.min()
        if (duration > maxGestureDurationMs) return false

        triggered = true
        return true
    }

    /** getevent -lt 的数值是十六进制（例如 ffffffff 表示 -1）。 */
    private fun parseHex(raw: String): Int? =
        raw.trim().toLongOrNull(16)?.toInt()
}