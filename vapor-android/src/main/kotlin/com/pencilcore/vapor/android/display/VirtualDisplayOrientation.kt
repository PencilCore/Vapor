// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

/**
 * 虚拟屏方向：PORTRAIT（竖屏）/ LANDSCAPE（横屏）。
 *
 * 虚拟屏没有独立的 rotation 属性（VirtualDisplay 只有 resize），方向直接用宽高表达：
 * 宽 > 高即横屏。切方向 = 把虚拟屏宽高互换（长边 / 短边不变），应用随新尺寸重新布局。
 */
enum class VirtualDisplayOrientation(val wire: String) {
    PORTRAIT("portrait"),
    LANDSCAPE("landscape"),
    ;

    /** 中文方向名（用于提示文案与工具回包）。 */
    val labelZh: String get() = if (this == LANDSCAPE) "横屏" else "竖屏"

    fun flipped(): VirtualDisplayOrientation = if (this == LANDSCAPE) PORTRAIT else LANDSCAPE

    companion object {
        /** 解析模型参数 / 持久化字符串；空或无法识别返回 null（调用方据此报错或走默认值）。 */
        fun parse(raw: String?): VirtualDisplayOrientation? = when (raw?.trim()?.lowercase()) {
            "landscape", "land", "horizontal", "wide", "横屏", "横" -> LANDSCAPE
            "portrait", "port", "vertical", "竖屏", "竖" -> PORTRAIT
            else -> null
        }

        /** 按虚拟屏当前宽高判定方向。 */
        fun of(width: Int, height: Int): VirtualDisplayOrientation =
            if (width > height) LANDSCAPE else PORTRAIT

        /**
         * 把基础尺寸 (width, height) 调整成 [orientation] 对应的形状（只互换长边 / 短边，不改变大小）。
         * [orientation] 为 null 时原样返回：默认跟随主屏当前的宽高形状。
         */
        fun orient(width: Int, height: Int, orientation: VirtualDisplayOrientation?): Pair<Int, Int> =
            when (orientation) {
                null -> width to height
                LANDSCAPE -> maxOf(width, height) to minOf(width, height)
                PORTRAIT -> minOf(width, height) to maxOf(width, height)
            }
    }
}