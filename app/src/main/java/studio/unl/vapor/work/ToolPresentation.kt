// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.work

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Alarm
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Bookmarks
import androidx.compose.material.icons.rounded.BatteryFull
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Casino
import androidx.compose.material.icons.rounded.Calculate
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.ListAlt
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Screenshot
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SmartToy
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Style
import androidx.compose.material.icons.rounded.Swipe
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 参数区的展示方式。 */
internal enum class ToolArgStyle { KeyValue, Command, Url, Query, None }

/** 结果区的展示方式。 */
internal enum class ToolResultStyle { Auto, Terminal, KeyValueList, Json }

/**
 * 一个工具在界面上的统一呈现规格：中文名、所属分类、图标、参数/结果样式、搜索关键词与摘要字段。
 * 时间线、工具详情、编排页与审批弹窗都从这里取，避免各处各写一套 when 映射。
 */
internal data class ToolUiSpec(
    val title: String,
    val group: String,
    val glyph: ImageVector,
    val argStyle: ToolArgStyle = ToolArgStyle.KeyValue,
    val resultStyle: ToolResultStyle = ToolResultStyle.Auto,
    val keywords: List<String> = emptyList(),
    val summaryKeys: List<String> = emptyList(),
) {
    val groupLabel: String get() = toolCategoryLabel(group)
}

private const val GroupVapor = "vapor"
private const val GroupDevice = "device"
private const val GroupSystem = "system"
private const val GroupApps = "apps"
private const val GroupActions = "actions"
private const val GroupMedia = "media"
private const val GroupNetwork = "network"
private const val GroupPersonal = "personal"
private const val GroupShell = "shell"
private const val GroupAccessibility = "accessibility"
private const val GroupRoot = "root"
private const val GroupWeb = "web"
private const val GroupTime = "time"
private const val GroupFun = "fun"
private const val GroupSkills = "skills"
private const val GroupBrowser = "browser"
private const val GroupDisplay = "display"
private const val GroupForeground = "foreground"
private const val GroupScreenshot = "screenshot"
    private const val GroupKnowledge = "knowledge"
    private const val GroupKnowledgeTags = "knowledge_tags"
    private const val GroupExperience = "experience"
    private const val GroupMemory = "memory"
private const val GroupInteraction = "interaction"
private const val GroupGoal = "goal"
private const val GroupAttachments = "attachments"

private fun spec(
    name: String,
    title: String,
    group: String,
    glyph: ImageVector,
    argStyle: ToolArgStyle = ToolArgStyle.KeyValue,
    resultStyle: ToolResultStyle = ToolResultStyle.Auto,
    keywords: List<String> = emptyList(),
    summaryKeys: List<String> = emptyList(),
): Pair<String, ToolUiSpec> = name to ToolUiSpec(title, group, glyph, argStyle, resultStyle, keywords, summaryKeys)

