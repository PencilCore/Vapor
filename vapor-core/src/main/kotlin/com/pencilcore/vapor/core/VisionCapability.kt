// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

/**
 * 当前所选模型是否具备视觉（图片输入）能力。
 * 由宿主在模型切换 / 设置变更时同步；虚拟屏在非视觉模型下不再抓取并回传截图，
 * 直接提示模型改用界面树（`display(action="ui")`），避免白拍一张图再被 provider 丢弃。
 */
object VisionCapability {
    @Volatile
    var currentModelSeesImages: Boolean = true
}