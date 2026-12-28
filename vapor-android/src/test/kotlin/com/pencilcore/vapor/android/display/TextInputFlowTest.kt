// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInputFlowTest {
    @Test
    fun `verify detects injected text appended to empty field`() {
        assertEquals(TextVerification.CONTAINS, TextInputFlow.verify("", "DeepSeek", "DeepSeek"))
        assertEquals(TextVerification.CONTAINS, TextInputFlow.verify("abc", "abcdef", "def"))
    }

    @Test
    fun `verify reports unchanged when injection is silently dropped`() {
        val v = TextInputFlow.verify("", "", "DeepSeek")
        assertEquals(TextVerification.UNCHANGED, v)
        assertFalse(v.landed)
        assertEquals(TextVerification.UNCHANGED, TextInputFlow.verify("旧文字", "旧文字", "新文字"))
    }

    @Test
    fun `verify treats masked or truncated change as landed`() {
        val masked = TextInputFlow.verify("", "••••••", "secret")
        assertEquals(TextVerification.CHANGED, masked)
        assertTrue(masked.landed)
        assertTrue(TextInputFlow.verify("a", "ab", "abc").landed)
    }

    @Test
    fun `verify is unknown without readback snapshots`() {
        assertEquals(TextVerification.UNKNOWN, TextInputFlow.verify(null, "x", "x"))
        assertEquals(TextVerification.UNKNOWN, TextInputFlow.verify("", null, "x"))
        assertFalse(TextVerification.UNKNOWN.landed)
    }

    @Test
    fun `paste button label matches exact labels only`() {
        assertTrue(TextInputFlow.isPasteButtonLabel("粘贴"))
        assertTrue(TextInputFlow.isPasteButtonLabel(" 粘贴 "))
        assertTrue(TextInputFlow.isPasteButtonLabel("Paste"))
        assertTrue(TextInputFlow.isPasteButtonLabel("paste"))
        assertFalse(TextInputFlow.isPasteButtonLabel("粘贴板"))
        assertFalse(TextInputFlow.isPasteButtonLabel("复制"))
        assertFalse(TextInputFlow.isPasteButtonLabel(null))
        assertFalse(TextInputFlow.isPasteButtonLabel(""))
    }

    @Test
    fun `fallback order goes set text then borrowed clipboard then paste button`() {
        assertEquals(
            listOf(TextInputChannel.SET_TEXT, TextInputChannel.CLIPBOARD, TextInputChannel.PASTE_BUTTON),
            TextInputFlow.FALLBACK_CHANNELS,
        )
        assertEquals("按键事件", TextInputChannel.KEY_EVENTS.label)
        assertEquals("剪贴板粘贴键", TextInputChannel.CLIPBOARD.label)
        assertEquals("界面「粘贴」按钮", TextInputChannel.PASTE_BUTTON.label)
        assertEquals("无障碍写入", TextInputChannel.SET_TEXT.label)
    }

    @Test
    fun `failure message lists tried channels and gives next steps`() {
        val outcome = TextInputOutcome(
            ok = false,
            verification = TextVerification.UNCHANGED,
            via = TextInputChannel.PASTE_BUTTON,
            attempted = listOf(
                TextInputChannel.KEY_EVENTS,
                TextInputChannel.SET_TEXT,
                TextInputChannel.CLIPBOARD,
                TextInputChannel.PASTE_BUTTON,
            ),
        )
        val msg = TextInputFlow.failureMessage(outcome)
        assertTrue(msg.contains("文本注入失败"))
        assertTrue(msg.contains("输入框内容没有变化"))
        assertTrue(msg.contains("按键事件 → 无障碍写入 → 剪贴板粘贴键 → 界面「粘贴」按钮"))
        assertTrue(msg.contains("接管"))
        assertTrue(TextInputFlow.verificationNote(outcome).contains("没有变化"))
    }

    @Test
    fun `expectedAfterDelete trims trailing code points and handles clear all`() {
        assertEquals("", TextInputFlow.expectedAfterDelete("abc", 1, all = true))
        assertEquals("ab", TextInputFlow.expectedAfterDelete("abc", 1, all = false))
        assertEquals("", TextInputFlow.expectedAfterDelete("abc", 5, all = false))
        assertEquals("", TextInputFlow.expectedAfterDelete("ab", 5, all = false))
        assertEquals("", TextInputFlow.expectedAfterDelete("", 1, all = false))
        // 按 code point 删除，代理对（emoji）算一个字符，和 HostTree 的清空/裁剪逻辑一致。
        assertEquals("你好", TextInputFlow.expectedAfterDelete("你好😀", 1, all = false))
        assertEquals("ab", TextInputFlow.expectedAfterDelete("ab😀", 1, all = false))
    }

    @Test
    fun `verifyDelete distinguishes deleted changed unchanged unknown`() {
        assertEquals(TextDeleteVerification.DELETED, TextInputFlow.verifyDelete("abc", "ab", 1, all = false))
        assertEquals(TextDeleteVerification.DELETED, TextInputFlow.verifyDelete("abc", "", 1, all = true))
        assertEquals(TextDeleteVerification.UNCHANGED, TextInputFlow.verifyDelete("abc", "abc", 1, all = false))
        assertEquals(TextDeleteVerification.UNCHANGED, TextInputFlow.verifyDelete("abc", "abc", 1, all = true))
        assertEquals(TextDeleteVerification.CHANGED, TextInputFlow.verifyDelete("abcdef", "ab", 1, all = false))
        assertEquals(TextDeleteVerification.CHANGED, TextInputFlow.verifyDelete("abc", "x", 1, all = true))
        assertEquals(TextDeleteVerification.UNKNOWN, TextInputFlow.verifyDelete(null, "ab", 1, all = false))
        assertEquals(TextDeleteVerification.UNKNOWN, TextInputFlow.verifyDelete("abc", null, 1, all = false))
        assertTrue(TextDeleteVerification.DELETED.landed)
        assertTrue(TextDeleteVerification.CHANGED.landed)
        assertFalse(TextDeleteVerification.UNCHANGED.landed)
        assertFalse(TextDeleteVerification.UNKNOWN.landed)
    }

    @Test
    fun `delete failure message lists tried channels and gives next steps`() {
        val outcome = TextDeleteOutcome(
            ok = false,
            verification = TextDeleteVerification.UNCHANGED,
            via = TextDeleteChannel.SET_TEXT,
            attempted = listOf(TextDeleteChannel.KEY_EVENTS, TextDeleteChannel.SET_TEXT),
        )
        val msg = TextInputFlow.deleteFailureMessage(outcome)
        assertTrue(msg.contains("删除文字失败"))
        assertTrue(msg.contains("输入框文字没有变化"))
        assertTrue(msg.contains("按键退格 → 无障碍写入"))
        assertTrue(msg.contains("capture_input"))
        assertTrue(TextInputFlow.deleteVerificationNote(outcome).contains("没有变化"))
        val ok = TextDeleteOutcome(ok = true, verification = TextDeleteVerification.DELETED, via = TextDeleteChannel.SET_TEXT)
        assertTrue(TextInputFlow.deleteVerificationNote(ok).contains("按预期删除"))
        val unknown = TextDeleteOutcome(ok = true, verification = TextDeleteVerification.UNKNOWN, via = TextDeleteChannel.KEY_EVENTS)
        assertTrue(TextInputFlow.deleteVerificationNote(unknown).contains("未做回读验证"))
        assertEquals("按键退格", TextDeleteChannel.KEY_EVENTS.label)
        assertEquals("无障碍写入", TextDeleteChannel.SET_TEXT.label)
    }

    @Test
    fun `verification notes cover landed and unknown outcomes`() {
        val ok = TextInputOutcome(ok = true, verification = TextVerification.CONTAINS, via = TextInputChannel.KEY_EVENTS)
        assertTrue(TextInputFlow.verificationNote(ok).contains("已回读确认"))
        val unknown = TextInputOutcome(ok = true, verification = TextVerification.UNKNOWN, via = TextInputChannel.KEY_EVENTS)
        assertTrue(TextInputFlow.verificationNote(unknown).contains("未做回读验证"))
    }

    @Test
    fun `placeholder text reported as field text is normalized to empty content`() {
        assertTrue(TextInputFlow.isPlaceholderOnly("搜索商品", "搜索商品"))
        assertTrue(TextInputFlow.isPlaceholderOnly(" 搜索商品 ", "搜索商品"))
        assertFalse(TextInputFlow.isPlaceholderOnly("搜索商品", "搜索"))
        assertFalse(TextInputFlow.isPlaceholderOnly("", "搜索商品"))
        assertFalse(TextInputFlow.isPlaceholderOnly("搜索商品", null))
        assertEquals("", TextInputFlow.effectiveText("搜索商品", "搜索商品"))
        assertEquals("已输入", TextInputFlow.effectiveText("已输入", "搜索商品"))
        assertEquals("已输入", TextInputFlow.effectiveText("已输入", ""))
        assertEquals("", TextInputFlow.effectiveText(null, "搜索商品"))
        // 占位提示归一化成空内容后，对空输入框执行删除是安全的空操作，不会把占位语裁剪后写回成正文。
        assertEquals("", TextInputFlow.expectedAfterDelete(TextInputFlow.effectiveText("搜索商品", "搜索商品"), 1, all = false))
    }

    @Test
    fun `diffEdit turns live typing deletions and replacements into delete plus insert`() {
        assertEquals(TextEdit(0, "a"), TextInputFlow.diffEdit("", "a"))
        assertEquals(TextEdit(0, "bc"), TextInputFlow.diffEdit("a", "abc"))
        assertEquals(TextEdit(1, ""), TextInputFlow.diffEdit("abc", "ab"))
        assertEquals(TextEdit(2, ""), TextInputFlow.diffEdit("abc", "a"))
        assertEquals(TextEdit(3, ""), TextInputFlow.diffEdit("abc", ""))
        // 中间光标插入 / 选中替换：公共前缀之后的内容整体删掉再键入新尾部。
        assertEquals(TextEdit(2, "Xcd"), TextInputFlow.diffEdit("abcd", "abXcd"))
        assertEquals(TextEdit(5, "你好"), TextInputFlow.diffEdit("nihao", "你好"))
        // 按 code point 计数：emoji 算一个字符，删除数量与 expectedAfterDelete 对得上。
        val emoji = "ab😀"
        assertEquals(TextEdit(1, ""), TextInputFlow.diffEdit(emoji, "ab"))
        assertEquals("ab", TextInputFlow.expectedAfterDelete(emoji, 1, all = false))
        assertEquals(TextEdit(0, ""), TextInputFlow.diffEdit("同样的文字", "同样的文字"))
    }

    @Test
    fun `coalesceImeCommands merges adjacent inserts and deletes without reordering keys`() {
        // 相邻提交拼成一段文字；相邻退格累加计数（前面删 1 个 + 后面删 2 个）。
        assertEquals(
            listOf(
                VirtualImeCommand.Insert("你好"),
                VirtualImeCommand.Delete(1, 2),
                VirtualImeCommand.Key(66),
                VirtualImeCommand.Insert("a"),
                VirtualImeCommand.Delete(3, 0),
            ),
            coalesceImeCommands(
                listOf(
                    VirtualImeCommand.Insert("你"),
                    VirtualImeCommand.Insert(""),
                    VirtualImeCommand.Insert("好"),
                    VirtualImeCommand.Delete(1, 0),
                    VirtualImeCommand.Delete(0, 0),
                    VirtualImeCommand.Delete(0, 2),
                    VirtualImeCommand.Key(66),
                    VirtualImeCommand.Insert("a"),
                    VirtualImeCommand.Delete(1, 0),
                    VirtualImeCommand.Delete(2, 0),
                ),
            ),
        )
        // 空指令 / 空列表不产生任何注入；Key 两侧的同类型指令不会被跨过 Key 合并。
        assertEquals(emptyList<VirtualImeCommand>(), coalesceImeCommands(emptyList()))
        assertEquals(
            emptyList<VirtualImeCommand>(),
            coalesceImeCommands(listOf(VirtualImeCommand.Insert(""), VirtualImeCommand.Delete(0, 0))),
        )
        assertEquals(
            listOf(VirtualImeCommand.Insert("a"), VirtualImeCommand.Key(66), VirtualImeCommand.Insert("b")),
            coalesceImeCommands(
                listOf(VirtualImeCommand.Insert("a"), VirtualImeCommand.Key(66), VirtualImeCommand.Insert("b")),
            ),
        )
    }
}