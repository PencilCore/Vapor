// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor

import com.pencilcore.vapor.core.ThinkingLevel

/** 「Vapor 自身控制」工具组 id。 */
internal const val VAPOR_TOOL_GROUP = "vapor"

private fun normalizeKey(raw: String?): String =
    raw.orEmpty().trim().lowercase().replace('-', '_').replace(' ', '_')

/** 页面标识 → 中文说明（vapor_get_state 只读展示当前页面）。 */
internal fun selfPageLabel(raw: String): String = when (raw) {
    "home" -> "主界面"
    "virtual" -> "虚拟屏页"
    "chat" -> "对话页"
    "workspace" -> "工作台页"
    "model_sheet" -> "模型面板"
    "settings" -> "设置页"
    "memory" -> "记忆"
    "usage" -> "用量统计"
    else -> raw
}

/**
 * 设置页分区名 → 设置页内部深度。
 * 0 首页 / 1 模型服务 / 3 外观 / 4 触感 / 25 显示与文字（原 5 聊天行距 + 25 界面与字体）/ 6 与 22 均为网络能力（联网搜索 + 浏览器合并页，旧分区名兼容）/ 14 隐私（工具调用审批、外部 MCP 调用）/ 17 权限（系统级授权：普通 / 无障碍 / Shizuku / Root）/ 18 性能与省电（原「省电策略」，含加速模式）/ 21 通知 / 23 终端 / 24 备份与恢复 / 26 清空数据 / 27 提示词 / 29 工具 / 30 技能 / 31 上下文压缩 / 32 子 Agent / 33 设备能力 / 34 程序日志 / 35 模型重试 / 28 存储管理（资源管理 / 备份与恢复 / 清空数据的聚合页）。
 * 旧分区名 approval / 工具权限 等统一映射到 14（隐私），permissions / 权限 等映射到 17（权限），避免再出现第二处权限入口。
 */
internal fun settingsDepthForSection(section: String?): Int? = when (normalizeKey(section ?: "root")) {
    "", "root", "home", "设置首页", "首页" -> 0
    "providers", "provider", "models", "model_service", "provider_list", "模型服务", "服务商", "提供商" -> 1
    "appearance", "theme", "外观", "主题", "外观与主题" -> 3
    "haptic", "haptic_feedback", "feedback", "触感", "触感反馈" -> 4
    // 原「聊天行距」「界面与字体」两页已合并成「显示与文字」（25），旧分区名统一落到 25。
    "chat_typography", "typography", "line_height", "chat_line_height", "行距", "聊天行距", "排版",
    "display_scale", "scale", "ui_scale", "font_scale", "zoom", "界面缩放", "界面与字体", "缩放", "字体", "字体大小", "显示缩放",
    "display_text", "显示与文字", "文字", "显示" -> 25
    "web_search", "web", "search", "联网搜索", "搜索" -> 6
    "network", "network_capability", "网络能力" -> 22
    "tool_approval", "approval", "tool_permissions", "工具权限", "确认" -> 14
    "privacy", "privacy_permissions", "隐私", "隐私与权限", "权限与隐私", "脱敏" -> 14
    "permissions", "permission", "权限", "设备权限", "权限中心", "权限与能力" -> 17
    "voice", "speech", "offline_voice", "离线语音", "语音", "朗读" -> 8
    "logo_toy", "toy", "logotoy", "我的vapor", "myvapor", "摸摸vapor", "小玩具", "玩具", "摸摸" -> 9
    "knowledge", "知识库", "memory_knowledge", "记忆与知识", "库" -> 10
    "resources", "resource", "resource_manager", "资源管理", "资源", "模型资源" -> 11
    "system_helper", "systemhelper", "assistant", "default_assistant", "helper", "系统小帮手", "小帮手", "默认助理", "系统助理" -> 12
    "linux", "linux_sandbox", "linux_tools", "linux_env", "sandbox", "linux_工具环境", "linux工具环境", "linux_沙盒", "linux沙盒" -> 13
    "browser", "browser_settings", "web_browser", "浏览器", "浏览器设置" -> 22
    "terminal", "terminal_settings", "终端", "终端设置" -> 23
    "small_model", "smallmodel", "small_models", "backup_model", "backupmodel", "substitute_model", "小模型", "小模型设置", "替补模型", "替补模型设置" -> 15
    "persona", "personas", "人格", "人格设定", "人设" -> 16
    // 原「省电策略」+「加速模式」已合并成「性能与省电」（18），旧分区名统一落到 18。
    "power_save", "powersave", "power", "battery", "省电", "省电策略", "省电模式",
    "performance", "performance_power", "speed_mode", "speedmode", "speed", "加速", "加速模式", "性能", "性能与省电", "性能与省电设置" -> 18
    "prompt", "prompt_page", "提示词", "提示词页" -> 27
    "tools", "tool", "tool_settings", "工具", "工具页", "工具设置" -> 29
    "skills", "skill", "skill_settings", "技能", "技能页" -> 30
    "context", "compaction", "context_compaction", "上下文", "上下文压缩", "压缩" -> 31
    "subagent", "sub_agent", "subagents", "子agent", "子代理", "子_agent" -> 32
    "capabilities", "capability", "device_capabilities", "设备能力" -> 33
    // 「编排」页已拆分进设置 → 能力；旧分区名回到设置首页，具体子页用上面的分区名直达。
    "orchestration", "orchestrate", "agent_orchestration", "编排", "编排页", "编排设置" -> 0
    "storage", "storage_hub", "storage_manager", "storage_management", "存储", "存储管理", "存储与关于" -> 28
    "program_log", "app_log", "logs", "程序日志", "应用日志", "运行日志" -> 34
    "model_retry", "modelretry", "retry", "retry_policy", "模型重试", "重试", "重试策略", "重试时长", "重试等待", "自动重试" -> 35
    "notification", "notifications", "notify", "通知", "通知设置", "提醒", "通知与提醒" -> 21
    "virtual_display", "virtualdisplay", "virtual_screen", "virtualscreen", "display", "虚拟屏", "虚拟屏设置" -> 19
    "mcp", "mcp_settings", "mcp_server", "mcp_client", "mcp设置" -> 20
    "backup", "backup_restore", "restore", "备份", "备份与恢复", "恢复", "导出备份", "导入备份" -> 24
    "clear_data", "cleardata", "clear", "wipe", "清空数据", "清除数据", "清理数据", "清空", "删除数据" -> 26
    else -> null
}