private val toolSpecs: Map<String, ToolUiSpec> = listOf(
    // ---- Vapor 自身控制（vapor 工具组） ----
    spec("vapor_get_state", "Vapor 状态", GroupVapor, Icons.Rounded.SmartToy, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("自身", "状态", "设置", "vapor", "self")),
    spec("vapor_get_usage", "查看总用量", GroupVapor, Icons.Rounded.Speed, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("总用量", "用量", "用量统计", "token", "tokens", "total", "消耗", "总消耗", "累计", "使用量", "usage", "stats", "vapor", "花了多少token", "用了多少token", "token消耗", "消耗多少", "费用", "多少钱", "用量情况"), summaryKeys = listOf("id", "limit")),
    spec("vapor_list_tools", "列出 Vapor 工具", GroupVapor, Icons.Rounded.Build, ToolArgStyle.Query, ToolResultStyle.KeyValueList, listOf("工具", "列表", "分组", "tools", "vapor"), listOf("group", "query")),
    spec("vapor_list_models", "列出可用模型", GroupVapor, Icons.Rounded.Search, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("模型", "列表", "models", "vapor")),
    spec("vapor_list_conversations", "列出会话", GroupVapor, Icons.Rounded.ChatBubbleOutline, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("会话", "历史", "文件夹", "conversations", "vapor")),
    spec("vapor_read_conversation", "读取会话消息", GroupVapor, Icons.Rounded.ChatBubbleOutline, keywords = listOf("会话", "历史", "消息", "对话", "记录", "正文", "读取", "conversation", "history", "messages", "read", "vapor", "之前聊", "刚才说", "刚才那条", "聊天记录", "之前说过", "找那条消息", "回顾", "前面说"), summaryKeys = listOf("id", "limit", "offset", "role")),
    spec("vapor_search_conversations", "搜索历史会话", GroupVapor, Icons.Rounded.Search, ToolArgStyle.Query, ToolResultStyle.KeyValueList, keywords = listOf("会话", "历史", "搜索", "查找", "对话", "记录", "search", "history", "conversation", "vapor", "之前聊过", "找聊天", "搜聊天记录", "以前说过", "历史记录", "找一下之前", "搜对话", "查聊天"), summaryKeys = listOf("query", "id", "role")),
        spec("vapor_manage_provider", "配置模型服务商", GroupVapor, Icons.Rounded.Tune, keywords = listOf("服务商", "模型", "添加", "配置", "本地模型", "api", "base_url", "api_key", "provider", "models", "拉取", "删除", "vapor", "接入模型", "加服务商", "配置服务商"), summaryKeys = listOf("action", "provider", "name", "base_url", "model", "select")),
    spec("vapor_search_settings", "搜索 Vapor 设置项", GroupVapor, Icons.Rounded.Search, ToolArgStyle.Query, ToolResultStyle.KeyValueList, listOf("设置", "搜索", "查找", "键", "setting", "settings", "vapor"), listOf("query", "limit")),
    spec("vapor_update_settings", "修改 Vapor 设置", GroupVapor, Icons.Rounded.Tune, keywords = listOf("设置", "改设置", "修改设置", "改一下", "外观", "主题", "强调色", "行高", "壁纸", "触感", "震动", "马达", "思考", "推理", "thinking", "effort", "思考强度", "深度思考", "思考模式", "推理强度", "权限", "确认", "审批", "豁免", "approval", "白名单", "黑名单", "模板", "工具", "启停", "分组", "toggle", "子agent", "工具搜索", "阶段进度", "联网搜索", "feature", "模型", "切换", "换模型", "切换模型", "换个模型", "model", "置顶", "加速模式", "去敏", "脱敏", "隐私", "白名单词", "图片去敏", "知识库", "记忆", "画像", "回收站", "经验库", "工具检索", "省电", "通知", "高性能", "虚拟屏数量", "悬浮球", "联网倾向", "前台倾向", "附件", "浏览器", "终端", "语音", "朗读", "语速", "音色", "tts", "asr", "热词", "zonos", "mcp", "服务器", "端口", "令牌", "token", "闪记", "三指", "小帮手", "唤醒", "我的vapor", "我的 Vapor", "宠物", "鲸鱼", "logo", "小玩具", "linux", "镜像", "appearance", "haptic", "vapor"), summaryKeys = listOf("changes")),
    spec("vapor_manage_conversation", "管理 Vapor 会话", GroupVapor, Icons.Rounded.ChatBubbleOutline, keywords = listOf("会话", "重命名", "置顶", "删除", "文件夹", "移动", "批量", "conversation", "folder", "delete", "vapor", "改标题", "重命名对话", "删对话", "整理会话", "新建文件夹"), summaryKeys = listOf("action", "title", "id", "ids", "folder_id", "folder_name")),
    spec("vapor_manage_persona", "管理 Vapor 人格", GroupVapor, Icons.Rounded.Contacts, keywords = listOf("人格", "persona", "人设", "角色卡", "角色扮演", "酒馆", "sillytavern", "新建人格", "添加人格", "创建人格", "增加人格", "修改人格", "编辑人格", "删除人格", "切换人格", "选用人格", "开场白", "世界书", "lorebook", "角色设定", "vapor"), summaryKeys = listOf("action", "id", "name")),
    // ---- 模型价格（用量费用化：查价 / 写回价格） ----
    spec("vapor_get_prices", "查看模型价格", GroupVapor, Icons.Rounded.Speed, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("价格", "定价", "单价", "费用", "花费", "多少钱", "pricing", "price", "cost", "token价格", "未定价", "模型价格", "计费", "报价", "成本", "官方定价", "多少钱一百万"), summaryKeys = listOf()),
    spec("vapor_set_model_price", "写入模型价格", GroupVapor, Icons.Rounded.Tune, keywords = listOf("价格", "定价", "单价", "费用", "写入价格", "设置价格", "填价格", "pricing", "price", "set price", "模型价格", "报价"), summaryKeys = listOf("model", "provider", "input", "output", "currency", "source")),
    // ---- 技能管理（查看 / 读取 / 安装 / 保存 / 启停 / 删除） ----
    spec("vapor_list_skills", "列出技能", GroupVapor, Icons.Rounded.FolderOpen, keywords = listOf("技能", "skill", "skills", "已安装技能", "技能列表", "装了什么技能", "有哪些技能", "装了哪些技能"), summaryKeys = listOf("query")),
    spec("vapor_read_skill", "读取技能正文", GroupVapor, Icons.Rounded.FolderOpen, keywords = listOf("技能", "skill", "技能正文", "查看技能", "读取技能", "看技能内容"), summaryKeys = listOf("name")),
    spec("vapor_install_skill", "安装技能", GroupVapor, Icons.Rounded.FolderOpen, keywords = listOf("技能", "skill", "安装技能", "导入技能", "添加技能", "装技能", "install skill", "skill.md", "github", "zip", "安装", "导入"), summaryKeys = listOf("url", "name", "description")),
    spec("vapor_save_skill", "保存技能", GroupVapor, Icons.Rounded.FolderOpen, keywords = listOf("技能", "skill", "保存技能", "新建技能", "创建技能", "写技能", "编辑技能", "save skill", "做个技能", "做成技能"), summaryKeys = listOf("name", "description")),
    spec("vapor_set_skill_enabled", "启停技能", GroupVapor, Icons.Rounded.Tune, keywords = listOf("技能", "skill", "启用技能", "禁用技能", "停用技能", "开关技能", "enable skill", "disable skill"), summaryKeys = listOf("name", "enabled")),
    spec("vapor_delete_skill", "删除技能", GroupVapor, Icons.Rounded.Lock, keywords = listOf("技能", "skill", "删除技能", "移除技能", "卸载技能", "delete skill", "remove skill"), summaryKeys = listOf("name")),

    // ---- 演示 / 联网 / 编排内置 ----
    spec("get_time", "获取时间", GroupTime, Icons.Rounded.Schedule, ToolArgStyle.None, keywords = listOf("时间", "日期", "time", "date"), summaryKeys = listOf("timezone")),
    spec("device_info", "设备信息", GroupDevice, Icons.Rounded.Smartphone, ToolArgStyle.None, keywords = listOf("设备", "机型", "device"), summaryKeys = listOf("field")),
    spec("get_device_info", "设备信息", GroupDevice, Icons.Rounded.Smartphone, ToolArgStyle.None, keywords = listOf("设备", "机型", "device")),
    spec("roll_dice", "掷骰子", GroupFun, Icons.Rounded.Casino, keywords = listOf("骰子", "随机", "dice"), summaryKeys = listOf("sides", "count")),
    spec("web_search", "联网搜索", GroupWeb, Icons.Rounded.Search, ToolArgStyle.Query, ToolResultStyle.KeyValueList, keywords = listOf("搜索", "网页", "search", "web", "搜一下", "查一下", "网上搜", "网上查", "百度一下", "谷歌一下", "帮我搜", "搜资料", "查资料", "搜索一下"), summaryKeys = listOf("query")),
    spec("web_fetch", "读取网页", GroupWeb, Icons.Rounded.Language, ToolArgStyle.Url, ToolResultStyle.Auto, keywords = listOf("网页", "抓取", "fetch", "url", "打开网页", "打开网站", "看网页", "读网页", "网页内容", "网页正文"), summaryKeys = listOf("url")),
    spec("tool_search", "搜索工具", GroupSkills, Icons.Rounded.Search, ToolArgStyle.Query, keywords = listOf("工具搜索", "tool search"), summaryKeys = listOf("query")),
    spec("load_skill", "加载技能", GroupSkills, Icons.Rounded.FolderOpen, keywords = listOf("技能", "skill"), summaryKeys = listOf("name")),
    spec("subagent", "子 Agent", GroupSkills, Icons.Rounded.SmartToy, keywords = listOf("子agent", "subagent"), summaryKeys = listOf("prompt")),
    // ---- 交互：向用户提问并等待选择 ----
    spec(
        "ask_question",
        "询问用户",
        GroupInteraction,
        Icons.Rounded.ChatBubbleOutline,
        ToolArgStyle.KeyValue,
        ToolResultStyle.KeyValueList,
        keywords = listOf("提问", "询问", "问题", "选择", "澄清", "确认", "ask", "question", "clarify"),
        summaryKeys = listOf("questions"),
    ),

    // ---- 交付：把模型产出的文件 / 图片发到聊天（图片预览 + 文件卡片） ----
    spec(
        "deliver_files",
        "发送文件",
        GroupAttachments,
        Icons.Rounded.Send,
        ToolArgStyle.KeyValue,
        ToolResultStyle.KeyValueList,
        keywords = listOf("发送文件", "发文件", "发给用户", "交付", "产出", "文件", "图片", "导出", "保存为", "deliver", "send file", "present", "attach", "card"),
        summaryKeys = listOf("paths"),
    ),

    // ---- 设备状态（原有 11 个） ----
    spec("get_battery_status", "电池状态", GroupDevice, Icons.Rounded.BatteryFull, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("电量", "电池", "充电", "battery", "还有多少电", "电量多少", "还剩多少电", "电池电量")),
    spec("get_network_status", "网络状态", GroupDevice, Icons.Rounded.Wifi, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("网络", "wifi", "联网", "network", "有没有网", "有网吗", "网络状态", "联网状态")),
    spec("get_storage_status", "存储状态", GroupDevice, Icons.Rounded.Storage, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("存储", "空间", "storage")),
    spec("clipboard_read", "读取剪贴板", GroupDevice, Icons.Rounded.ContentPaste, ToolArgStyle.None, keywords = listOf("剪贴板", "clipboard", "剪贴板内容", "复制的内容", "剪贴板里", "刚才复制的")),
    spec("clipboard_write", "写入剪贴板", GroupDevice, Icons.Rounded.ContentPaste, keywords = listOf("剪贴板", "clipboard", "复制到剪贴板", "存到剪贴板", "写剪贴板", "帮我复制"), summaryKeys = listOf("text")),
    spec("list_apps", "搜索应用", GroupApps, Icons.Rounded.Apps, ToolArgStyle.Query, ToolResultStyle.KeyValueList, listOf("应用", "app", "列表", "搜索应用", "找应用", "应用搜索", "打开应用", "包名", "search apps", "launch", "装了什么应用", "有什么应用", "找软件", "搜应用", "应用列表"), summaryKeys = listOf("query")),
    spec("open_app", "打开应用", GroupApps, Icons.Rounded.Apps, keywords = listOf("打开", "应用", "启动", "launch", "open app", "应用名", "开应用", "打开软件", "开个应用", "启动软件", "帮我打开应用", "打开这个应用"), summaryKeys = listOf("target")),
    spec("open_url", "打开链接", GroupApps, Icons.Rounded.Link, ToolArgStyle.Url, keywords = listOf("浏览器", "链接", "url", "打开网页", "打开网站", "访问网址", "跳转链接"), summaryKeys = listOf("url")),
    spec("run_command", "本机命令", GroupShell, Icons.Rounded.Terminal, ToolArgStyle.Command, ToolResultStyle.Terminal, keywords = listOf("终端", "命令", "shell", "command", "跑命令", "执行命令", "命令行", "系统命令"), summaryKeys = listOf("command")),
    spec("terminal", "终端命令", GroupShell, Icons.Rounded.Terminal, ToolArgStyle.Command, ToolResultStyle.Terminal, keywords = listOf("终端", "命令", "shell", "command", "terminal", "会话", "exec", "跑命令", "执行命令", "命令行", "跑个脚本", "脚本", "shell命令"), summaryKeys = listOf("action", "command", "session_id", "cwd")),
    spec("read_screen", "屏幕读取", GroupAccessibility, Icons.Rounded.Visibility, ToolArgStyle.None, ToolResultStyle.Terminal, keywords = listOf("读屏", "屏幕", "无障碍", "screen", "当前屏幕", "看看屏幕", "看屏幕", "屏幕上", "屏幕内容", "界面内容", "屏幕里有什么")),
    spec("root_command", "Root 命令", GroupRoot, Icons.Rounded.Lock, ToolArgStyle.Command, ToolResultStyle.Terminal, keywords = listOf("root", "su", "管理员", "root权限", "超级用户", "提权", "管理员权限"), summaryKeys = listOf("command")),

    // ---- 系统信息（9） ----
    spec("get_memory_status", "内存状态", GroupSystem, Icons.Rounded.Memory, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("内存", "RAM", "运行内存", "memory")),
    spec("get_cpu_info", "CPU 信息", GroupSystem, Icons.Rounded.Speed, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("处理器", "cpu", "频率")),
    spec("get_screen_info", "屏幕信息", GroupSystem, Icons.Rounded.Smartphone, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("分辨率", "刷新率", "亮度", "screen")),
    spec("get_wifi_info", "Wi-Fi 信息", GroupSystem, Icons.Rounded.Wifi, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("wifi", "信号", "ssid", "ip")),
    spec("get_uptime", "开机时长", GroupSystem, Icons.Rounded.Schedule, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("开机", "运行时间", "uptime")),
    spec("list_sensors", "传感器列表", GroupSystem, Icons.Rounded.Sensors, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("传感器", "sensor", "陀螺仪", "加速度")),
    spec("get_thermal_status", "温度状态", GroupSystem, Icons.Rounded.Thermostat, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("温度", "发热", "过热", "thermal")),
    spec("get_graphics_info", "图形信息", GroupSystem, Icons.Rounded.Info, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("GPU", "OpenGL", "图形", "graphics")),
    spec("get_network_traffic", "流量统计", GroupSystem, Icons.Rounded.NetworkCheck, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("流量", "traffic", "网速")),
    spec("get_device_state", "设备状态", GroupDevice, Icons.Rounded.BatteryFull, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("电量", "充电", "省电模式", "亮度", "息屏", "飞行模式", "power", "device state", "手机状态", "当前状态", "省电", "屏幕常亮")),
    spec("system_settings", "系统设置", GroupSystem, Icons.Rounded.Settings, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, listOf("系统设置", "省电模式", "low_power", "息屏时间", "插电常亮", "system settings", "省电", "充电常亮", "息屏", "屏幕常亮", "自动锁屏", "飞行模式", "改设置"), summaryKeys = listOf("action", "key", "value")),

    // ---- 应用（4） ----
    spec("get_app_info", "应用详情", GroupApps, Icons.Rounded.Info, keywords = listOf("应用", "版本", "安装时间", "app", "package"), summaryKeys = listOf("package")),
    spec("list_packages", "包列表", GroupApps, Icons.Rounded.Apps, ToolArgStyle.Query, ToolResultStyle.KeyValueList, listOf("包名", "应用", "package"), summaryKeys = listOf("query", "include_system")),
    spec("get_app_permissions", "应用权限", GroupApps, Icons.Rounded.Lock, keywords = listOf("权限", "应用", "permission"), summaryKeys = listOf("package")),
    spec("open_app_settings", "应用设置页", GroupApps, Icons.Rounded.Settings, keywords = listOf("应用信息", "设置", "app settings"), summaryKeys = listOf("package")),

    // ---- 系统操作（10） ----
    spec("open_settings", "打开设置", GroupActions, Icons.Rounded.Settings, keywords = listOf("系统设置", "wifi", "蓝牙", "设置", "settings", "打开系统设置", "系统设置页", "wifi设置", "蓝牙设置"), summaryKeys = listOf("section")),
    spec("share_text", "分享文本", GroupActions, Icons.Rounded.Share, keywords = listOf("分享", "share", "分享给", "发给"), summaryKeys = listOf("text", "title")),
    spec("dial_number", "拨号", GroupActions, Icons.Rounded.Dialpad, keywords = listOf("电话", "拨号", "dial", "tel", "打电话", "打个电话", "拨个号"), summaryKeys = listOf("number")),
    spec("compose_sms", "写短信", GroupActions, Icons.Rounded.Sms, keywords = listOf("短信", "sms", "发短信", "写条短信"), summaryKeys = listOf("number", "body")),
    spec("send_email", "写邮件", GroupActions, Icons.Rounded.Email, keywords = listOf("邮件", "email", "mail", "发邮件", "写封邮件"), summaryKeys = listOf("to", "subject")),
    spec("create_calendar_event", "新建日程", GroupActions, Icons.Rounded.CalendarMonth, keywords = listOf("日历", "日程", "calendar", "event", "加日程", "安排日程", "记日程", "新增日程"), summaryKeys = listOf("title", "begin")),
    spec("set_alarm", "设置闹钟", GroupActions, Icons.Rounded.Alarm, keywords = listOf("闹钟", "alarm", "定闹钟", "定个闹钟", "闹钟定", "叫我起床"), summaryKeys = listOf("label", "hour")),
    spec("set_timer", "定时器", GroupActions, Icons.Rounded.Timer, keywords = listOf("定时器", "计时器", "倒计时", "计时", "关闭定时器", "取消定时器", "取消倒计时", "停止定时器", "停止倒计时", "关闭倒计时", "timer", "countdown", "cancel timer", "stop timer", "定时", "提醒"), summaryKeys = listOf("action", "duration", "minutes", "seconds", "label")),
    spec("open_map", "打开地图", GroupActions, Icons.Rounded.LocationOn, keywords = listOf("地图", "位置", "导航", "map"), summaryKeys = listOf("label", "query", "latitude")),
    spec("post_notification", "发送通知", GroupActions, Icons.Rounded.Notifications, keywords = listOf("通知", "notification"), summaryKeys = listOf("title", "text")),

    // ---- 声音与硬件（5） ----
    spec("get_volume_status", "音量状态", GroupMedia, Icons.Rounded.VolumeUp, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("音量", "静音", "振动", "volume")),
    spec("set_volume", "调节音量", GroupMedia, Icons.Rounded.VolumeUp, keywords = listOf("音量", "声音", "volume"), summaryKeys = listOf("volume", "stream")),
    spec("vibrate", "振动", GroupMedia, Icons.Rounded.Vibration, keywords = listOf("振动", "震动", "vibrate"), summaryKeys = listOf("duration_ms")),
    spec("toggle_torch", "手电筒", GroupMedia, Icons.Rounded.FlashlightOn, keywords = listOf("手电筒", "闪光灯", "torch", "flashlight"), summaryKeys = listOf("on")),
    spec("set_brightness", "调节亮度", GroupMedia, Icons.Rounded.BrightnessHigh, keywords = listOf("亮度", "屏幕", "brightness"), summaryKeys = listOf("percent")),

    // ---- 网络诊断（1） ----
    spec("network_diagnose", "网络诊断", GroupNetwork, Icons.Rounded.NetworkCheck, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("网络", "延迟", "dns", "ping", "诊断"), summaryKeys = listOf("host")),

    // ---- 个人数据（7） ----
    spec("get_location", "当前位置", GroupPersonal, Icons.Rounded.LocationOn, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("定位", "位置", "经纬度", "location", "gps", "我在哪", "现在在哪", "当前位置")),
    spec("list_calendar_events", "日历事件", GroupPersonal, Icons.Rounded.CalendarMonth, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("日历", "日程", "calendar", "有什么安排", "日程安排", "最近日程"), summaryKeys = listOf("days")),
    spec("search_contacts", "搜索联系人", GroupPersonal, Icons.Rounded.Contacts, ToolArgStyle.Query, ToolResultStyle.KeyValueList, listOf("联系人", "通讯录", "contacts", "查联系人", "找号码", "翻通讯录"), summaryKeys = listOf("query")),
    spec("list_notifications", "读取通知", GroupPersonal, Icons.Rounded.Notifications, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("通知", "notification", "有什么通知", "看通知", "未读通知", "通知栏")),
    spec("list_call_logs", "通话记录", GroupPersonal, Icons.Rounded.Call, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("通话", "电话", "call log", "谁打来的", "未接来电", "通话记录"), summaryKeys = listOf("limit")),
    spec("list_photos", "相册列表", GroupPersonal, Icons.Rounded.PhotoLibrary, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("相册", "照片", "图片", "photo", "看照片", "找照片", "相册里"), summaryKeys = listOf("limit")),
    spec("list_sms", "读取短信", GroupPersonal, Icons.Rounded.Sms, ToolArgStyle.None, ToolResultStyle.KeyValueList, listOf("短信", "sms", "看短信", "收到的短信"), summaryKeys = listOf("address", "limit")),

    // ---- 无障碍动作（6） ----
    spec("click_text", "点击文字", GroupAccessibility, Icons.Rounded.TouchApp, keywords = listOf("点击", "控件", "无障碍", "click", "tap", "点按钮", "按钮", "点文字", "点那个", "点这个", "按文字点"), summaryKeys = listOf("text", "index")),
    spec("tap_coordinates", "坐标点击", GroupAccessibility, Icons.Rounded.TouchApp, keywords = listOf("点击", "坐标", "tap", "coordinates", "点坐标", "点屏幕位置"), summaryKeys = listOf("x", "y")),
    spec("swipe_screen", "滑动屏幕", GroupAccessibility, Icons.Rounded.Swipe, keywords = listOf("滑动", "手势", "swipe", "划屏幕", "滑屏幕", "翻页", "上滑", "下滑", "划一下", "滑一下"), summaryKeys = listOf("x1", "y1")),
    spec("set_input_text", "输入文本", GroupAccessibility, Icons.Rounded.TextFields, keywords = listOf("输入", "文本框", "input", "text", "打字", "输入文字", "填内容", "写进去"), summaryKeys = listOf("text")),
    spec("global_action", "全局动作", GroupAccessibility, Icons.Rounded.MoreHoriz, keywords = listOf("返回", "桌面", "最近任务", "通知栏", "锁屏", "global action", "返回键", "回主页", "回桌面", "回主屏", "切后台", "多任务", "亮屏"), summaryKeys = listOf("action")),
    spec("take_screenshot", "截屏", GroupAccessibility, Icons.Rounded.Screenshot, ToolArgStyle.None, keywords = listOf("截图", "截屏", "screenshot", "截个图", "截个屏", "屏幕截图", "截一下屏")),

    // ---- 内置浏览器：AI 实时操控工作台里的 WebView（单工具 action 多操作） ----
    spec("browser", "内置浏览器", GroupBrowser, Icons.Rounded.Language, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("浏览器", "网页", "搜索", "打开", "网址", "读取", "正文", "结构", "快照", "截图", "点击", "链接", "输入", "滚动", "滑动", "手势", "拖拽", "拖动", "长按", "坐标", "iframe", "后退", "browser", "search", "open", "read", "click", "type", "scroll", "swipe", "drag", "longpress", "tap", "back", "snapshot", "screenshot", "上网", "查资料", "浏览网页", "看网页", "网页里", "网页上", "网页搜索", "网站", "按钮"), summaryKeys = listOf("action", "query", "url", "text")),
    spec("browser_open", "打开网页", GroupBrowser, Icons.Rounded.Language, keywords = listOf("打开网页", "打开链接", "网址"), summaryKeys = listOf("url")),
    spec("browser_search", "网页搜索", GroupBrowser, Icons.Rounded.Search, keywords = listOf("网页搜索", "搜网页"), summaryKeys = listOf("query")),
    spec("browser_snapshot", "读取网页结构", GroupBrowser, Icons.Rounded.Visibility, ToolArgStyle.None, ToolResultStyle.Auto, keywords = listOf("页面结构", "网页快照")),
    spec("browser_screenshot", "网页截图", GroupBrowser, Icons.Rounded.Screenshot, ToolArgStyle.None, ToolResultStyle.Auto, keywords = listOf("网页截图")),
    spec("browser_read", "读取网页正文", GroupBrowser, Icons.Rounded.Description, ToolArgStyle.None, ToolResultStyle.Auto, keywords = listOf("网页正文")),
    spec("browser_click", "点击网页元素", GroupBrowser, Icons.Rounded.TouchApp, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("点网页", "点按钮"), summaryKeys = listOf("text", "into")),
    spec("browser_tap", "点击网页坐标", GroupBrowser, Icons.Rounded.TouchApp, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("点网页坐标")),
    spec("browser_type", "网页输入", GroupBrowser, Icons.Rounded.TextFields, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("网页输入", "填表"), summaryKeys = listOf("into")),
    spec("browser_scroll", "滚动网页", GroupBrowser, Icons.Rounded.Swipe, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("滚网页"), summaryKeys = listOf("direction")),
    spec("browser_drag", "拖拽网页", GroupBrowser, Icons.Rounded.Swipe, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("拖网页")),
    spec("browser_longpress", "长按网页", GroupBrowser, Icons.Rounded.TouchApp, ToolArgStyle.KeyValue, ToolResultStyle.Auto, keywords = listOf("长按网页")),
    spec("browser_back", "网页后退", GroupBrowser, Icons.AutoMirrored.Rounded.ArrowBack, ToolArgStyle.None, ToolResultStyle.Auto, keywords = listOf("网页后退")),
    // ---- 本地知识库（4）：kb_list / kb_search / kb_read / kb_manage ----
    spec("kb_list", "查看知识库", GroupKnowledge, Icons.Rounded.FolderOpen, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("知识库", "资料", "列表", "kb", "knowledge", "有哪些资料", "资料列表"), summaryKeys = listOf("base_id")),
    spec("kb_search", "搜索知识库", GroupKnowledge, Icons.Rounded.Search, ToolArgStyle.Query, ToolResultStyle.KeyValueList, keywords = listOf("知识库", "搜索", "检索", "kb", "knowledge", "rag", "翻笔记", "我的资料"), summaryKeys = listOf("query")),
    spec("kb_read", "读取知识库资料", GroupKnowledge, Icons.Rounded.Visibility, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("知识库", "读取", "原文", "kb", "knowledge", "read", "看原文", "翻原文"), summaryKeys = listOf("item_id", "grep")),
    spec("kb_manage", "管理知识库", GroupKnowledge, Icons.Rounded.Build, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("知识库", "管理", "笔记", "链接", "删除", "重建", "kb", "knowledge"), summaryKeys = listOf("action", "item_id")),

    // ---- 记录 / 记录类型（7）：模板驱动的通用记录流程——看模板/建模板、按模板记入、查记录、统计、删除；不是知识库资料 ----
    spec("kb_tag_list", "查看记录类型", GroupKnowledgeTags, Icons.Rounded.Style, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("记录类型", "记录", "标签", "模板", "记账", "记", "kb tag", "tag list", "有哪些标签", "记录什么"), summaryKeys = listOf()),
    spec("kb_tag_get", "读取记录字段", GroupKnowledgeTags, Icons.Rounded.Description, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记录类型", "标签", "模板", "字段", "记账", "kb tag get"), summaryKeys = listOf("tag")),
    spec("kb_tag_create", "新建记录", GroupKnowledgeTags, Icons.Rounded.Add, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记录类型", "新建标签", "创建标签", "标签模板", "以后记", "记体重", "记吃药", "自定义记录", "kb tag create"), summaryKeys = listOf("name")),
    spec("kb_record", "记入记录", GroupKnowledgeTags, Icons.Rounded.BookmarkAdd, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记入", "记账", "记录", "记录类型", "记一笔", "标签", "kb record", "记下来", "花了", "消费"), summaryKeys = listOf("tag", "fields")),
    spec("kb_entry_list", "查看记录", GroupKnowledgeTags, Icons.Rounded.ListAlt, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记录", "记录类型", "标签", "列表", "记账", "kb entry", "记过的", "查记录"), summaryKeys = listOf("tag", "query")),
    spec("kb_aggregate", "统计记录", GroupKnowledgeTags, Icons.Rounded.Calculate, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记录", "统计", "汇总", "合计", "记账", "花了多少", "多少", "平均", "占比", "kb aggregate", "标签"), summaryKeys = listOf("tag", "sum_field", "group_by")),
    spec("kb_entry_delete", "删除记录", GroupKnowledgeTags, Icons.Rounded.Delete, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("删除", "记录", "标签", "kb entry delete"), summaryKeys = listOf("entry_id")),

    // ---- 本地记忆（2）：整份 memory.md（每轮原样拼进上下文，用户可在「库 → 记忆」查看和编辑）；闪记与记录在「库 → 闪记 → 记录」 ----
    spec("memory_read", "读取 memory.md", GroupMemory, Icons.Rounded.MenuBook, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("记忆", "memory.md", "读取", "全文", "memory"), summaryKeys = listOf()),
    spec("memory_write", "更新 memory.md", GroupMemory, Icons.Rounded.BookmarkAdd, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("记忆", "记住", "记下", "更新", "修改", "编辑", "忘记", "删除记忆", "memory.md", "memory"), summaryKeys = listOf("content")),

    // ---- 自动化 · 配方库（3）：可复用操作经验卡的搜索 / 保存 / 效果反馈 ----
    spec("experience_search", "搜索经验库", GroupExperience, Icons.Rounded.AutoAwesome, ToolArgStyle.Query, ToolResultStyle.KeyValueList, keywords = listOf("经验库", "经验卡", "经验", "自动化", "复用", "以前怎么做", "上次", "做法", "步骤", "流程", "experience"), summaryKeys = listOf("query")),
    spec("experience_save", "保存经验卡", GroupExperience, Icons.Rounded.BookmarkAdd, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("经验库", "经验卡", "记住", "保存", "自动化", "复用", "以后", "下次", "做法", "experience save"), summaryKeys = listOf("title", "trigger")),
    spec("experience_feedback", "反馈经验效果", GroupExperience, Icons.Rounded.Tune, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("经验库", "经验卡", "反馈", "奏效", "有效", "自动化", "experience feedback"), summaryKeys = listOf("id", "success")),

    // ---- 持续目标（Goal）：跨轮 / 跨压缩的长任务目标，停下时自动续跑 ----
    spec("create_goal", "创建持续目标", GroupGoal, Icons.Rounded.Flag, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("目标", "持续目标", "长期任务", "goal", "一直做", "持续做", "直到完成", "别停", "自动继续", "长任务", "多步"), summaryKeys = listOf("objective", "max_turns")),
    spec("get_goal", "查看持续目标", GroupGoal, Icons.Rounded.Flag, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("目标", "持续目标", "进度", "goal", "查看目标", "目标状态", "完成了吗"), summaryKeys = listOf()),
    spec("update_goal", "更新持续目标", GroupGoal, Icons.Rounded.Flag, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("目标", "持续目标", "进度", "更新目标", "完成目标", "目标完成", "受阻", "卡住", "更新进度", "goal", "progress", "complete", "blocked"), summaryKeys = listOf("status", "summary")),

    // ---- 后台虚拟屏：在隐藏副屏上操作真实 App（单工具 action 多操作） ----
    spec("display", "后台虚拟屏", GroupDisplay, Icons.Rounded.Apps, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("后台", "虚拟屏", "副屏", "主屏", "打开", "应用", "截图", "界面树", "控件", "读屏", "点击", "滑动", "按键", "输入", "删除", "退格", "清空", "输入框", "抓取", "列表", "移交", "收回", "拿回", "关闭", "横屏", "竖屏", "旋转", "横竖屏", "virtual display", "screenshot", "tap", "swipe", "delete", "present", "recall", "rotate", "close", "手机操作", "操作手机", "点屏幕", "屏幕上", "点一下", "划一下", "滑一下", "小窗", "悬浮窗", "后台运行", "打字", "输入文字", "返回键", "主页键", "当前界面", "屏幕内容", "按钮", "操控", "帮我点"), summaryKeys = listOf("action", "package", "display_id", "x", "y")),

    // ---- 真实主屏前台：仅在用户明确指派前台或虚拟屏不可用时兜底 ----
    spec("foreground", "真实主屏前台", GroupForeground, Icons.Rounded.Smartphone, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("前台", "主屏", "真实前台", "拉到前台", "切到前台", "侧边栏", "抽屉", "手势", "长按", "滑动", "点击", "输入", "读屏", "截图", "打开应用", "foreground", "main screen", "drawer", "sidebar", "long press", "swipe", "操作主屏", "真实屏幕", "主屏幕", "回主屏"), summaryKeys = listOf("action", "package", "edge", "x", "y")),

    // ---- 截图并保存：模型可调用的真实截图（带参数：来源 / 文件名 / 格式 / 质量 / 是否保存） ----
    spec("screenshot", "截图并保存", GroupScreenshot, Icons.Rounded.Screenshot, ToolArgStyle.KeyValue, ToolResultStyle.KeyValueList, keywords = listOf("截图", "截屏", "保存", "保存截图", "截图保存", "截图并保存", "保存图片", "存图", "画面", "屏幕截图", "截个图", "截个屏", "screenshot", "save", "capture"), summaryKeys = listOf("name", "display_id")),

    // ---- 特权 Shell 与系统开关（Shizuku / Root / APP 三级） ----
    spec("shell", "Shell 命令", GroupShell, Icons.Rounded.Terminal, ToolArgStyle.Command, ToolResultStyle.Terminal, keywords = listOf("shell", "终端", "命令", "adb", "sh", "linux", "命令行", "sudo", "su", "shizuku", "运行命令", "执行命令"), summaryKeys = listOf("command", "tier")),
    spec("wifi_control", "Wi-Fi 控制", GroupNetwork, Icons.Rounded.Wifi, keywords = listOf("wifi", "无线", "无线网", "开关wifi", "打开wifi", "关闭wifi", "连wifi", "wifi列表", "无线网络", "网络开关"), summaryKeys = listOf("action")),
    spec("bluetooth_control", "蓝牙控制", GroupNetwork, Icons.Rounded.Sensors, keywords = listOf("蓝牙", "bluetooth", "开关蓝牙", "打开蓝牙", "关闭蓝牙", "蓝牙设备", "已配对的蓝牙"), summaryKeys = listOf("action")),
    spec("mobile_data_control", "移动数据", GroupNetwork, Icons.Rounded.NetworkCheck, keywords = listOf("移动数据", "流量开关", "数据流量", "数据网络", "蜂窝", "mobile data", "开流量", "关流量"), summaryKeys = listOf("action")),
    spec("airplane_mode", "飞行模式", GroupNetwork, Icons.Rounded.NetworkCheck, keywords = listOf("飞行模式", "airplane", "打开飞行模式", "关闭飞行模式"), summaryKeys = listOf("action")),
    spec("location_switch", "定位总开关", GroupNetwork, Icons.Rounded.LocationOn, keywords = listOf("定位开关", "gps", "位置信息", "定位服务", "打开定位", "关闭定位", "location"), summaryKeys = listOf("action")),
    spec("gps_provider_toggle", "定位模式", GroupNetwork, Icons.Rounded.LocationOn, keywords = listOf("定位模式", "高精度", "省电定位", "仅设备", "location mode", "gps模式"), summaryKeys = listOf("mode")),
    spec("nfc_control", "NFC 控制", GroupNetwork, Icons.Rounded.Sensors, keywords = listOf("nfc", "开关nfc", "打开nfc", "关闭nfc"), summaryKeys = listOf("action")),
    spec("stay_awake", "充电不休眠", GroupSystem, Icons.Rounded.Lock, keywords = listOf("充电", "不休眠", "常亮", "stay awake", "充电保持唤醒"), summaryKeys = listOf("action")),
    spec("hotspot_control", "热点控制", GroupNetwork, Icons.Rounded.Wifi, keywords = listOf("热点", "个人热点", "共享网络", "hotspot", "开热点", "关热点"), summaryKeys = listOf("action")),
    spec("wireless_debug_control", "无线调试开关", GroupSystem, Icons.Rounded.Build, keywords = listOf("无线调试", "adb wifi", "adb_wifi", "wireless debugging", "shizuku启动"), summaryKeys = listOf("action")),

    // ---- 应用管理（特权） ----
    spec("force_stop_app", "强行停止应用", GroupApps, Icons.Rounded.Apps, keywords = listOf("强行停止", "强制停止", "杀掉", "关闭应用", "force stop", "停止运行", "后台清理"), summaryKeys = listOf("package")),
    spec("clear_app_data", "清除应用数据", GroupApps, Icons.Rounded.Delete, keywords = listOf("清除数据", "清空数据", "清缓存", "清理应用", "clear data", "重置应用", "清掉数据"), summaryKeys = listOf("package")),
    spec("uninstall_app", "卸载应用", GroupApps, Icons.Rounded.Delete, keywords = listOf("卸载", "uninstall", "删除应用", "卸掉", "移除应用"), summaryKeys = listOf("package")),
    spec("install_apk", "安装 APK", GroupApps, Icons.Rounded.Apps, keywords = listOf("安装", "apk", "install", "装应用", "安装应用", "安装安装包"), summaryKeys = listOf("path")),
    spec("grant_permission", "授予 / 撤销权限", GroupApps, Icons.Rounded.Lock, keywords = listOf("授权", "权限", "授予权限", "撤销权限", "pm grant", "permission"), summaryKeys = listOf("package", "permission", "action")),
    spec("foreground_app", "当前前台应用", GroupSystem, Icons.Rounded.Smartphone, keywords = listOf("前台应用", "当前应用", "正在用什么", "当前界面", "recent", "最近任务", "正在运行的应用"), summaryKeys = listOf("action")),
    spec("app_ops", "应用操作权限", GroupApps, Icons.Rounded.Tune, keywords = listOf("appops", "操作权限", "悬浮窗权限", "后台弹窗", "权限细项"), summaryKeys = listOf("action", "package", "op")),
    spec("disable_component", "启用 / 禁用组件", GroupApps, Icons.Rounded.Build, keywords = listOf("禁用组件", "停用应用", "pm disable", "enable", "冻结应用"), summaryKeys = listOf("package", "action")),

    // ---- 文件与录屏 ----
    spec("file_list", "查看目录", GroupShell, Icons.Rounded.FolderOpen, keywords = listOf("文件", "目录", "文件夹", "ls", "file list", "有什么文件", "查看目录"), summaryKeys = listOf("path")),
    spec("file_search", "搜索文件", GroupShell, Icons.Rounded.Search, keywords = listOf("搜索文件", "找文件", "find", "文件在哪", "查找文件"), summaryKeys = listOf("name", "path")),
    spec("file_read", "读取文件内容", GroupShell, Icons.Rounded.Description, keywords = listOf("读取文件", "看文件", "cat", "文件内容", "head"), summaryKeys = listOf("path")),
    spec("screen_record", "屏幕录制", GroupShell, Icons.Rounded.Screenshot, keywords = listOf("录屏", "屏幕录制", "录像", "screenrecord", "录一段"), summaryKeys = listOf("seconds")),

    // ---- 媒体 / 响铃 / 勿扰 ----
    spec("media_control", "媒体播放控制", GroupMedia, Icons.Rounded.VolumeUp, keywords = listOf("播放", "暂停", "下一首", "上一首", "切歌", "音乐", "media", "play", "pause", "next", "音乐控制", "播放状态"), summaryKeys = listOf("action")),
    spec("ringer_mode", "响铃模式", GroupMedia, Icons.Rounded.Vibration, keywords = listOf("静音", "振动", "震动", "响铃", "响铃模式", "ringer", "silent", "vibrate", "normal"), summaryKeys = listOf("mode")),
    spec("dnd_mode", "勿扰模式", GroupMedia, Icons.Rounded.Notifications, keywords = listOf("勿扰", "勿扰模式", "免打扰", "dnd", "do not disturb"), summaryKeys = listOf("action")),

    // ---- 个人数据增强 ----
    spec("dismiss_notifications", "清除通知", GroupPersonal, Icons.Rounded.Delete, keywords = listOf("清空通知", "清除通知", "清理通知", "删通知", "关掉通知", "dismiss", "清通知栏", "一键清除"), summaryKeys = listOf("app", "contains", "all")),
    spec("notify_reply", "通知快捷回复", GroupPersonal, Icons.Rounded.ChatBubbleOutline, keywords = listOf("回复消息", "快捷回复", "回复通知", "reply", "回消息"), summaryKeys = listOf("app", "text")),
    spec("calendar_write", "新建 / 修改日程", GroupPersonal, Icons.Rounded.CalendarMonth, keywords = listOf("新建日程", "加日程", "添加日程", "创建日程", "改日程", "删除日程", "记日程", "安排会议", "calendar"), summaryKeys = listOf("action", "title", "start", "end")),
    spec("contacts_write", "新建 / 删除联系人", GroupPersonal, Icons.Rounded.Contacts, keywords = listOf("新建联系人", "存号码", "加联系人", "保存联系人", "删除联系人", "contacts"), summaryKeys = listOf("action", "name", "phone")),
    spec("sms_send", "发送短信", GroupPersonal, Icons.Rounded.Sms, keywords = listOf("发短信", "发送短信", "短信发送", "sms send", "给他发短信"), summaryKeys = listOf("to", "text")),
    spec("alarm_list", "查看闹钟", GroupPersonal, Icons.Rounded.Alarm, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("闹钟", "alarm", "下一个闹钟", "几点闹钟", "提醒时间"), summaryKeys = listOf()),

    // ---- 使用统计 / 流量 / 电池 / 拨号 / 壁纸 / 铃声 ----
    spec("app_usage_stats", "应用使用时长", GroupSystem, Icons.Rounded.Speed, keywords = listOf("使用时长", "用了多久", "屏幕时间", "手机使用", "usage stats", "各应用使用", "哪个应用用得多"), summaryKeys = listOf("days")),
    spec("app_data_usage", "应用流量消耗", GroupNetwork, Icons.Rounded.NetworkCheck, keywords = listOf("流量", "用了多少流量", "流量排行", "流量消耗", "data usage", "谁费流量"), summaryKeys = listOf("days", "network")),
    spec("battery_detail", "电池详情", GroupSystem, Icons.Rounded.BatteryFull, ToolArgStyle.None, ToolResultStyle.KeyValueList, keywords = listOf("电池详情", "电池健康", "电池温度", "电池循环", "电池信息", "battery detail", "电池电压"), summaryKeys = listOf()),
    spec("dial_direct", "直接拨打电话", GroupPersonal, Icons.Rounded.Call, keywords = listOf("打电话", "拨号", "拨打", "打给", "dial", "call"), summaryKeys = listOf("number")),
    spec("wallpaper_set", "设置壁纸", GroupPersonal, Icons.Rounded.Palette, keywords = listOf("壁纸", "设置壁纸", "换壁纸", "wallpaper"), summaryKeys = listOf("source", "target")),
    spec("ringtone_set", "设置铃声", GroupPersonal, Icons.Rounded.VolumeUp, keywords = listOf("铃声", "设置铃声", "来电铃声", "换铃声", "ringtone"), summaryKeys = listOf("source", "target")),
).toMap()

private val fallbackGlyph: ImageVector = Icons.Rounded.Build

/** 工具的统一展示规格；未登记的工具按原工具名兜底。 */
internal fun specOf(toolName: String): ToolUiSpec =
    toolSpecs[toolName] ?: ToolUiSpec(
        title = toolName,
        group = "other",
        glyph = fallbackGlyph,
        argStyle = ToolArgStyle.KeyValue,
        resultStyle = ToolResultStyle.Auto,
    )

/** 原始分组 id → 中文分类名；未知分组原样返回。 */
internal fun toolCategoryLabel(group: String): String = when (group.lowercase()) {
    GroupVapor -> "Vapor 自身"
    GroupDevice -> "设备"
    GroupSystem -> "系统信息"
    GroupApps -> "应用"
    GroupActions -> "系统操作"
    GroupMedia -> "声音与硬件"
    GroupNetwork -> "网络诊断"
    GroupPersonal -> "个人数据"
    GroupShell -> "终端"
    GroupAccessibility -> "无障碍"
    GroupRoot -> "Root"
    GroupWeb -> "联网"
    GroupTime -> "时间"
    GroupFun -> "娱乐"
    GroupSkills -> "技能"
    GroupBrowser -> "浏览器"
    GroupDisplay -> "虚拟屏"
    GroupForeground -> "前台"
    GroupScreenshot -> "截图"
    GroupKnowledge -> "知识库"
    GroupKnowledgeTags -> "记录"
    GroupExperience -> "自动化"
    GroupMemory -> "记忆"
    GroupInteraction -> "交互"
    GroupGoal -> "目标"
    GroupAttachments -> "附件"
    "other" -> "其他"
    else -> group
}

/** 统一的中文展示名。 */
internal fun toolTitle(toolName: String): String = specOf(toolName).title

/** 统一的图标。 */
internal fun toolGlyph(toolName: String): ImageVector = specOf(toolName).glyph

/** 摘要展示的单个值最大长度。 */
private const val SUMMARY_MAX = 40

private fun clipSummary(text: String): String {
    val oneLine = text.replace('\n', ' ').trim()
    return if (oneLine.length > SUMMARY_MAX) oneLine.take(SUMMARY_MAX - 1) + "…" else oneLine
}

/** 把模型给的参数对象规范化成有序键值列表（值统一转成展示字符串）。 */
internal fun toolArgumentEntries(arguments: JsonObject): List<Pair<String, String>> =
    arguments.entries.map { (key, value) -> key to formatArgumentValue(value) }

/** 审批弹窗等场景直接拿到 JsonElement：对象展开成键值，空对象返回空列表。 */
internal fun toolArgumentEntries(arguments: kotlinx.serialization.json.JsonElement): List<Pair<String, String>> = when (arguments) {
    is JsonObject -> toolArgumentEntries(arguments)
    is JsonPrimitive -> arguments.contentOrNull?.takeIf { it.isNotBlank() }?.let { listOf("value" to it) } ?: emptyList()
    else -> emptyList()
}

private fun formatArgumentValue(value: kotlinx.serialization.json.JsonElement): String = when (value) {
    is JsonPrimitive -> value.contentOrNull ?: value.toString()
    is JsonArray -> value.joinToString(", ", "[", "]") { formatArgumentValue(it) }
    is JsonObject -> value.entries.joinToString(", ", "{", "}") { (k, v) -> "$k=${formatArgumentValue(v)}" }
    else -> value.toString()
}

private val ArgsJson = Json { ignoreUnknownKeys = true }

/** 解析 ToolStep.command（格式化后的参数 JSON），失败时返回空列表。 */
internal fun parseArgumentEntries(rawJson: String?): List<Pair<String, String>> {
    val text = rawJson?.trim().orEmpty()
    if (text.isEmpty() || !text.startsWith("{")) return emptyList()
    val obj = runCatching { ArgsJson.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return emptyList()
    return toolArgumentEntries(obj)
}

/**
 * 一次调用的参数摘要：优先按工具注册的 summaryKeys 从结构化参数里取有信息量的值；
 * argumentsSummary 只做旧数据兜底；纯数字、英文枚举、内部 id、XML 残片一律不显示。
 */
internal fun toolStepSummary(step: ToolStep): String {
    if (step.toolName == "ask_question") {
        firstQuestionSummary(step.command)?.let { return clipSummary(it) }
    }
    val entries = parseArgumentEntries(step.command)
    semanticToolSummary(step.toolName, entries)?.let { return clipSummary(it) }
    legacyArgumentSummary(step.argumentsSummary)?.let { return clipSummary(it) }
    entries.firstNotNullOfOrNull { userFacingArgumentValue(it.second) }?.let { return clipSummary(it) }
    return ""
}

/** ask_question 的 questions 参数是嵌套对象，直接展示会很乱：只提取第一个问题的题干。 */
private fun firstQuestionSummary(command: String?): String? {
    val raw = command?.trim()?.takeIf { it.startsWith("{") } ?: return null
    val questions = runCatching {
        (ArgsJson.parseToJsonElement(raw) as? JsonObject)?.get("questions") as? JsonArray
    }.getOrNull()
    return (questions?.firstOrNull() as? JsonObject)
        ?.get("question")
        ?.let { (it as? JsonPrimitive)?.contentOrNull }
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

private val SummaryNumeric = Regex("^[0-9.+%-]+$")
private val SummarySingleEnglishToken = Regex("^[A-Za-z_-]+$")

/** 判断一个参数值是否值得出现在标题里：纯数字、内部 id、XML/JSON 残片、单个英文枚举词都不算。 */
private fun isInformativeSummary(raw: String): Boolean {
    val value = raw.trim()
    if (value.length < 2) return false
    if (value.startsWith("vd-")) return false
    if (SummaryNumeric.matches(value)) return false
    if (value.any { it == '<' || it == '>' } || value.startsWith("{") || value.startsWith("[")) return false
    if (value.equals("true", true) || value.equals("false", true) || value.equals("null", true)) return false
    if (SummarySingleEnglishToken.matches(value)) return false
    return true
}

private fun userFacingArgumentValue(raw: String): String? =
    raw.replace('\n', ' ').trim().takeIf { isInformativeSummary(it) }

private fun legacyArgumentSummary(raw: String): String? = userFacingArgumentValue(raw)

/** 按工具语义把结构化参数压成一句用户看得懂的关键词；没有有效值时返回 null。 */
private fun semanticToolSummary(toolName: String, entries: List<Pair<String, String>>): String? {
    if (entries.isEmpty()) return null
    val byKey = entries.toMap()
    if (toolName == "display" || toolName == "foreground") {
        return uiActionLabel(byKey["action"])
    }
    when (toolName) {
        "set_volume" -> return volumeStreamLabel(byKey["stream"])
        "browser_click" -> {
            return sequenceOf(byKey["text"], byKey["into"])
                .mapNotNull { it?.trim() }
                .firstOrNull { isInformativeSummary(it) }
        }
        "browser_type" -> return byKey["into"]?.trim()?.takeIf { isInformativeSummary(it) }
        "browser_scroll" -> return when (byKey["direction"]?.trim()?.lowercase()) {
            "up" -> "向上"
            "down" -> "向下"
            else -> null
        }
        "browser_tap", "browser_drag", "browser_longpress", "browser_back",
        "browser_snapshot", "browser_screenshot", "browser_read" -> return null
    }
    val spec = specOf(toolName)
    for (key in spec.summaryKeys) {
        val raw = byKey[key]?.trim().orEmpty()
        if (raw.isEmpty()) continue
        // action / mode / direction 之类的枚举字段没有固定语义，宁可不显示也不漏英文原值。
        if (key in SummaryEnumKeys) continue
        return userFacingArgumentValue(raw) ?: continue
    }
    return null
}

private val SummaryEnumKeys = setOf("action", "mode", "direction", "stream", "kind", "state", "status", "type")

private fun uiActionLabel(action: String?): String? = when (action?.trim()?.lowercase()) {
    "ui" -> "屏幕读取"
    "tap" -> "点击"
    "swipe" -> "滑动"
    "screenshot" -> "截图"
    "open_app" -> "打开应用"
    "text" -> "输入文字"
    "key" -> "按键"
    "recall" -> "收回"
    "rotate" -> "切换横竖屏"
    "delete" -> "删除文字"
    "close" -> "关闭"
    "ocr" -> "识别画面文字"
    "list" -> "虚拟屏列表"
    "present" -> "切换到前台"
    "back" -> "返回"
    "status" -> "查看状态"
    else -> null
}

private fun volumeStreamLabel(stream: String?): String? = when (stream?.trim()?.lowercase()) {
    "music", "media" -> "媒体音量"
    "ring" -> "铃声音量"
    "alarm" -> "闹钟音量"
    "call", "voice_call" -> "通话音量"
    "notification" -> "通知音量"
    "system" -> "系统音量"
    else -> null
}

/** 折叠行标题：中文名 + 参数摘要。 */
internal fun toolStepHeadline(step: ToolStep): String {
    val title = toolTitle(step.toolName)
    val summary = toolStepSummary(step)
    return if (summary.isBlank() || summary == title) title else "$title · $summary"
}

/** 耗时展示：统一用中文“秒”，毫秒级（<0.1 秒）不显示。 */
internal fun formatToolDuration(ms: Long?): String? {
    if (ms == null || ms < 100) return null
    return when {
        ms < 60_000 -> {
            val seconds = String.format(java.util.Locale.ROOT, "%.1f", ms / 1000.0).removeSuffix(".0")
            "$seconds 秒"
        }
        else -> "${ms / 60_000} 分 ${(ms % 60_000) / 1000} 秒"
    }
}

private const val TailEllipsis = "…"

/** 结果行最多显示的字符数（一行小字）。 */
private const val VERDICT_MAX = 24

private val VerdictErrorCode = Regex("[（(]([A-Z][A-Z0-9_]{3,})[）)]")

private val VerdictErrorLabels = mapOf(
    "FOREGROUND_CHANGED" to "前台应用已切换",
    "APP_MOVED_TO_MAIN" to "应用已移到主屏",
    "APP_ALREADY_ON_VIRTUAL_DISPLAY" to "应用已在虚拟屏",
    "TREE_UNAVAILABLE" to "界面树暂不可用",
    "NO_FREE_SEAT" to "虚拟屏已占满",
    "NO_DISPLAY" to "虚拟屏不存在",
    "APP_NOT_INSTALLED" to "应用未安装",
    "NO_PRESENTED_APP" to "没有展示中的应用",
)

/** 写给模型看的说明句，不应该出现在用户看到的结论行里。 */
private val VerdictMetaHints = listOf(
    "请先", "可先", "不要", "无需", "如目标已达成", "如果这个动作",
    "已附带动作后画面", "已附带当前画面", "尚未观察", "未检测到界面变化（", "提示：", "提示:",
    "请从这些里选", "不要再调用", "可再用", "可稍后", "was not executed", "not found",
)

/**
 * 生成折叠行下面的一行结论：只显示给用户看的结果；写给模型的提示、错误码原文、
 * 内部说明（敏感结果未保存等）不上浮，过长内容压到一行内。
 */
internal fun toolVerdict(step: ToolStep): String? {
    val raw = step.resultSummary?.trim().orEmpty()
    if (raw.isEmpty() || step.status == ToolStatus.Running) return null
    val rows = raw.split('\n').map(String::trim).filter(String::isNotEmpty)
    if (rows.isEmpty()) return null
    if (step.status == ToolStatus.Failed) {
        val head = rows[0].removePrefix("失败 · ").substringBefore(" · code=")
        userVerdictLine(head)?.let { return it }
    }
    val candidates = if (step.status == ToolStatus.Failed) rows.drop(1) else rows
    for (line in candidates.asReversed()) {
        userVerdictLine(line.removePrefix("完成 · "))?.let { return it }
    }
    return null
}

private fun userVerdictLine(raw: String): String? {
    val line = raw.trim().trimStart('-', '•', '·').trim()
    if (line.isEmpty() || line == TailEllipsis || line == "完成" || line == "执行完成" || line == "失败") return null
    if (line.contains("敏感结果未保存")) return null
    if (line.startsWith("[自动检查]")) {
        return when {
            line.contains("未检测到界面变化") -> "界面无变化"
            line.contains("界面已变化") -> "界面已变化"
            else -> null
        }
    }
    if (line.contains("was not executed") && line.contains("paused", ignoreCase = true)) return "已暂停，未执行"
    if (line.contains("not found") || line.contains("当前工具表里没有这个工具")) return "工具不可用"
    val code = VerdictErrorCode.find(line)?.groupValues?.get(1)
    if (code != null && code in VerdictErrorLabels) return VerdictErrorLabels[code]
    if (line.contains("未找到匹配") && line.contains("选择器")) return "未找到页面元素"
    if (line.length > 90) return null
    if (VerdictMetaHints.any { line.contains(it) }) return null
    val first = line.split('。').firstOrNull().orEmpty().trim().trimEnd('；', ';', '，', ',', '。')
    if (first.isEmpty()) return null
    return if (first.length > VERDICT_MAX) first.take(VERDICT_MAX - 1).trimEnd() + TailEllipsis else first
}
