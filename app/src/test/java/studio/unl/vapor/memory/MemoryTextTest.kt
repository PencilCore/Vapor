// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTextTest {
    @Test
    fun cleanAccessibilityDumpKeepsOnlyLabelsAndDropsNoise() {
        val dump = """
            「外滩夜景攻略」 #title [可点击] (40,120,900,180)
              「周末人很多，建议傍晚去」 #subtitle (40,200,900,260)
              「（无文字）」 #icon [可点击] (1000,120,1080,200)
              「周末人很多，建议傍晚去」 #subtitle (40,280,900,340)
                「收藏」 [可点击] (960,400,1080,480)
            「立即领取（限时优惠）」 #cta [可点击、可编辑] (40,900,700,980)
        """.trimIndent()
        val cleaned = cleanAccessibilityDump(dump)
        assertEquals(
            listOf("外滩夜景攻略", "周末人很多，建议傍晚去", "收藏", "立即领取（限时优惠）"),
            cleaned.lines(),
        )
    }

    @Test
    fun cleanAccessibilityDumpUnderstandsCompactFormat() {
        val dump = """
            「外滩夜景攻略」#title[点](470,150)
              「周末人很多，建议傍晚去」#subtitle(470,230)
              [点](1040,160)
                「收藏」[点](1020,440)
            「立即领取（限时优惠）」#cta[点输](370,940)
        """.trimIndent()
        val cleaned = cleanAccessibilityDump(dump)
        assertEquals(
            listOf("外滩夜景攻略", "周末人很多，建议傍晚去", "收藏", "立即领取（限时优惠）"),
            cleaned.lines(),
        )
    }

    @Test
    fun cleanAccessibilityDumpKeepsInteractiveNodesWithBoundsClassAndHints() {
        // 当前界面树格式：可点击节点行尾带 [l,t,r,b] 边界，WebView / 空节点带 <类名>，输入框带 提示「hint」。
        // 这些行以前会被旧正则整行丢掉（只剩静态文字），导致闪记原文缺标题、按钮、列表项。
        val dump = """
            screen=1080x2400 status_bar=108 nav_bar=0 cutout=0
            窗口 #1 type=APPLICATION pkg=com.example.notes title=「笔记应用」 active=true bounds=(0,0,1080,2400)
              「外滩夜景攻略」#title[点](470,150)[40,120,900,180]
                「周末人很多，建议傍晚去」#subtitle(470,230)
                #search_edit[输]<EditText>提示「搜索笔记」(540,120)[0,100,1080,180]
                「张三」#et_name[输]提示「姓名」(300,400)[40,380,500,440]
                「收藏」#tv_fav[点](1020,440)[960,400,1080,480]
                  「立即领取（限时优惠）」#cta[点输](370,940)[40,900,700,980]
        """.trimIndent()
        val cleaned = cleanAccessibilityDump(dump)
        assertEquals(
            listOf(
                "外滩夜景攻略",
                "周末人很多，建议傍晚去",
                "搜索笔记",
                "张三",
                "姓名",
                "收藏",
                "立即领取（限时优惠）",
            ),
            cleaned.lines(),
        )
    }

    @Test
    fun cleanAccessibilityDumpHandlesBlankInput() {
        assertEquals("", cleanAccessibilityDump(""))
        assertTrue(cleanAccessibilityDump("not a dump line").isBlank())
    }

    @Test
    fun deriveMemoryTitlePrefersUsableWindowTitleThenFirstLine() {
        assertEquals("外滩夜景攻略", deriveMemoryTitle("外滩夜景攻略\n第二行", "笔记应用", "笔记应用", "com.example.notes"))
        // 窗口标题是类名 / 包名时不能用，退回正文第一行
        assertEquals("外滩夜景攻略", deriveMemoryTitle("外滩夜景攻略\n第二行", "com.example.notes/.MainActivity", "笔记应用", "com.example.notes"))
        assertEquals("外滩夜景攻略", deriveMemoryTitle("外滩夜景攻略\n第二行", "com.example.notes", "笔记应用", "com.example.notes"))
        // 没有文字时用应用名兜底
        assertEquals("视频应用闪记", deriveMemoryTitle("", "", "视频应用", "com.example.video"))
        assertEquals("闪记", deriveMemoryTitle("", "", null, null))
    }

    @Test
    fun memorySnippetFlattensAndTruncates() {
        assertEquals("第一行 第二行", memorySnippet("第一行\n\n第二行 "))
        val long = "一二三四五六七八九十".repeat(10)
        val snippet = memorySnippet(long, maxChars = 12)
        assertEquals(13, snippet.length) // 12 个字 + 省略号
        assertTrue(snippet.endsWith("…"))
    }
}