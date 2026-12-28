// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import android.os.Build

/**
 * 低版本 Android 兼容策略（minSdk 26）：把「哪项能力从哪个 API 起才可用」集中在这里，
 * 工具注册、提示词、界面入口统一按这里的判定隐藏或降级，不再各写各的 SDK_INT 判断。
 *
 * 单元测试跑在 JVM 上，Build.VERSION.SDK_INT 取默认值 0：把 0 当作「不降级」，
 * 这样工具 schema 自检等测试仍能覆盖全部工具。
 */
object LowSdkPolicy {
    /** 当前设备的 API 级别；JVM 单元测试里为 0。 */
    val sdk: Int get() = Build.VERSION.SDK_INT

    /** 低版本：Android 10 及以下（API 26–29）。 */
    val isLegacy: Boolean get() = sdk in 1 until Build.VERSION_CODES.R

    /**
     * 后台虚拟屏：需要 Android 14（API 34）。
     * 更低版本隐藏虚拟屏页与设置项、不注册 display 工具，手机操作改走 foreground 主屏；
     * 加速模式的本地直通（只识别 display 指令）随之自动停用。
     */
    val supportsVirtualDisplay: Boolean get() = sdk == 0 || sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    /**
     * 无障碍截屏（AccessibilityService.takeScreenshot）与按显示器枚举窗口（windowsOnAllDisplays）：需要 Android 11（API 30）。
     * 更低版本读屏走 getWindows() / rootInActiveWindow 兼容路径，截屏类功能不可用。
     */
    val supportsScreenCapture: Boolean get() = sdk == 0 || sdk >= Build.VERSION_CODES.R

    /** 实时模糊（RenderEffect / RuntimeShader）：需要 Android 12（API 31）。更低版本只有渐变遮罩，壁纸模糊降低预渲染分辨率。 */
    val supportsRealtimeBlur: Boolean get() = sdk == 0 || sdk >= Build.VERSION_CODES.S

    /** ImageDecoder：需要 Android 9（API 28）。更低版本壁纸解码走 BitmapFactory。 */
    val supportsImageDecoder: Boolean get() = sdk == 0 || sdk >= Build.VERSION_CODES.P

    /** 免存储权限写入系统相册（MediaStore RELATIVE_PATH / IS_PENDING）：需要 Android 10（API 29）。更低版本隐藏「保存到相册」。 */
    val supportsGallerySave: Boolean get() = sdk == 0 || sdk >= Build.VERSION_CODES.Q
}