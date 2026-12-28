// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals; import org.junit.Assert.assertNull; import org.junit.Test

class AndroidToolsLogicTest {
    @Test fun rootSnapshotSanitizesAndParsesState() {
        assertEquals(RootState.GRANTED, parseRootState("GRANTED")); assertEquals(RootState.UNKNOWN, parseRootState(null)); assertEquals(RootState.UNKNOWN, parseRootState("SOMETHING_BROKEN"))
        val granted = sanitizeRootSnapshot(RootSnapshot(RootState.GRANTED, "/system/bin/su", 123L))
        assertEquals("/system/bin/su", granted.suPath); assertEquals(123L, granted.checkedAt)
        val denied = sanitizeRootSnapshot(RootSnapshot(RootState.DENIED, "/system/bin/su", -5L))
        assertNull(denied.suPath); assertEquals(0L, denied.checkedAt)
        assertNull(sanitizeRootSnapshot(RootSnapshot(RootState.GRANTED, "  ", 10L)).suPath)
    }

    @Test fun durationAndSpeedFormatting() {
        assertEquals("45 秒", DeviceLogic.formatDuration(45)); assertEquals("2 分", DeviceLogic.formatDuration(120))
        assertEquals("1 小时 1 分", DeviceLogic.formatDuration(3660)); assertEquals("1 天 0 小时 0 分", DeviceLogic.formatDuration(86_400))
        assertEquals("0 秒", DeviceLogic.formatDuration(-10)); assertEquals("0 B/s", DeviceLogic.formatSpeed(-1.0)); assertEquals("1.50 KB/s", DeviceLogic.formatSpeed(1536.0))
    }

    @Test fun textHelpersStripAnsiAndParseKeyValues() {
        assertEquals("hello world", DeviceLogic.stripAnsi("\u001B[31mhello\u001B[0m world"))
        assertEquals(listOf("电量" to "88%", "状态" to "充电中"), DeviceLogic.parseKeyValues("电量=88%\n状态=充电中\n没有分隔符"))
        assertEquals(listOf("键" to "值：带冒号"), DeviceLogic.parseKeyValues("键：值：带冒号", separator = '：'))
        assertEquals(23 to 5, DeviceLogic.parseHourMinute("23:05")); assertEquals(7 to 30, DeviceLogic.parseHourMinute("7：30"))
        assertNull(DeviceLogic.parseHourMinute("25:00")); assertNull(DeviceLogic.parseHourMinute("abc"))
        assertEquals("#FF8800", DeviceLogic.colorToHex(0xFF_FF8800.toInt()))
    }

    @Test fun accessibilityServiceListMergesWithoutDroppingOthers() {
        val vapor = "studio.unl.vapor/com.pencilcore.vapor.android.VaporAccessibilityService"
        val other = "com.example/.OtherService"
        assertEquals(vapor, mergeAccessibilityService(null, vapor))
        assertEquals(vapor, mergeAccessibilityService("null", vapor))
        assertEquals("$other:$vapor", mergeAccessibilityService(other, vapor))
        assertEquals("$other:$vapor", mergeAccessibilityService("$other:$vapor", vapor))
        assertEquals("$other:$vapor", mergeAccessibilityService("com.example/.OtherService", vapor))
        assertEquals(vapor, mergeAccessibilityService("", vapor))
        assertEquals(listOf("a/b", "c/d"), accessibilityServiceEntries("a/b:null::c/d "))
    }

    @Test fun accessibilityRestartHelpersPreserveOtherServicesAndQuoteShell() {
        val vapor = "studio.unl.vapor/com.pencilcore.vapor.android.VaporAccessibilityService"
        val other = "com.example/.OtherService"
        assertEquals("", removeAccessibilityService(null, vapor))
        assertEquals(other, removeAccessibilityService("$other:$vapor", vapor))
        assertEquals(vapor, removeAccessibilityService("$other:$vapor:$other", other))
        assertEquals("'$vapor'", shellSingleQuote(vapor))
        assertEquals("'a'\\''b'", shellSingleQuote("a'b"))
    }

