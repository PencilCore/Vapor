// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncompleteReplyDetectorTest {
    @Test
    fun colonAndEllipsisEndingsAreUnfinished() {
        assertTrue(IncompleteReplyDetector.looksUnfinished("答案是 **D.示例选项**。点击 D 选项继续："))
        assertTrue(IncompleteReplyDetector.looksUnfinished("我先看看界面：\n"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("下一步是这样的：\n```"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("**点击 D 选项继续：**"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("步骤如下:\n1. 打开设置，"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("我继续操作…"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("https://example.com →"))
    }

    @Test
    fun completeRepliesAreNotUnfinished() {
        assertFalse(IncompleteReplyDetector.looksUnfinished(""))
        assertFalse(IncompleteReplyDetector.looksUnfinished("   "))
        assertFalse(IncompleteReplyDetector.looksUnfinished("好了，已经点好了。"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("答案：D"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("好的，"))
        // 正常代码块结尾（上一行有冒号但正文已经给出内容）不算半句话。
        assertFalse(IncompleteReplyDetector.looksUnfinished("可以这样写：\n```kotlin\nval x = 1\n```"))
    }

    @Test
    fun unclosedStructuresAndDanglingWordsAreUnfinished() {
        // 停在没闭合的代码块 / 公式块 / 粗体 / 括号 / 行内代码里。
        assertTrue(IncompleteReplyDetector.looksUnfinished("示例如下：\n```kotlin\nfun main() {"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("公式如下：\n\$\$\na^2 + b^2"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("**重点还在后面"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("这行只写了半个括号（比如"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("可以先用 `npm install"))
        // 结尾悬空的连接词 / 英文虚词。
        assertTrue(IncompleteReplyDetector.looksUnfinished("包括苹果、香蕉以及"))
        assertTrue(IncompleteReplyDetector.looksUnfinished("The answer depends on the"))
    }

    @Test
    fun balancedStructuresAndOrdinaryEndingsAreNotUnfinished() {
        assertFalse(IncompleteReplyDetector.looksUnfinished("公式：\$\$a^2 + b^2 = c^2\$\$"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("结果（含缓存）已经算好了。"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("运行 `npm install` 即可。"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("**重点**在最后。"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("这只是一段普通结尾"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("变量名是 `from`"))
        assertFalse(IncompleteReplyDetector.looksUnfinished("配置 `{\"a\": 1}` 就行。"))
    }

    @Test
    fun announcedNextActionWithoutToolCallIsDetected() {
        // 模型只说了「下一步要做什么」却没真的调用工具：任务像突然中断一样停在这里。
        assertTrue(IncompleteReplyDetector.announcesAction("哼～先查查浏览器叫什么名字～"))
        assertTrue(IncompleteReplyDetector.announcesAction("本小姐这就点登录去～"))
        assertTrue(IncompleteReplyDetector.announcesAction("让本小姐看看～"))
        assertTrue(IncompleteReplyDetector.announcesAction("我先看看你的成绩单。"))
        assertTrue(IncompleteReplyDetector.announcesAction("接下来去查成绩。"))
        assertTrue(IncompleteReplyDetector.announcesAction("本小姐这就用 OCR 读验证码！"))
        assertTrue(IncompleteReplyDetector.announcesAction("Let me check the browser name first."))
    }

    @Test
    fun finishedRepliesAreNotActionAnnouncements() {
        assertFalse(IncompleteReplyDetector.announcesAction(""))
        assertFalse(IncompleteReplyDetector.announcesAction("   "))
        assertFalse(IncompleteReplyDetector.announcesAction("好了，已经点好了。"))
        assertFalse(IncompleteReplyDetector.announcesAction("已经完成。"))
        assertFalse(IncompleteReplyDetector.announcesAction("答案：D"))
        assertFalse(IncompleteReplyDetector.announcesAction("已完成分析，结论是不会被降级。"))
        // 问句是在向用户确认，不是「只说不做」。
        assertFalse(IncompleteReplyDetector.announcesAction("要不要我帮你看看？"))
        // 是给用户的建议，不是模型宣布自己要去操作。
        assertFalse(IncompleteReplyDetector.announcesAction("你可以先试试重启手机～"))
        assertFalse(IncompleteReplyDetector.announcesAction("你先看看这个设置项。"))
        assertFalse(IncompleteReplyDetector.announcesAction("Let me know if you need anything else."))
        assertFalse(IncompleteReplyDetector.announcesAction("Done."))
        // 角色扮演 / 闲聊的正常收尾：上一句的「I'll look forward to it」不是宣布下一步操作，
        // 不能按最后一句里的英文句点误切成整段再去匹配，否则会触发自动续跑把同一段回复再生成两遍。
        assertFalse(
            IncompleteReplyDetector.announcesAction(
                "Ohh~ so you're training just to fight me for real? " +
                    "I guess I'll look forward to it a little. When you're done training, come compare with me. " +
                    "And when that time comes, I might not be the one blushing, you know～",
            ),
        )
        assertFalse(IncompleteReplyDetector.announcesAction("I'll look forward to it."))
        // 「需要我再帮你翻订单，就直说啊」是给用户的提议，不是模型宣布自己现在要去翻。
        assertFalse(IncompleteReplyDetector.announcesAction("需要我再帮你翻订单细节，就直说啊。"))
    }
}