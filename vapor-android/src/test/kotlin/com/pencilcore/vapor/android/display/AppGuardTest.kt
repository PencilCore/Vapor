// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppGuardTest {
    @Test
    fun detectsRiskControlNoticeAcrossApps() {
        val dump = """
            窗口 #1 type=APPLICATION pkg=com.example.chat active=true
            [1] 安全风险提示
            [2] 检测到你的账号存在安全风险，为保障资金安全，当前操作已被限制。
            [3] 点 我知道了
        """.trimIndent()
        val verdict = AppGuard.inspect(dump)
        assertNotNull(verdict)
        assertEquals(AppGuard.Risk.RISK_CONTROL, verdict!!.risk)
        assertTrue(verdict.matched.contains("安全风险提示"))
        assertTrue(AppGuard.notice(verdict).contains("请立即停止"))
        assertTrue(AppGuard.notice(verdict).contains("不要重试"))
    }

    @Test
    fun contextRiskPhraseNeedsPromptMarker() {
        val prompt = "窗口 #1 pkg=com.ss.android.ugc.aweme\n[1] 操作过于频繁\n[2] 请稍后再试"
        val verdict = AppGuard.inspectRiskControl(prompt)
        assertNotNull(verdict)
        assertTrue(verdict!!.matched.contains("操作过于频繁"))

        // 普通文章/聊天正文里出现单个词不应误报为风控提示。
        assertNull(AppGuard.inspectRiskControl("今天看到一篇新闻，说某游戏封禁了很多账号，讨论很热烈"))
        assertNull(AppGuard.inspectRiskControl("朋友发来消息：这个操作异常吗？"))
    }

    @Test
    fun detectsSensitivePagesAcrossApps() {
        val pay = AppGuard.inspect("窗口 #1 pkg=com.example.pay\n[1] 收付款\n[2] 向商家付款\n[3] 付款码")
        assertNotNull(pay)
        assertEquals(AppGuard.Risk.SENSITIVE_PAGE, pay!!.risk)
        assertEquals("支付/收付款", pay.label)

        val redPacket = AppGuard.inspect("窗口 #1 pkg=com.example.chat\n[1] 塞钱进红包\n[2] 发送红包")
        assertNotNull(redPacket)
        assertEquals("转账/红包", redPacket!!.label)

        val wallet = AppGuard.inspect("窗口 #1 pkg=com.example.chat\n[1] 零钱\n[2] 提现\n[3] 充值")
        assertNotNull(wallet)
        assertEquals("钱包/零钱", wallet!!.label)

        val bill = AppGuard.inspect("窗口 #1 pkg=com.example.video\n[1] 账单详情\n[2] 交易单号 4200001\n[3] 商户全称")
        assertNotNull(bill)
        assertEquals("账单明细", bill!!.label)

        val login = AppGuard.inspect("窗口 #1 pkg=com.example.im\n[1] 身份验证\n[2] 获取验证码\n[3] 授权登录")
        assertNotNull(login)
        assertEquals("登录/授权/身份验证", login!!.label)
    }

    @Test
    fun ignoresOrdinaryPage() {
        val chat = """
            窗口 #1 type=APPLICATION pkg=com.example.chat active=true
            [1] 张三：今晚吃什么？
            [2] 我：随便，楼下看看。
            [3] 输入消息
        """.trimIndent()
        assertNull(AppGuard.inspect(chat))
        assertNull(AppGuard.inspect(""))
    }

    @Test
    fun riskControlInspectionSeparatesRiskControlFromSensitivePages() {
        val sensitiveText = "窗口 #1 pkg=com.example.chat\n[1] 收付款\n[2] 向商家付款"
        assertNull(AppGuard.inspectRiskControl(sensitiveText))
        val sensitive = AppGuard.inspect(sensitiveText)
        assertNotNull(sensitive)
        assertEquals(AppGuard.Risk.SENSITIVE_PAGE, sensitive!!.risk)
        assertTrue(AppGuard.notice(sensitive).contains("交给用户手动确认"))
    }

    @Test
    fun sensitiveClickTargetsAreDetected() {
        assertEquals("转账", AppGuard.sensitiveTarget("转账"))
        assertEquals("收付款", AppGuard.sensitiveTarget("收付款"))
        assertNotNull(AppGuard.sensitiveTarget("发红包"))
        assertNotNull(AppGuard.sensitiveTarget("确认支付"))
        assertNull(AppGuard.sensitiveTarget("发送"))
        assertNull(AppGuard.sensitiveTarget("返回"))
    }

    @Test
    fun pacingDelayIsHumanLikeAndNotesAreGeneric() {
        val random = kotlin.random.Random(42)
        var baseCount = 0
        var pauseCount = 0
        repeat(500) {
            val d = AppGuard.nextPacingDelayMs(random)
            assertTrue(d >= AppGuard.PACING_MIN_MS && d < AppGuard.PACING_MAX_MS)
            if (d < AppGuard.PACING_BASE_MAX_MS) baseCount++
            if (d >= AppGuard.PACING_BASE_MAX_MS) pauseCount++
        }
        assertTrue(baseCount > pauseCount)
        assertTrue(pauseCount > 0)
        assertTrue(AppGuard.OPEN_NOTE.contains("所有应用"))
        assertTrue(AppGuard.OPEN_NOTE.contains("0.65–1.6"))
        assertTrue(AppGuard.TRIAGE_CAUTION.contains("every app"))
        assertTrue(AppGuard.TRIAGE_CAUTION.contains("risk-control"))
        assertTrue(!AppGuard.OPEN_NOTE.contains("聊天应用保守模式"))
        assertTrue(!AppGuard.TRIAGE_CAUTION.contains("chat caution"))
    }
}