// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.automation

import org.junit.Assert.assertTrue
import org.junit.Test

/** 学习总结输入摘要：界面树再长也不能把后面步骤的标题行（应用名 / 页面 / 描述）挤掉。 */
class LearnDigestTest {

    @Test
    fun digestKeepsEveryStepHeadWhenTreesAreLarge() {
        val steps = (1..8).map { i ->
            LearnStepRecord(
                index = i,
                action = "click",
                actionLabel = "点击",
                packageName = "com.app$i",
                appName = "应用$i",
                detail = "点击「按钮$i」",
                tree = "很长的界面树节点".repeat(450),
            )
        }
        val session = LearnSession(
            id = "s1",
            createdAt = 0L,
            durationMs = 8000L,
            steps = steps,
            intro = "把每个应用都点一遍",
        )
        val digest = LearnText.buildDigest(session, maxChars = 12_000)
        assertTrue("digest length=${digest.length}", digest.length <= 12_000)
        for (i in 1..8) {
            assertTrue("missing step head $i", digest.contains("#$i [点击] 应用$i：点击「按钮$i」"))
        }
    }
}