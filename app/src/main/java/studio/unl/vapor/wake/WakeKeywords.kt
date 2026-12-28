// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.wake

import android.content.Context
import java.io.File

/**
 * 唤醒词表（sherpa-onnx KWS 的 phone+ppinyin token 序列）。
 *
 * token 由官方模型 tokens.txt / en.phone 按 text2token 同款规则生成：
 * 英文按 en.phone 音素（HEY VAPOR → HH EY1 V EY1 P ER0），中文按拼音声母 + 韵母（嘿 → h ēi，小 → x iǎo，维 → w éi）。
 * 已用合成语音实测：英文「Hey Vapor」「Vapor」、中文口音「嘿 Vapor」「嘿维珀」「维珀」「小V / 小薇」都能命中，
 * 日常中英文句子（问天气、让我开门等）不误触。
 * 每行格式：`<token ...> @<标签>`；标签含中文也可以，命中时原样返回。
 */
internal object WakeKeywords {
    const val TEXT = """HH EY1 V EY1 P ER0 @HEY_VAPOR
V EY1 P ER0 @VAPOR
h ēi V EY1 P ER0 @嘿Vapor
h ēi w éi p ò @嘿维珀
w éi p ò @维珀
x iǎo V IY1 @小V
x iǎo w ēi @小薇
h ēi x iǎo V IY1 @嘿小V
h ēi x iǎo w ēi @嘿小微
"""

    /** 写入 filesDir/wake/keywords.txt（内容不变时不重写），返回文件。 */
    fun ensureFile(context: Context): File {
        val dir = File(context.filesDir, "wake").apply { mkdirs() }
        val file = File(dir, "keywords.txt")
        val bytes = TEXT.toByteArray(Charsets.UTF_8)
        val same = file.isFile && file.length() == bytes.size.toLong() &&
            runCatching { file.readBytes().contentEquals(bytes) }.getOrDefault(false)
        if (!same) {
            // 先写临时文件再改名替换，避免服务正在读取时读到半个文件
            val tmp = File(dir, "keywords.txt.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.writeBytes(bytes)
                tmp.delete()
            }
        }
        return file
    }
}