// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.mcp

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import studio.unl.vapor.McpSecuritySettings

/**
 * 外部 MCP 访问档位的唯一判定入口（off / read_only / standard / full）。
 * - 永久禁止清单：任何档位都不对外、不出现在 tools/list；
 * - read_only：只读观察类 + display 只读动作；
 * - standard：安全集 + 虚拟屏操作（敏感页由桥接层请求用户确认）；
 * - full：安全集 + vapor_task + 其余非永久禁止工具（敏感页允许，带 warning）；
 * - excludedTools 只做减法。
 */
object McpPermissionGate {
    /** 任何档位都不对外暴露：命令 / Root / 系统设置 / 剪贴板 / Vapor 自控 / 主屏前台操控 / 交互提问。 */
    private val PERMANENT_DENY_EXACT = setOf(
        "run_command",
        "root_command",
        "clipboard_read",
        "clipboard_write",
        "ask_question",
        "terminal",
    )
    private val PERMANENT_DENY_PREFIXES = listOf(
        "root_",
        "system_settings_",
        "clipboard_",
        "vapor_",
        "foreground_",
        "mcp__",
    )

    /** read_only 档允许的只读观察工具。 */
    val READ_ONLY_TOOLS: Set<String> = setOf(
        "get_battery_status",
        "get_network_status",
        "get_storage_status",
        "list_apps",
        "web_search",
        "web_fetch",
        "memory_read",
        "kb_tag_list",
        "kb_tag_get",
        "kb_entry_list",
        "get_time",
    )

    /** read_only 档 display 只允许的只读动作。 */
    val READ_ONLY_DISPLAY_ACTIONS: Set<String> = setOf("ui", "screenshot", "list")

    /** standard 档的安全集（含虚拟屏 display 操作）。 */
    val STANDARD_TOOLS: Set<String> = setOf(
        "display",
        "get_battery_status",
        "get_network_status",
        "get_storage_status",
        "list_apps",
        "open_app",
        "read_screen",
        "web_search",
        "web_fetch",
        "memory_read",
        "memory_write",
        "get_time",
    )

    /** vapor_task 系列：仅 full 档。 */
    val TASK_TOOLS: Set<String> = setOf("vapor_task", "vapor_task_status", "vapor_task_cancel")

    /** display 里会改变界面 / 输入内容的动作（需要做敏感页检查；read_only 一律禁止）。 */
    val DISPLAY_MUTATING_ACTIONS: Set<String> = setOf(
        "open_app", "tap", "double_tap", "long_press", "swipe", "text", "delete", "key", "sequence", "restart", "rotate", "recall", "close",
    )

    fun isPermanentlyForbidden(name: String): Boolean {
        // vapor_task* 是我们自己对外提供的受控任务入口（仅 full 档），不受 vapor_ 自控前缀影响。
        if (name in TASK_TOOLS) return false
        if (name in PERMANENT_DENY_EXACT) return true
        return PERMANENT_DENY_PREFIXES.any { name.startsWith(it) }
    }

    /** 某档位（不含 excludedTools）是否允许调用该工具。 */
    fun levelAllows(level: String, name: String): Boolean {
        if (isPermanentlyForbidden(name)) return false
        return when (level) {
            McpSecuritySettings.LEVEL_READ_ONLY -> name in READ_ONLY_TOOLS || name == "display"
            McpSecuritySettings.LEVEL_STANDARD -> name in STANDARD_TOOLS
            McpSecuritySettings.LEVEL_FULL -> true
            else -> false
        }
    }

    fun visible(level: String, excludedTools: Set<String>, name: String): Boolean =
        level != McpSecuritySettings.LEVEL_OFF && name !in excludedTools && levelAllows(level, name)

    /** 某次调用的判定结果。 */
    sealed interface Decision {
        data object Allow : Decision
        data class Deny(val reason: String) : Decision
        data class NeedsApproval(val reason: String) : Decision
    }

    fun decide(level: String, excludedTools: Set<String>, name: String, arguments: JsonObject): Decision {
        if (level == McpSecuritySettings.LEVEL_OFF) return Decision.Deny("外部 MCP 调用已关闭")
        if (isPermanentlyForbidden(name)) return Decision.Deny("工具 $name 在永久禁止清单里，任何档位都不对外暴露")
        if (name in excludedTools) return Decision.Deny("工具 $name 已被用户在高级设置里排除")
        if (!levelAllows(level, name)) {
            val label = when (level) {
                McpSecuritySettings.LEVEL_READ_ONLY -> "只读档"
                McpSecuritySettings.LEVEL_STANDARD -> "标准档"
                McpSecuritySettings.LEVEL_FULL -> "完全档"
                else -> level
            }
            return Decision.Deny("当前访问档位（$label）不允许调用 $name")
        }
        if (name == "display" && level == McpSecuritySettings.LEVEL_READ_ONLY) {
            val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
            if (action !in READ_ONLY_DISPLAY_ACTIONS) {
                return Decision.Deny("只读档的 display 只允许 ui / screenshot / list 动作，不允许 $action")
            }
        }
        if (name in TASK_TOOLS && level != McpSecuritySettings.LEVEL_FULL) {
            return Decision.Deny("$name 仅在完全档开放")
        }
        return Decision.Allow
    }

    /** display 是否属于会改变界面状态的交互动作。 */
    fun isMutatingDisplayCall(name: String, arguments: JsonObject): Boolean {
        if (name != "display") return false
        val action = (arguments["action"] as? JsonPrimitive)?.contentOrNull.orEmpty().trim()
        return action in DISPLAY_MUTATING_ACTIONS
    }

    /** 敏感页关键词：命中即视为支付 / 转账 / 登录 / 验证码 / 风控等需要用户确认的页面。 */
    private val SENSITIVE_PAGE_RULES: List<Pair<String, List<String>>> = listOf(
        "支付 / 付款" to listOf("确认支付", "立即支付", "确认付款", "立即付款", "收付款", "付款码", "免密支付", "支付密码", "输入支付"),
        "转账 / 提现" to listOf("确认转账", "立即转账", "转账金额", "提现", "确认充值", "立即充值"),
        "登录 / 身份验证" to listOf("登录密码", "验证码登录", "密码登录", "账号登录", "授权登录", "扫码登录", "身份验证", "人脸识别", "指纹验证", "安全验证"),
        "验证码" to listOf("短信验证码", "输入验证码", "获取验证码", "动态码", "校验码"),
        "风控" to listOf("风控", "风险提示", "银行预留手机号", "银行卡密码", "交易密码"),
    )

    /** 识别当前页面文本是否属于敏感页；返回命中类别说明，不命中返回 null。 */
    fun sensitivePageReason(screenText: String): String? {
        if (screenText.isBlank()) return null
        for ((label, words) in SENSITIVE_PAGE_RULES) {
            if (words.any { screenText.contains(it, ignoreCase = true) }) return label
        }
        return null
    }

    /** 供「隐私 → 外部 MCP 调用」高级折叠展示：当前档位允许的工具（registry 里已启用的）。 */
    fun allowedToolNames(level: String, excludedTools: Set<String>, enabledRegistryNames: List<String>): List<String> {
        val out = enabledRegistryNames.filter { visible(level, excludedTools, it) }
        if (level == McpSecuritySettings.LEVEL_FULL) {
            // vapor_task 等内置任务工具不在 registry 里，单独列出。
            val extras = TASK_TOOLS.filter { it !in excludedTools && it !in out }
            return out + extras
        }
        return out
    }
}