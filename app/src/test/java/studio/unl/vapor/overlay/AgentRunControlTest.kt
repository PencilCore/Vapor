// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.overlay

import com.pencilcore.vapor.core.RunPauseGate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentRunControlTest {
    @Before
    fun reset() {
        AgentRunControl.unbind()
        AgentRunControl.bind(onStop = {}, onSupplement = {})
        AgentRunControl.onRunStarted()
    }

    @Test
    fun takeoverNotifiesModelOnStartAndHandBack() {
        AgentRunControl.beginTakeover("vd-7")
        val started = AgentRunControl.consumeNotices()
        assertEquals(1, started.size)
        // 接管 / 交还说明统一用英文写给模型（见 AgentRunControl 的 notice 文案）。
        assertTrue(started[0].contains("Take over"))
        assertTrue(started[0].contains("vd-7"))
        // 取走即清空，不会重复注入。
        assertTrue(AgentRunControl.consumeNotices().isEmpty())

        AgentRunControl.endTakeover()
        val ended = AgentRunControl.consumeNotices()
        assertEquals(1, ended.size)
        assertTrue(ended[0].contains("handed control"))
        assertTrue(ended[0].contains("resumes"))
    }

    @Test
    fun resumeFromTakeoverAlsoNotifiesHandBack() {
        AgentRunControl.beginTakeover("vd-1")
        AgentRunControl.consumeNotices()
        AgentRunControl.resume()
        val ended = AgentRunControl.consumeNotices()
        assertEquals(1, ended.size)
        assertTrue(ended[0].contains("handed control"))
        // 之后再走 endTakeover 不应重复记一条。
        AgentRunControl.endTakeover()
        assertTrue(AgentRunControl.consumeNotices().isEmpty())
    }

    @Test
    fun takeoverWhenIdleStillQueuesNoticesForNextRun() {
        AgentRunControl.onRunFinished(failed = false)
        AgentRunControl.beginTakeover("vd-2")
        AgentRunControl.endTakeover()
        val notices = AgentRunControl.consumeNotices()
        assertEquals(2, notices.size)
        assertTrue(notices[0].contains("Take over"))
        assertTrue(notices[1].contains("handed control"))
        assertTrue(AgentRunControl.consumeNotices().isEmpty())
    }

    @Test
    fun unbindClearsPendingTakeoverNotices() {
        AgentRunControl.beginTakeover("vd-3")
        AgentRunControl.unbind()
        assertTrue(AgentRunControl.consumeNotices().isEmpty())
    }

    @Test
    fun takeoverPausesRunningAgentAndRestoresOnExit() {
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
        AgentRunControl.beginTakeover("vd-7")
        assertEquals(RunPhase.PAUSED, AgentRunControl.state.value.phase)
        assertTrue(AgentRunControl.state.value.takeover)
        assertEquals("vd-7", AgentRunControl.state.value.takeoverId)
        assertTrue(RunPauseGate.isPaused)

        AgentRunControl.endTakeover()
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
        assertFalse(AgentRunControl.state.value.takeover)
        assertFalse(RunPauseGate.isPaused)
    }

    @Test
    fun manualPauseSurvivesTakeoverExit() {
        AgentRunControl.pause()
        AgentRunControl.beginTakeover()
        AgentRunControl.endTakeover()
        // 手动暂停仍然生效，不会被退出接管顺手恢复。
        assertEquals(RunPhase.PAUSED, AgentRunControl.state.value.phase)
        assertTrue(RunPauseGate.isPaused)

        AgentRunControl.resume()
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
    }

    @Test
    fun handBackInsideTakeoverRestoresAgent() {
        AgentRunControl.beginTakeover()
        AgentRunControl.resume()
        assertFalse(AgentRunControl.state.value.takeover)
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
        // 随后退出二级界面触发的 endTakeover 不应再次改动状态。
        AgentRunControl.endTakeover()
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
    }

    @Test
    fun takeoverWhenIdleDoesNotFakePausedPhase() {
        AgentRunControl.onRunFinished(failed = false)
        assertEquals(RunPhase.FINISHED, AgentRunControl.state.value.phase)
        AgentRunControl.beginTakeover("vd-2")
        assertTrue(AgentRunControl.state.value.takeover)
        assertEquals(RunPhase.FINISHED, AgentRunControl.state.value.phase)

        AgentRunControl.endTakeover()
        assertFalse(AgentRunControl.state.value.takeover)
        assertEquals(RunPhase.FINISHED, AgentRunControl.state.value.phase)
    }

    @Test
    fun beginTakeoverTwiceKeepsLatestDisplayId() {
        AgentRunControl.beginTakeover("vd-1")
        AgentRunControl.beginTakeover("vd-2")
        assertEquals("vd-2", AgentRunControl.state.value.takeoverId)
        assertEquals(RunPhase.PAUSED, AgentRunControl.state.value.phase)
    }

    @Test
    fun supplementHandsBackAndInvokesHandler() {
        var received: String? = null
        AgentRunControl.unbind()
        AgentRunControl.bind(onStop = {}, onSupplement = { received = it })
        AgentRunControl.onRunStarted()
        AgentRunControl.beginTakeover()

        AgentRunControl.supplement("继续点确认")
        assertEquals("继续点确认", received)
        assertFalse(AgentRunControl.state.value.takeover)
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
    }

    @Test
    fun newRunStartedDuringTakeoverWaitsForHandBack() {
        AgentRunControl.beginTakeover()
        AgentRunControl.onRunStarted()
        assertEquals(RunPhase.PAUSED, AgentRunControl.state.value.phase)
        assertTrue(AgentRunControl.state.value.takeover)
        assertTrue(RunPauseGate.isPaused)

        AgentRunControl.resume()
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
    }

    @Test
    fun takeoverOnlyPausesOwningConversation() {
        AgentRunControl.unbind()
        AgentRunControl.bind(onStop = {}, onSupplement = {})
        AgentRunControl.onRunStarted("conv-B")
        AgentRunControl.beginTakeover("vd-a", "conv-A")

        // 只暂停虚拟屏所属会话 A；正在跑的其他会话 B 不受影响（闸门、运行态、说明都不串台）。
        assertTrue(RunPauseGate.isPausedFor("conv-A"))
        assertFalse(RunPauseGate.isPausedFor("conv-B"))
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
        assertTrue(AgentRunControl.consumeNotices("conv-B").isEmpty())
        assertEquals(1, AgentRunControl.consumeNotices("conv-A").size)

        AgentRunControl.endTakeover()
        assertFalse(RunPauseGate.isPausedFor("conv-A"))
        assertFalse(RunPauseGate.isPausedFor("conv-B"))
        assertEquals(1, AgentRunControl.consumeNotices("conv-A").size)
        assertTrue(AgentRunControl.consumeNotices("conv-B").isEmpty())
    }

    @Test
    fun otherConversationRunStartsNormallyWhileTakeoverHolds() {
        AgentRunControl.onRunStarted("conv-A")
        AgentRunControl.beginTakeover("vd-a", "conv-A")
        assertEquals(RunPhase.PAUSED, AgentRunControl.state.value.phase)

        // 会话 A 处于接管暂停时，切到会话 B 发起新运行：B 照常跑，A 的暂停保持。
        AgentRunControl.onRunStarted("conv-B")
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
        assertFalse(RunPauseGate.isPausedFor("conv-B"))
        assertTrue(RunPauseGate.isPausedFor("conv-A"))

        AgentRunControl.endTakeover()
        assertFalse(RunPauseGate.isPausedFor("conv-A"))
        assertEquals(RunPhase.RUNNING, AgentRunControl.state.value.phase)
    }

    @Test
    fun stopClearsGateAndKeepsTakeoverUntilExit() {
        AgentRunControl.beginTakeover("vd-3")
        AgentRunControl.stop()
        assertFalse(RunPauseGate.isPaused)
        assertTrue(AgentRunControl.state.value.takeover)
        assertEquals("vd-3", AgentRunControl.state.value.takeoverId)
        AgentRunControl.endTakeover()
        assertFalse(AgentRunControl.state.value.takeover)
        // 已停止的 run 不会因为退出接管而被错误恢复成运行中。
        assertFalse(AgentRunControl.state.value.phase == RunPhase.RUNNING)
    }
}