/** 思考强度别名解析；未知返回 null。 */
internal fun parseSelfThinking(raw: String?): ThinkingLevel? {
    val key = normalizeKey(raw)
    if (key.isEmpty()) return null
    ThinkingLevel.fromWire(raw?.trim())?.let { return it }
    return when (key) {
        "off", "关", "关闭", "none" -> ThinkingLevel.OFF
        "default", "默认" -> ThinkingLevel.DEFAULT
        "minimal", "极低", "最低" -> ThinkingLevel.MINIMAL
        "low", "低" -> ThinkingLevel.LOW
        "medium", "med", "中", "中等" -> ThinkingLevel.MEDIUM
        "high", "高" -> ThinkingLevel.HIGH
        "xhigh", "extra_high", "极高", "超高" -> ThinkingLevel.XHIGH
        "max", "最高", "最大" -> ThinkingLevel.MAX
        else -> null
    }
}

/** 强调色别名解析；未知返回 null。 */
internal fun parseSelfAccent(raw: String?): AccentColor? {
    val key = normalizeKey(raw)
    return when (key) {
        "white", "白", "白色" -> AccentColor.WHITE
        "blue", "蓝", "蓝色" -> AccentColor.BLUE
        "teal", "青", "青色" -> AccentColor.TEAL
        "green", "绿", "绿色" -> AccentColor.GREEN
        "yellow", "黄", "黄色" -> AccentColor.YELLOW
        "orange", "橙", "橙色" -> AccentColor.ORANGE
        "red", "红", "红色" -> AccentColor.RED
        "pink", "粉", "粉色" -> AccentColor.PINK
        "purple", "紫", "紫色" -> AccentColor.PURPLE
        else -> null
    }
}

/** 百分比参数（0–100）或比例（0–1）统一归一为 0–1 比例。 */
internal fun normalizeSelfPercent(value: Double): Float {
    if (!value.isFinite()) return 0f
    val fraction = if (value > 1.0) value / 100.0 else value
    return normalizeUnitFraction(fraction.toFloat())
}

internal fun parseSelfHapticBeat(raw: String?): HapticBeat? = when (normalizeKey(raw)) {
    "char", "character", "跟字", "跟手", "打字" -> HapticBeat.CHAR
    "soft", "舒缓", "慢" -> HapticBeat.SOFT
    "punctuation", "punct", "仅标点", "标点" -> HapticBeat.PUNCTUATION
    else -> null
}

internal fun parseSelfHapticStrength(raw: String?): HapticStrength? = when (normalizeKey(raw)) {
    "light", "轻" -> HapticStrength.LIGHT
    "medium", "med", "中", "中等" -> HapticStrength.MEDIUM
    "strong", "重", "强" -> HapticStrength.STRONG
    else -> null
}

internal fun parseSelfHapticMotor(raw: String?): HapticMotor? = when (normalizeKey(raw)) {
    "linear", "lra", "线性", "线性马达" -> HapticMotor.LINEAR
    "eccentric", "erm", "转子", "转子马达", "偏心" -> HapticMotor.ECCENTRIC
    else -> null
}

/** 工具审批确认方式别名解析；返回内置模板 id（ASK / AUTO / FULL）或 null（自定义模板由注册表按模板 id / 名称匹配）。 */
internal fun parseSelfApprovalMode(raw: String?): String? = when (normalizeKey(raw)) {
    "ask", "confirm", "on_demand", "按需确认", "按需", "弹窗确认" -> ToolApprovalSettings.MODE_ASK
    "auto", "no_confirm", "none", "无需确认", "不需要确认", "免确认", "自动放行" -> ToolApprovalSettings.MODE_AUTO
    "full", "all", "yolo", "全部放行", "全部允许", "全部通过", "放行" -> ToolApprovalSettings.MODE_FULL
    else -> null
}