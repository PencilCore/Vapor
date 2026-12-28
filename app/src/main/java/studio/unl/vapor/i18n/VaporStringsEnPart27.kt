// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 27（服务商模型页：拉取模型默认停用的提示；悬浮胶囊：隐藏按钮）。 */
internal fun vEnExact27(): Map<String, String> = mapOf(
    "隐藏" to "Hide",
    "程序日志" to "Program log",
    "复制全部日志" to "Copy all logs",
    "刷新日志" to "Refresh logs",
    "正在读取程序日志…" to "Reading program log…",
    "暂无程序日志" to "No program log",
    "当前系统可能限制了应用读取自身日志" to "The system may restrict the app from reading its own logs",
    "仅包含 Vapor 本应用的运行日志（Android logcat，最多最近 1200 行）。日志可能包含请求地址或工具参数等运行信息。" to "Only runtime logs from Vapor itself (Android logcat, latest 1200 lines at most). Logs may contain runtime details such as request URLs or tool arguments.",
    "复制失败，请重试" to "Copy failed, please try again",
    "最近日志" to "Recent logs",
    "导出日志" to "Export log",
    "分享日志" to "Share log",
    "会话日志" to "Session log",
    "复制 Markdown" to "Copy Markdown",
    "复制日志" to "Copy log",
    "含耗时、Token、工具调用与错误详情，用于排查问题" to "Includes duration, tokens, tool calls and error details for troubleshooting",
    "按 Markdown 语法复制全部内容" to "Copy all content in Markdown syntax",
    "含诊断信息，按当前档位脱敏后写入剪贴板" to "Includes diagnostics; redacted at the current level before copying",
    "日志过长，复制失败，请改用导出日志" to "Log too long to copy; use Export log instead",
)

internal fun vEnPattern27(): List<Pair<String, String>> = listOf(
    "获取到 {} 个模型（默认未启用）" to "Fetched {} models (disabled by default)",
    "新增 {} 个模型（默认未启用），并补全已有模型的上下文长度等信息" to "Added {} models (disabled by default) and filled context length etc. for existing ones",
    "已复制日志（{} 字）" to "Copied log ({} chars)",
    "已复制 Markdown（{} 字）" to "Copied Markdown ({} chars)",
    "读取程序日志失败：{}" to "Failed to read program log: {}",
)