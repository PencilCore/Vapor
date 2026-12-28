// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

/** 网络诊断工具（1 个）：DNS 解析 + TCP 连接耗时。 */
internal class NetworkTools(private val env: ToolEnv) {
    fun all(): List<DeviceTool> = listOf(diagnose())

    private fun diagnose(): DeviceTool = env.tool(
        name = "network_diagnose",
        label = "网络诊断",
        description = "Diagnose network connectivity: resolve DNS for a host and measure TCP connect latency to host:port (default 1.1.1.1:443).",
        parameters = toolSchema {
            put("host", stringParam("Host name or IP to test, default 1.1.1.1."))
            put("port", intParam("TCP port, default 443."))
            put("timeout_ms", intParam("Timeout in milliseconds, default 3000, max 10000."))
        },
        capability = DeviceCapability.NETWORK,
        group = "network",
    ) { params ->
        val host = params.stringArg("host")?.trim().orEmpty().ifEmpty { "1.1.1.1" }
        val port = (params.intArg("port") ?: 443).let { if (it in 1..65535) it else -1 }
        if (port == -1) return@tool errorResult("port 必须在 1-65535 之间")
        val timeout = (params.intArg("timeout_ms") ?: 3000).coerceIn(200, 10_000)
        if (host.length > 253 || host.any { it.isWhitespace() }) return@tool errorResult("host 格式不合法：$host")
        val lines = withContext(Dispatchers.IO) {
            val out = ArrayList<String>()
            val dnsStarted = System.nanoTime()
            val address = runCatching { java.net.InetAddress.getByName(host) }.getOrNull()
            val dnsMs = (System.nanoTime() - dnsStarted) / 1_000_000
            if (address == null) {
                out += "DNS 解析：失败（${dnsMs}ms）"
                out += "结论：无法解析主机 $host，可能没有网络连接或 DNS 不可用"
                return@withContext out
            }
            out += "DNS 解析：${address.hostAddress}（${dnsMs}ms）"
            val tcpStarted = System.nanoTime()
            val connected = runCatching {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(address, port), timeout)
                    true
                }
            }.getOrDefault(false)
            val tcpMs = (System.nanoTime() - tcpStarted) / 1_000_000
            if (connected) {
                out += "TCP 连接 $host:$port：成功（${tcpMs}ms）"
                out += "结论：网络可达，延迟正常"
            } else {
                out += "TCP 连接 $host:$port：失败或超时（${tcpMs}ms，超时阈值 ${timeout}ms）"
                out += "结论：主机可达性异常，可能存在防火墙限制、端口关闭或网络受限"
            }
            out
        }
        okResult(lines.joinToString("\n"))
    }
}