    @Test fun accessibilityEnabledSettingsMatchesComponentVariantsAndMasterSwitch() {
        val pkg = "studio.unl.vapor"
        val cls = "com.pencilcore.vapor.android.VaporAccessibilityService"
        val full = "$pkg/$cls"
        val short = "$pkg/.VaporAccessibilityService"
        val other = "com.example/.OtherService"
        assertEquals(true, accessibilityServiceEntryMatches(full, pkg, cls))
        assertEquals(true, accessibilityServiceEntryMatches(short, pkg, cls))
        assertEquals(true, accessibilityServiceEntryMatches(" $short ", pkg, cls))
        assertEquals(false, accessibilityServiceEntryMatches("$pkg/com.pencilcore.vapor.android.Other", pkg, cls))
        assertEquals(false, accessibilityServiceEntryMatches("com.example/$cls", pkg, cls))
        assertEquals(false, accessibilityServiceEntryMatches(null, pkg, cls))
        assertEquals(false, accessibilityServiceEntryMatches("bad-entry", pkg, cls))
        assertEquals(true, accessibilityEnabledInSettings("$other:$full", true, pkg, cls))
        assertEquals(false, accessibilityEnabledInSettings("$other:$full", false, pkg, cls))
        assertEquals(false, accessibilityEnabledInSettings(other, true, pkg, cls))
        assertEquals(false, accessibilityEnabledInSettings("null", true, pkg, cls))
        assertEquals(false, accessibilityEnabledInSettings(null, true, pkg, cls))
    }

    @Test fun rankAppsPutsExactNameBeforePackageSubstringMatches() {
        val apps = listOf(
            "com.example.video.player" to "示例视频",
            "com.example.chat.client" to "青鸟",
            "com.example.chat" to "星图",
            "com.example.chat.music" to "青鸟音乐",
        )
        // 「chat」：应用名精确的「星图」排第一，而不是包名里含 chat 的其他应用
        assertEquals(
            listOf("com.example.chat", "com.example.chat.client", "com.example.chat.music"),
            DeviceLogic.rankApps(apps, "chat").map { it.first },
        )
        // 大小写与首尾空白不敏感；包名完全一致排最前
        assertEquals("com.example.chat.client", DeviceLogic.rankApps(apps, " COM.EXAMPLE.CHAT.CLIENT ").first().first)
        assertEquals("com.example.chat", DeviceLogic.rankApps(apps, "星图").first().first)
        assertEquals("com.example.chat.music", DeviceLogic.rankApps(apps, "青鸟音乐").first().first)
        // 空关键词不返回全量（list_apps 只做关键词搜索），无命中返回空
        assertEquals(emptyList<Pair<String, String>>(), DeviceLogic.rankApps(apps, "  "))
        assertEquals(emptyList<Pair<String, String>>(), DeviceLogic.rankApps(apps, "没有这个应用"))
    }

    @Test fun rankAppsMatchesPinyinFullAndInitials() {
        val apps = listOf(
            "com.example.video" to "星河视频",
            "com.example.chat" to "青鸟聊天",
            "com.example.music" to "青鸟音乐",
        )
        val extra = mapOf(
            "com.example.video" to AppSearch.pinyinTerms("星河视频") { "xīng hé shì pín" },
            "com.example.chat" to AppSearch.pinyinTerms("青鸟聊天") { "qīng niǎo liáo tiān" },
            "com.example.music" to AppSearch.pinyinTerms("青鸟音乐") { "qīng niǎo yīn yuè" },
        )
        assertEquals(listOf("星河视频"), DeviceLogic.rankApps(apps, "xingheshipin", extra).map { it.second })
        assertEquals(listOf("星河视频"), DeviceLogic.rankApps(apps, "xhsp", extra).map { it.second })
        assertEquals(listOf("青鸟聊天"), DeviceLogic.rankApps(apps, "qingniaoliaotian", extra).map { it.second })
        assertEquals(listOf("青鸟聊天"), DeviceLogic.rankApps(apps, "qnlt", extra).map { it.second })
        assertEquals(listOf("青鸟音乐"), DeviceLogic.rankApps(apps, "qnyy", extra).map { it.second })
        // 归一化：空格、连字符、音调不影响匹配
        assertEquals(listOf("星河视频"), DeviceLogic.rankApps(apps, " xīng-hé-shì-pín ", extra).map { it.second })
        // 拼音词与字面词去重：青鸟音乐只有 full + initials 两个词
        assertEquals(listOf("qingniaoyinyue", "qnly"), extra["com.example.music"])
    }

