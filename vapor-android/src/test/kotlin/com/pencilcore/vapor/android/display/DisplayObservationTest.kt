// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android.display

import com.pencilcore.vapor.android.DisplayEditableField
import com.pencilcore.vapor.android.DisplayTreeDump
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayObservationTest {
    private val dumpA = DisplayTreeDump(
        windowCount = 1,
        text = "窗口 #1 type=APPLICATION pkg=com.demo title=「主页」 active=true bounds=(0,0,1080,2400)\n「设置」#btn_set[点](100,200)\n「取消」#btn_cancel[点](300,200)",
        editableFields = listOf(
            DisplayEditableField("搜索", "搜点什么", "et_search", false, 0, 0, 100, 50),
        ),
        activePackage = "com.demo",
        activeTitle = "主页",
        windowSignature = "1|1|com.demo|主页",
    )

    private val dumpB = dumpA.copy(
        text = dumpA.text.replace("「取消」", "「取消」") + "\n「确定」#btn_ok[点](500,200)",
    )

    @Test
    fun fnvDigestIsStableAndSensitive() {
        assertEquals(fnv1a64("abc"), fnv1a64("abc"))
        assertNotEquals(fnv1a64("abc"), fnv1a64("abd"))
        assertNotEquals(0L, fnv1a64("abc"))
    }

    @Test
    fun snapshotFromDumpCarriesTreeAndPackage() {
        val snap = snapshotFromDump(dumpA, "ui", editableSignature(dumpA.editableFields), 123L)
        assertEquals("com.demo", snap.packageName)
        assertEquals("1|1|com.demo|主页", snap.windowSignature)
        assertEquals(1, snap.windowCount)
        assertNotEquals(0L, snap.treeDigest)
        assertEquals(123L, snap.pixelDigest)
        assertTrue(snap.treeText.contains("设置"))
    }

    @Test
    fun evaluateWithoutBaselineIsUnknown() {
        val after = snapshotFromDump(dumpA, "ui", "", 1L)
        val outcome = evaluateAction(null, after)
        assertNull(outcome.changed)
    }

    @Test
    fun sameTreeWithDifferentPixelsIsVisualOnlyChange() {
        val before = snapshotFromDump(dumpA, "ui", editableSignature(dumpA.editableFields), 1L)
        val after = snapshotFromDump(dumpA, "ui", editableSignature(dumpA.editableFields), 999L)
        val outcome = evaluateAction(before, after)
        assertEquals(true, outcome.changed)
        assertTrue(outcome.visualOnly)
        assertFalse(outcome.pageSwitched)
        assertTrue(outcome.summary.contains("画面有变化"))
        assertTrue(outcome.summary.contains("界面树无变化"))

        // 树和画面都没变才算“未检测到界面变化”。
        val same = evaluateAction(before, before.copy(source = "ui"))
        assertEquals(false, same.changed)
        assertFalse(same.visualOnly)
        assertTrue(same.summary.contains("未检测到界面变化"))
    }

    @Test
    fun newTreeLabelIsReportedAsChanged() {
        val before = snapshotFromDump(dumpA, "ui", editableSignature(dumpA.editableFields), 1L)
        val after = snapshotFromDump(dumpB, "ui", editableSignature(dumpB.editableFields), 2L)
        val outcome = evaluateAction(before, after)
        assertEquals(true, outcome.changed)
        assertEquals("ui", after.source)
        assertTrue(outcome.summary.contains("界面已变化"))
        assertTrue(outcome.summary.contains("确定"))
    }

    @Test
    fun packageChangeIsReported() {
        val before = snapshotFromDump(dumpA, "ui", "", 1L)
        val after = snapshotFromDump(dumpA.copy(activePackage = "com.other"), "ui", "", 2L)
        val outcome = evaluateAction(before, after)
        assertEquals(true, outcome.changed)
        assertTrue(outcome.summary.contains("com.demo"))
        assertTrue(outcome.summary.contains("com.other"))
    }

    @Test
    fun pixelFallbackDetectsChangeWhenNoTree() {
        val before = DisplaySnapshot("screenshot", "com.demo", "", 0, 0L, "", "", 11L)
        val after = before.copy(pixelDigest = 22L)
        val outcome = evaluateAction(before, after)
        assertEquals(true, outcome.changed)
        assertTrue(outcome.summary.contains("画面"))

        val same = evaluateAction(before, before.copy(source = "ui"))
        assertEquals(false, same.changed)
    }

    @Test
    fun editableSignatureIgnoresCoordinatesButNotText() {
        val a = DisplayEditableField("你好", "提示", "et", true, 0, 0, 10, 10)
        val b = DisplayEditableField("你好", "提示", "et", true, 50, 80, 60, 90)
        val c = DisplayEditableField("你好呀", "提示", "et", true, 0, 0, 10, 10)
        assertEquals(editableSignature(listOf(a)), editableSignature(listOf(b)))
        assertNotEquals(editableSignature(listOf(a)), editableSignature(listOf(c)))
        assertTrue(evaluateAction(
            snapshotFromDump(dumpA, "ui", editableSignature(listOf(a)), 1L),
            snapshotFromDump(dumpA, "ui", editableSignature(listOf(c)), 2L),
        ).changed == true)
    }

    @Test
    fun treeLabelsSkipWindowAndPlaceholderLines() {
        val labels = treeLabels(dumpA.text + "\n  （输入法窗口：键盘已弹出，按键节点已略）")
        assertEquals(listOf("设置", "取消"), labels)
        assertFalse(labels.any { it.contains("输入法") })
    }

    @Test
    fun postActionTreeBlockCarriesHeaderLegendAndTreeText() {
        val block = formatPostActionTree("vd-1", "com.demo", 1080, 2400, 1, "窗口 #1 pkg=com.demo\n「确定」[点](500,200)")
        assertTrue(block.contains("[动作后界面树]"))
        assertTrue(block.contains("vd-1（com.demo 1080x2400，窗口 1 个）"))
        assertTrue(block.contains("「确定」[点](500,200)"))
        assertTrue(block.contains("坐标凭据已签发"))
        // 空树不生成块，避免动作结果里出现空标题。
        assertEquals("", formatPostActionTree("vd-1", "com.demo", 1080, 2400, 1, "   "))
        // 超长树会被截断到 action ui 输出同一上限（DeviceLogic.truncate 会追加一行省略提示）。
        val huge = formatPostActionTree("vd-1", "com.demo", 1080, 2400, 1, "行".repeat(30_000))
        assertTrue(huge.length <= ACTION_TREE_MAX_CHARS + 40)
        assertTrue(huge.contains("已截断"))
    }

    @Test
    fun unchangedActionHintReusesTreeInsteadOfPushingUi() {
        val hint = formatUnchangedActionHint(unchangedStreak = 1, imageAttached = false)
        assertTrue(hint.contains("界面未变化"))
        assertTrue(hint.contains("不要为确认再调"))
        assertTrue(hint.contains("坐标可直接沿用"))
        assertFalse(hint.contains("请先 display"))
        assertFalse(hint.contains("连续"))

        val withImage = formatUnchangedActionHint(unchangedStreak = 2, imageAttached = true)
        assertTrue(withImage.contains("已重新附带界面树与当前画面"))
        assertFalse(withImage.contains("不要为确认再调"))

        val stalled = formatUnchangedActionHint(unchangedStreak = UNCHANGED_STALL_STREAK, imageAttached = false)
        assertTrue(stalled.contains("连续 3 次观察到未变化"))
        assertTrue(stalled.contains("不要为确认再调"))
    }

    @Test
    fun unchangedUiReplyIsShortAndKeepsCoordinates() {
        val reply = formatUnchangedUiTreeReply("vd-1", "com.demo", 0)
        assertTrue(reply.contains("[界面树未变化]"))
        assertTrue(reply.contains("坐标沿用上次界面树"))
        assertFalse(reply.contains("连续"))
        assertTrue(reply.length < 200)

        val stalled = formatUnchangedUiTreeReply("vd-1", "com.demo", UNCHANGED_STALL_STREAK + 1)
        assertTrue(stalled.contains("连续 4 次观察到未变化"))
    }

    @Test
    fun stuckEscalationResetsAtTwoAndNeverRestarts() {
        assertEquals(2, STUCK_RESET_STREAK)
        assertEquals(3, STUCK_RESTART_STREAK)
        assertEquals(StuckEscalation.NONE, stuckEscalationFor(0))
        assertEquals(StuckEscalation.NONE, stuckEscalationFor(1))
        assertEquals(StuckEscalation.RESET, stuckEscalationFor(2))
        // 普通无变化不再升级到自动重启：3 次、5 次仍然只做非破坏性的观察重置。
        assertEquals(StuckEscalation.RESET, stuckEscalationFor(3))
        assertEquals(StuckEscalation.RESET, stuckEscalationFor(5))
    }

    @Test
    fun stuckResetNoticeTellsModelOldTreeIsVoidAndNeverAutoRestarts() {
        val notice = formatStuckResetNotice("vd-1", "com.demo", STUCK_RESET_STREAK, treeAttached = true, imageAttached = false)
        assertTrue(notice.contains("[卡住自动重置]"))
        assertTrue(notice.contains("连续 2 次"))
        assertTrue(notice.contains("旧界面树与旧坐标作废"))
        assertTrue(notice.contains("完整界面树"))
        assertTrue(notice.contains("不会自动重启虚拟屏"))

        val noTree = formatStuckResetNotice("vd-1", "com.demo", STUCK_RESET_STREAK, treeAttached = false, imageAttached = false)
        assertTrue(noTree.contains("没有读到新的界面树"))
    }

    @Test
    fun stuckRestartNoticeCarriesNewDisplayIdAndVoidsOldOne() {
        val notice = formatStuckRestartNotice(
            oldDisplayId = "vd-1", newDisplayId = "vd-9", newDisplayIdNum = 12,
            packageName = "com.demo", streak = STUCK_RESTART_STREAK, treeAttached = true, imageAttached = false,
        )
        assertTrue(notice.contains("[卡住自动重启]"))
        assertTrue(notice.contains("连续 3 次"))
        assertTrue(notice.contains("旧 display_id=vd-1 已失效"))
        assertTrue(notice.contains("新 display_id=vd-9"))
        assertTrue(notice.contains("displayId=12"))
        assertTrue(notice.contains("旧界面树与旧坐标全部作废"))
        assertTrue(notice.contains("重启后的完整界面树"))

        val failed = formatStuckRestartFailedNotice("vd-1", "com.demo", STUCK_RESTART_STREAK, "RELEASE_PENDING")
        assertTrue(failed.contains("[卡住自动重启失败]"))
        assertTrue(failed.contains("RELEASE_PENDING"))
        assertTrue(failed.contains("display(action=\"restart\""))
    }

    @Test
    fun uiStabilityTreatsSparseWebViewShellAsUnsettled() {
        val shell = DisplayTreeDump(
            windowCount = 1,
            text = "窗口 #1 type=APPLICATION pkg=com.example.qa title=「问答应用」 active=true bounds=(0,0,1080,2400)\n  [滚](540,1200)",
            windowSignature = "1|1|com.example.qa|问答应用",
        )
        assertTrue(UiTreeStability.looksUnsettled(shell))
        assertTrue(UiTreeStability.looksUnsettled(shell.copy(windowCount = 0)))
        assertTrue(UiTreeStability.looksUnsettled(shell.copy(text = "")))
    }

    @Test
    fun uiStabilityDetectsLoadingHintAndSettledPair() {
        val loading = dumpA.copy(
            text = dumpA.text + "\n「正在加载…」(540,1200)\n「更多」[点](10,10)",
            windowSignature = "1|1|com.demo|主页",
        )
        assertTrue(UiTreeStability.looksUnsettled(loading))
        assertFalse(UiTreeStability.isStablePair(dumpA, dumpA))
        // 内容相同但上一次还是骨架 → 不算稳定；内容已完整且连续两次一致才算。
        assertTrue(UiTreeStability.isStablePair(dumpB, dumpB))
        assertFalse(UiTreeStability.isStablePair(dumpA, dumpB))
    }

    @Test
    fun shellTreeChangeUsesPixelDigestNotWindowOnlyTree() {
        // 聊天应用这类不暴露节点的应用：树只有窗口行但 treeDigest 非 0，必须靠画面摘要判断变化。
        val shellBefore = DisplaySnapshot("ui", "com.example.chat", "1|1|com.example.chat|聊天应用", 1, 111L, "窗口 #1 pkg=com.example.chat", "", 1001L)
        assertEquals(false, shellBefore.copy(pixelDigest = 1001L).changedFrom(shellBefore))
        assertEquals(true, shellBefore.copy(pixelDigest = 2002L).changedFrom(shellBefore))

        // 有内容节点的界面：树不变但画面变了（自绘控件/选中态）也算视觉变化，不能再报「画面也没变化」。
        val richBefore = snapshotFromDump(dumpA, "ui", "", 1L)
        val richAfter = snapshotFromDump(dumpA, "ui", "", 2L)
        val delta = richAfter.deltaFrom(richBefore)
        assertFalse(delta.treeChanged)
        assertTrue(delta.frameChanged)
        assertTrue(delta.anyChanged)
        assertTrue(richAfter.changedFrom(richBefore))
    }

    @Test
    fun loadingHintAndProgressNodesAreUnsettledRegardlessOfTreeSize() {
        val busy = dumpA.copy(
            text = dumpA.text + "\n「處理中」#loading_view(540,1200)\n「取消」[点](300,200)",
        )
        assertTrue(UiTreeStability.isTransientLoadingLine("「處理中」#loading_view(540,1200)"))
        assertTrue(UiTreeStability.hasLoadingIndicator(busy))
        assertTrue(UiTreeStability.looksUnsettled(busy))
        assertFalse(UiTreeStability.isCalm(busy))
        assertTrue(UiTreeStability.isCalm(dumpA))
    }

    @Test
    fun deltaDiffIsOrderAwareAndCollapsesDuplicateRemovedLines() {
        val before = "窗口 #1\n「列表」\n  [点]<View>(1,1)\n  [点]<View>(1,1)\n  「旧标题」"
        val after = "窗口 #1\n「列表」\n  [点]<View>(1,1)\n  [点]<View>(1,1)\n  「新标题」"
        val delta = formatPostActionTreeDelta("vd-1", "com.demo", 1080, 2400, 1, before, after)
        assertTrue(delta != null)
        assertTrue(delta!!.contains("「新标题」"))
        assertTrue(delta.contains("新标题") || delta.contains("1 行"))
        // 两个相同容器行按顺序配对，不应被当成新增而整批重复输出。
        assertEquals(1, Regex("「新标题」").findAll(delta.substringBefore("（另有")).count())
        val same = formatPostActionTreeDelta("vd-1", "com.demo", 1080, 2400, 1, before, before)
        assertNull(same)
    }

    @Test
    fun visionRequiredNoticeTellsSwitchToVisionModel() {
        val notice = formatVisionRequiredNotice("com.example.chat", "vd-6")
        assertTrue(notice.contains("切换到支持视觉"))
        assertTrue(notice.contains("不要 tap/swipe"))
        assertTrue(notice.contains("不要重启"))
        assertTrue(formatShellScreenFallback("com.example.chat", "vd-6", visionModel = false).contains("切换到支持视觉"))
        assertTrue(formatShellTreeWithFrameNotice("com.example.chat", "vd-6", visionModel = false).contains("切换到支持视觉"))
        val noticeNoRestart = formatStuckResetNotice("vd-6", "com.example.chat", 2, treeAttached = true, imageAttached = false, autoRestartNext = false)
        assertTrue(noticeNoRestart.contains("不会自动重启"))
    }
}