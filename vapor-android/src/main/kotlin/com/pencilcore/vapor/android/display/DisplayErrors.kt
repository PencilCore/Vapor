// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/**
 * 虚拟屏 helper 稳定错误码 → 给模型/用户看的中文指引（纯逻辑，方便单测）。
 * 错误码语义参考 dsh-Go（AGPL-3.0）的约定：locked / foregroundChanged / staleSnapshot / deadlineReached / releasePending 等；
 * 文案与映射表为 Vapor 自行编写，未复制上游代码。
 */
object DisplayErrors {
    /** 这些错误码代表「输入前置校验没过」，尝试通道时遇到必须直接抛出，不能当成通道没写进去继续兜底。 */
    val GUARD_CODES: Set<String> = setOf(
        "FOREGROUND_CHANGED",
        "FOREGROUND_UNKNOWN",
        "STALE_SNAPSHOT",
        "KEY_NOT_ALLOWED",
        "OUT_OF_BOUNDS",
        "OWNER_MISMATCH",
        "NO_SUCH_DISPLAY",
        "DEADLINE",
        "BAD_ARGS",
        "UNSUPPORTED_SDK",
        "DISPLAY_UNSUPPORTED",
        "DISPLAY_FLAGS_MISSING",
        "TREE_UNAVAILABLE",
        "RELEASE_PENDING",
        "RELEASE_FAILED",
    )

    fun message(code: String, rawMessage: String? = null, fg: String? = null, pkg: String? = null): String {
        val detail = rawMessage?.trim().orEmpty()
        val base = when (code) {
            "STALE_SNAPSHOT" ->
                "坐标已过期：这份界面观察已被使用、被其它操作打断或超过 3 分钟有效期。" +
                    "请先重新调用 display(action=\"ui\") 观察最新界面树，再按新树里的坐标操作（视觉模型也可用 display(action=\"screenshot\")）。"
            "FOREGROUND_CHANGED" -> {
                val shown = fg?.takeIf { it.isNotBlank() } ?: "（空/桌面）"
                "虚拟屏当前前台应用是 $shown" + (if (!pkg.isNullOrBlank()) "，不是上次观察的目标 $pkg" else "") +
                    "。请先重新调用 display(action=\"ui\") 看当前界面（视觉模型也可用 display(action=\"screenshot\")），确认目标应用还在前台后再操作。"
            }
            "FOREGROUND_UNKNOWN" -> "暂时无法读取虚拟屏当前前台应用（系统任务查询不可用），为避免误点已拒绝本次输入；请稍后重试或先 display(action=\"ui\") 看界面。"
            "KEY_NOT_ALLOWED" -> "出于安全考虑，虚拟屏禁止发送电源、音量、相机、休眠等会改变整机状态的系统按键。"
            "DEADLINE" -> "操作在限定时间内没有完成" + (if (detail.contains("可能") || detail.contains("部分") || detail.contains("已")) "（可能已执行一部分）" else "（未执行）") +
                "：请先 display(action=\"ui\") 看一次当前界面状态，再决定是否重试。"
            "OUT_OF_BOUNDS" -> "坐标超出屏幕范围：请传屏幕像素坐标（0..屏宽-1 × 0..屏高-1，与所附截图 1:1 同尺寸；照抄最新界面树，或按目标在截图里的像素位置给出），不要自己按比例换算。"
            "OWNER_MISMATCH" -> "虚拟屏归属校验失败：这块虚拟屏属于仍在运行的其它会话，当前会话不能跨会话操作；等原任务结束（空闲）后新任务会自动接管归属。"
            "UNLOCKED_OWNER_MISSING" -> "缺少会话归属标识。"
            "UNSUPPORTED_SDK" -> "后台虚拟屏需要 Android 14（API 34）及以上系统，当前系统不支持；请改用 foreground 工具在主屏前台操作。"
            "DISPLAY_UNSUPPORTED" -> "当前系统不支持创建后台虚拟屏（缺少必需的系统虚拟屏能力），请改用 foreground 工具在主屏前台操作。"
            "DISPLAY_FLAGS_MISSING" -> "系统未授予虚拟屏必需标志（可信/独立焦点），无法保证输入只落在虚拟屏上；请改用 foreground 工具。"
            "TREE_UNAVAILABLE" -> "虚拟屏界面树读取暂时不可用（helper 内 UiAutomation 连接失败）。视觉模型可先 display(action=\"screenshot\") 看画面；否则请稍后重试 display(action=\"ui\")。"
            "RELEASE_PENDING" -> "虚拟屏释放未确认完成：屏幕上的应用任务还没清空或系统尚未确认，稍后重试 close。"
            "RELEASE_FAILED" -> "系统拒绝释放虚拟屏，虚拟屏可能仍在运行，稍后重试 close。"
            "ROTATE_FAILED" -> "切换横竖屏失败：系统拒绝了虚拟屏的新尺寸（或虚拟屏已释放）。可稍后重试，或先 display(action=\"list\") 查看状态。"
            "NO_FRAME" -> "虚拟屏还没有收到画面（应用可能仍在启动或未在虚拟屏上渲染），可稍等重试或先用 display(action=\"ui\") 读界面树。"
            "BLACK_FRAME" -> "虚拟屏画面全黑（可能正在加载、熄屏或受保护内容），不能当作有效画面；请稍后重试，或直接用 display(action=\"ui\") 读界面树。"
            "LAUNCH_UNCONFIRMED" -> "已在虚拟屏上发起启动，但确认超时：虚拟屏上没有出现该应用（可能启动失败，或跑到了主屏）。请用 display(action=\"list\") 或 display(action=\"ui\") 确认当前状态。"
            "LAUNCH_FAILED" -> "启动应用失败（应用未安装到该用户、没有桌面入口或被系统拦截）。"
            "HOST_DEAD" -> "虚拟屏后台服务已退出。可调用 display(action=\"restart\", display_id=\"...\") 自动重启；重启后先用 ui/screenshot 重新观察界面（display_id 可能变化），不要沿用旧画面或猜测坐标。"
            "HOST_UNAVAILABLE" -> "虚拟屏后台服务不可用：root 通道（su）不可用，Shizuku 通道也未就绪。可在「权限中心 → Root」检测 Root 授权，或安装并启动 Shizuku、授予 Vapor 权限后再试。"
            "HOST_TIMEOUT" -> "等待虚拟屏后台服务响应超时：指令可能已经执行，请先用 display(action=\"list\") / screenshot 确认状态后再决定是否重试。"
            else -> detail.ifBlank { code }
        }
        return if (detail.isNotBlank() && base != detail && !base.contains(detail)) "$base（$detail）" else base
    }
}