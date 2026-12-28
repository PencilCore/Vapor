// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.i18n

/** 英文词典 · 分块 16（工具权限 · 审批模式模板 / 命令黑名单）。 */
internal fun vEnExact16(): Map<String, String> = mapOf(
    "审批模式" to "Approval modes",
    "模式只是模板，可复制当前模板后自由修改" to "Modes are just templates — copy the current one and edit freely",
    "新建模板" to "New template",
    "当前模板" to "Current template",
    "模板名称" to "Template name",
    "敏感工具调用前确认" to "Confirm before sensitive tools",
    "开：敏感工具弹窗确认，可在下方逐个豁免" to "On: sensitive tools ask for confirmation; exempt them one by one below",
    "关：所有工具（含 Root 命令）直接执行、不弹窗，仅受命令黑名单与内置硬拦截约束" to "Off: all tools (including root commands) run directly without prompting, limited only by the command blacklist and built-in hard blocks",
    "内置模板不可删除，可恢复默认" to "Built-in templates cannot be deleted; reset to defaults at any time",
    "自定义模板" to "Custom template",
    "全部放行" to "Allow all",
    "当前模板关闭了调用前确认：所有敏感工具（含 shell / root_command）直接执行，是否拦截只取决于下面的命令黑名单与内置硬拦截。" to "This template turns off pre-call confirmation: every sensitive tool (including shell / root_command) runs directly; blocking depends only on the command blacklist below and built-in hard blocks.",
    "命令黑名单" to "Command blacklist",
    "当前模板启用时生效：命中即拒绝执行（整条命令或任一子命令片段匹配；结尾 * 为前缀匹配，如 pm uninstall *）。命令白名单命中的完整命令优先放行。" to "Active while this template is selected: matching commands are rejected (matches the whole command or any sub-command segment; a trailing * is a prefix match, e.g. pm uninstall *). A full command on the command whitelist always passes first.",
    "输入要拦截的命令" to "Command to block",
    "当前模板没有黑名单命令" to "No blacklisted commands in this template",
    "全局生效（所有模板通用）：命中的完整命令绕过命令黑名单、内置硬拦截与确认弹窗，请只添加完全信任的命令。" to "Applies to all templates: a matching full command bypasses the command blacklist, built-in hard blocks, and confirmation prompts. Only add commands you fully trust.",
    "敏感工具需确认" to "Sensitive tools ask first",
    "所有工具直接执行、不弹窗" to "All tools run directly without prompting",
    "切换后所有敏感工具（含 shell / root_command）直接执行、不再弹窗确认；该模板的命令黑名单与内置硬拦截仍会生效。" to "After switching, all sensitive tools (including shell / root_command) run directly without confirmation prompts; the template's command blacklist and built-in hard blocks still apply.",
    "删除后不可恢复；如果它是当前模板，将自动切回「按需确认」。" to "This cannot be undone. If it is the current template, Vapor switches back to “Confirm as needed”.",
)

/** 英文词典 · 分块 16（模板：审批模式模板里的动态文案）。 */
internal fun vEnPattern16(): List<Pair<String, String>> = listOf(
    "{} · 黑名单 {} 条" to "{} · {} blacklisted",
    "敏感工具需确认（{} 个豁免）" to "Sensitive tools ask first ({} exempted)",
    "切换为「{}」？" to "Switch to “{}”?",
    "将「{}」的名称、工具确认设置与命令黑名单恢复为默认内容。" to "Restore the name, tool confirmation settings, and command blacklist of “{}” to the defaults.",
    "删除模板「{}」？" to "Delete template “{}”?",
)