    @Test fun traditionalLabelMatchesSimplifiedQueryAndViceVersa() {
        val apps = listOf(
            "com.example.notes" to "雲端筆記",
            "com.example.notes.pro" to "云端笔记专业版",
        )
        val extra = mapOf(
            "com.example.notes" to (
                AppSearch.scriptVariants("雲端筆記", { "云端笔记" }, { "雲端筆記" }) +
                    AppSearch.pinyinTerms("雲端筆記") { "yún duān bǐ jì" }
                ),
            "com.example.notes.pro" to (
                AppSearch.scriptVariants("云端笔记专业版", { "云端笔记专业版" }, { "雲端筆記專業版" }) +
                    AppSearch.pinyinTerms("云端笔记专业版") { "yún duān bǐ jì zhuān yè bǎn" }
                ),
        )
        assertEquals(listOf("com.example.notes", "com.example.notes.pro"), DeviceLogic.rankApps(apps, "云端笔记", extra).map { it.first })
        assertEquals("com.example.notes", DeviceLogic.rankApps(apps, "雲端筆記", extra).first().first)
    }

    @Test fun scriptVariantsAddSimplifiedAndTraditionalForms() {
        assertEquals(listOf("雲端筆記", "云端笔记"), AppSearch.scriptVariants("雲端筆記", { "云端笔记" }, { null }))
        assertEquals(listOf("云端笔记", "雲端筆記"), AppSearch.scriptVariants("云端笔记", { null }, { "雲端筆記" }))
        assertEquals(listOf("云端笔记"), AppSearch.scriptVariants("云端笔记", { "云端笔记" }, { "云端笔记" }))
        assertEquals(listOf("exampleapp"), AppSearch.scriptVariants("exampleapp", { error("纯英文不应调用转写") }, { error("纯英文不应调用转写") }))
    }

    @Test fun pinyinTermsSplitsSyllablesAndKeepsAsciiRuns() {
        assertEquals(listOf("xingheshipin", "xhsp"), AppSearch.pinyinTerms("星河视频") { "xīng hé shì pín" })
        assertEquals(listOf("qingniaoyinyue", "qnly"), AppSearch.pinyinTerms("青鸟音乐") { "qīng niǎo yīn yuè" })
        assertEquals(listOf("xingtu", "xt"), AppSearch.pinyinTerms("星图") { "xīng tú" })
        assertEquals(emptyList<String>(), AppSearch.pinyinTerms("ExampleApp") { error("纯英文不应调用转写") })
        assertEquals(emptyList<String>(), AppSearch.pinyinTerms("星图") { null })
    }

    @Test fun timerDurationParsingHandlesUnitsAndRejectsInvalidInput() {
        assertEquals(600L, DeviceLogic.parseTimerSeconds("10m", null, null))
        assertEquals(600L, DeviceLogic.parseTimerSeconds("10分钟", null, null))
        assertEquals(600L, DeviceLogic.parseTimerSeconds("十分钟", null, null))
        assertEquals(600L, DeviceLogic.parseTimerSeconds("10 mins", null, null))
        assertEquals(600L, DeviceLogic.parseTimerSeconds(null, 10.0, null))
        assertEquals(5400L, DeviceLogic.parseTimerSeconds("1h30m", null, null))
        assertEquals(5400L, DeviceLogic.parseTimerSeconds("1小时30分", null, null))
        assertEquals(5400L, DeviceLogic.parseTimerSeconds("1 小时 30 分钟", null, null))
        assertEquals(1800L, DeviceLogic.parseTimerSeconds("半小时", null, null))
        assertEquals(1800L, DeviceLogic.parseTimerSeconds("半个小时", null, null))
        assertEquals(90L, DeviceLogic.parseTimerSeconds("1:30", null, null))
        assertEquals(3600L, DeviceLogic.parseTimerSeconds("1:00:00", null, null))
        assertEquals(45L, DeviceLogic.parseTimerSeconds("45", null, null))
        assertEquals(75L, DeviceLogic.parseTimerSeconds(null, 1.0, 15.0))
        assertEquals(DeviceLogic.MAX_TIMER_SECONDS, DeviceLogic.parseTimerSeconds("99:59:59", null, null))

        assertNull(DeviceLogic.parseTimerSeconds(null, null, null))
        assertNull(DeviceLogic.parseTimerSeconds("abc", null, null))
        assertNull(DeviceLogic.parseTimerSeconds("0s", null, null))
        assertNull(DeviceLogic.parseTimerSeconds("-5m", null, null))
        assertNull(DeviceLogic.parseTimerSeconds("10x", null, null))
        assertNull(DeviceLogic.parseTimerSeconds("100h", null, null))
        assertNull(DeviceLogic.parseTimerSeconds("1:99", null, null))
        assertNull(DeviceLogic.parseTimerSeconds(null, -1.0, null))
        assertNull(DeviceLogic.parseTimerSeconds(null, null, -1.0))
    }
}