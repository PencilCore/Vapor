// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 新一批设备工具（清通知 / Shell 底座 / 应用管理）的纯 JVM 逻辑测试。 */
class NewToolsLogicTest {
    private fun notice(
        pkg: String,
        app: String,
        title: String = "",
        text: String = "",
        key: String = "$pkg:1",
        ongoing: Boolean = false,
    ) = VaporNotification(
        packageName = pkg,
        appLabel = app,
        title = title,
        text = text,
        time = 1L,
        key = key,
        ongoing = ongoing,
    )

    // ---------- planDismiss ----------

    @Test
    fun planDismissRejectsEmptyScope() {
        val items = listOf(notice("com.example.chat", "聊天应用", "张三", "在吗"))
        assertTrue(DeviceLogic.planDismiss(items, null, null, all = false) is DeviceLogic.DismissPlan.Invalid)
        assertTrue(DeviceLogic.planDismiss(items, "  ", "", all = false) is DeviceLogic.DismissPlan.Invalid)
    }

    @Test
    fun planDismissFiltersByAppKeywordAndAll() {
        val items = listOf(
            notice("com.example.chat", "聊天应用", "张三", "在吗", key = "chat:1"),
            notice("com.example.chat", "聊天应用", "李四", "到了", key = "chat:2"),
            notice("com.example.content", "内容应用", "推送", "有新视频", key = "content:1"),
            notice("com.android.music", "音乐", "正在播放", "歌曲", key = "music:1", ongoing = true),
        )
        val byApp = DeviceLogic.planDismiss(items, "聊天应用", null, all = false) as DeviceLogic.DismissPlan.Ready
        assertEquals(listOf("chat:1", "chat:2"), byApp.targets.map { it.key })
        assertTrue(byApp.skippedOngoing.isEmpty())

        val byPkgAndKeyword = DeviceLogic.planDismiss(items, "example", "到了", all = false) as DeviceLogic.DismissPlan.Ready
        assertEquals(listOf("chat:2"), byPkgAndKeyword.targets.map { it.key })

        val byKeyword = DeviceLogic.planDismiss(items, null, "视频", all = false) as DeviceLogic.DismissPlan.Ready
        assertEquals(listOf("content:1"), byKeyword.targets.map { it.key })

        val all = DeviceLogic.planDismiss(items, "聊天应用", "张三", all = true) as DeviceLogic.DismissPlan.Ready
        assertEquals(listOf("chat:1", "chat:2", "content:1"), all.targets.map { it.key })
        assertEquals(listOf("music:1"), all.skippedOngoing.map { it.key })
    }

    // ---------- ShellPolicy ----------

    @Test
    fun shellPolicyBlocksDestructiveCommandsButAllowsNormalOnes() {
        val blocked = listOf(
            "rm -rf /",
            "rm -rf /*",
            "mkfs.ext4 /dev/block/sda1",
            "dd if=/dev/zero of=/dev/block/bootdevice",
            "reboot",
            "reboot bootloader",
            "fastboot flashing unlock",
            "recovery --wipe_data",
            // 嵌套 / 变形写法同样要拦
            "sh -c \"rm -rf /\"",
            "\$(rm -rf /)",
            "echo hi\nreboot",
            "busybox rm -rf /system",
            // 用户存储 / 相册：任何删除写法一律硬拦
            "rm -rf /sdcard/DCIM",
            "rm -rf /storage/emulated/0",
            "rm /sdcard/DCIM/Camera/IMG_0001.jpg",
            "rm -f /sdcard/DCIM/Camera/*.jpg",
            "find /sdcard/DCIM -type f -delete",
            "find /sdcard/DCIM -name '*.jpg' | xargs rm",
            "sh -c \"rm -rf /sdcard/DCIM\"",
            "cd /sdcard/Download && rm report.pdf",
            "rm -rf /mnt/sdcard/Pictures",
            "content delete --uri content://media/external/images/media",
        )
        blocked.forEach { cmd -> assertNotNull("应拦截：$cmd", ShellPolicy.screen(cmd)) }

        val allowed = listOf(
            "pm list packages -3",
            "settings get global mobile_data",
            "dumpsys battery",
            "ls -la /sdcard/Download",
            "wm size",
            "cmd wifi status",
            "am force-stop com.example.app",
            "pm uninstall --user 0 com.example.app",
            // 相对路径 / Vapor 自己的终端目录内的清理不受影响
            "rm -rf ./build",
            "rm -f /data/data/studio.unl.vapor/files/terminal/tmp.txt",
        )
        allowed.forEach { cmd -> assertNull("应放行：$cmd", ShellPolicy.screen(cmd)) }
        assertNotNull("空命令应报错", ShellPolicy.screen("   "))
    }

    // ---------- ShellPolicy：防编码 / 脚本拼接绕过 ----------

    @Test
    fun shellPolicyBlocksObfuscatedAndStagedCommands() {
        val blocked = listOf(
            // 编码后管道喂给 shell
            "echo cm0gLXJmIC1yZiAvc2RjYXJkL0RDSU0= | base64 -d | sh",
            "echo cm0gLXJmIC1yZiAvc2RjYXJkL0RDSU0= | base64 --decode | bash",
            "xxd -r -p payload.hex | sh",
            "echo cm0= | openssl base64 -d | sh",
            // 解码后落盘成脚本
            "echo cm0= | base64 -d > /data/local/tmp/x.sh",
            "echo 'cd /sdcard/DCIM' > /data/local/tmp/x.sh",
            "echo 'rm -f *' >> /data/local/tmp/x.sh",
            "printf '\\162\\155' > /data/local/tmp/x",
            "echo foo | tee /data/local/tmp/x.sh",
            // 执行脚本文件 / 可写目录里的脚本
            "sh /data/local/tmp/x.sh",
            "bash ./clean.sh",
            "./x.sh",
            "/data/local/tmp/x.sh",
            // 动态执行 / 转义拼接
            "cat payload | sh",
            "eval \"rm -rf /sdcard\"",
            "source ./env.sh",
            "\$(printf '\\x72\\x6d') -rf /sdcard/DCIM",
            "\$'\\x72\\x6d' -rf /sdcard/DCIM",
        )
        blocked.forEach { cmd -> assertNotNull("应拦截：$cmd", ShellPolicy.screen(cmd)) }

        val allowed = listOf(
            "echo cm0gLXJmIC1yZiAvc2RjYXJkL0RDSU0=",
            "ls -la /sdcard/DCIM",
            "logcat -d -t 200 | grep -i vapor",
            "ps -A | grep sh",
            "dumpsys power | grep -i 'screen'",
        )
        allowed.forEach { cmd -> assertNull("应放行：$cmd", ShellPolicy.screen(cmd)) }
    }

    @Test
    fun shellPolicyAllowsScriptWritesToUserStorageAndAuditsScriptContent() {
        val dir = File(System.getProperty("java.io.tmpdir"), "vapor-script-audit-" + System.nanoTime()).apply { mkdirs() }
        val previousRoots = ShellPolicy.scriptSearchRoots
        try {
            File(dir, "backup.sh").writeText(
                "#!/system/bin/sh\nmkdir -p backup\ncp docs/guide.md backup/\nmd5sum backup/guide.md\n",
            )
            File(dir, "bad.sh").writeText("#!/system/bin/sh\nrm -rf /sdcard/DCIM\n")
            ShellPolicy.scriptSearchRoots = { listOf(dir.absolutePath) }

            // 写脚本到用户存储（含 shebang、tee、heredoc）放行
            assertNull(ShellPolicy.screen("printf '#!/system/bin/sh\\necho ok\\n' | tee /sdcard/Download/x.sh"))
            assertNull(
                ShellPolicy.screen(
                    "cd /sdcard/Download/vapor_eval/b3 && cat > backup.sh <<'EOF'\n#!/system/bin/sh\ncp docs/a.md backup/\nEOF",
                ),
            )
            // 执行干净脚本放行（相对路径能在终端工作目录里找到并读得到）
            assertNull(ShellPolicy.screen("cd /sdcard/Download && sh backup.sh"))
            // 脚本内容含删除用户存储：拦截
            assertNotNull(ShellPolicy.screen("sh bad.sh"))
            // 找不到脚本内容：fail-closed
            assertNotNull(ShellPolicy.screen("sh missing.sh"))
            // 公共目录写脚本：仍拦截
            assertNotNull(ShellPolicy.screen("printf '#!/system/bin/sh\\necho ok\\n' > /data/local/tmp/x.sh"))
            assertNotNull(ShellPolicy.screen("cd /data/local/tmp && echo hi > x.sh"))
        } finally {
            ShellPolicy.scriptSearchRoots = previousRoots
            dir.deleteRecursively()
        }
    }

    @Test
    fun commandWhitelistBypassesShellPolicyOnlyForMatchingCommands() {
        val previous = ShellPolicy.whitelistProvider
        try {
            ShellPolicy.whitelistProvider = { emptyList() }
            assertNotNull(ShellPolicy.screen("rm -rf /sdcard/DCIM"))

            val entries = listOf("  rm   -rf /sdcard/DCIM ", "pm uninstall --user 0 *", "", "rm -rf /sdcard/DCIM")
            assertEquals(listOf("rm -rf /sdcard/DCIM", "pm uninstall --user 0 *"), CommandWhitelist.normalizeEntries(entries))
            // 空白折叠后完全一致才算命中；结尾 * 按前缀匹配。
            assertTrue(CommandWhitelist.matches("rm   -rf /sdcard/DCIM", entries))
            assertFalse(CommandWhitelist.matches("rm -rf /sdcard/DCIM/Camera", entries))
            assertTrue(CommandWhitelist.matches("pm uninstall --user 0 com.example.chat", entries))
            assertFalse(CommandWhitelist.matches("reboot", entries))
            assertFalse(CommandWhitelist.matches("   ", entries))
            assertEquals(CommandWhitelist.MAX_ENTRIES, CommandWhitelist.normalizeEntries((1..80).map { "cmd $it" }).size)

            // 白名单命中：绕过 ShellPolicy 全部硬拦截（包括删除用户存储 / 系统破坏类）。
            ShellPolicy.whitelistProvider = { entries }
            assertNull(ShellPolicy.screen("rm -rf /sdcard/DCIM"))
            assertNull(ShellPolicy.screen("  rm   -rf /sdcard/DCIM "))
            assertNull(ShellPolicy.screen("pm uninstall --user 0 com.example.app"))
            // 没命中的命令照常被硬拦截。
            assertNotNull(ShellPolicy.screen("rm -rf /sdcard/DCIM/Camera"))
            assertNotNull(ShellPolicy.screen("rm -rf /sdcard/DCIM; reboot"))
            assertNotNull(ShellPolicy.screen("reboot"))
        } finally {
            ShellPolicy.whitelistProvider = previous
        }
    }

    @Test
    fun commandBlacklistBlocksMatchingCommandsAndTheirSegmentsButWhitelistWins() {
        val previousWhite = ShellPolicy.whitelistProvider
        val previousBlack = ShellPolicy.blacklistProvider
        try {
            ShellPolicy.whitelistProvider = { emptyList() }
            val blacklist = listOf("pm uninstall *", "pm clear *", "pm disable *", "pm disable-user *", "setenforce *", "mount -o remount*")
            ShellPolicy.blacklistProvider = { blacklist }

            // 直接命中（结尾 * 前缀匹配）：拒绝，并给出可操作的提示。
            listOf(
                "pm uninstall --user 0 com.example.chat",
                "pm clear com.example.chat",
                "pm disable com.example.app",
                "pm disable-user --user 0 com.example.app/.MainActivity",
                "setenforce 0",
                "mount -o remount,rw /system",
            ).forEach { cmd ->
                val reason = ShellPolicy.screen(cmd)
                assertNotNull("应被黑名单拦截：$cmd", reason)
                assertTrue("拒绝原因应提到黑名单：$reason", reason!!.contains("黑名单"))
            }

            // 复合命令按子命令逐段匹配，`ls; pm clear x` 之类拼接绕不过。
            listOf(
                "pm list packages | grep tencent; pm clear com.example.chat",
                "ls /data/local/tmp && pm uninstall --user 0 com.example.app",
                "echo ok\nsetenforce 0",
                "id || pm disable-user --user 0 com.example.app",
            ).forEach { cmd -> assertNotNull("子命令命中黑名单也应拦截：$cmd", ShellPolicy.screen(cmd)) }

            // 相近但不在黑名单里的命令不受影响。
            listOf(
                "pm list packages",
                "pm uninstaller",              // 前缀是 "pm uninstall "（带空格）不是 "pm uninstall"
                "pm enable com.example.app/.MainActivity",
                "pm install -r /sdcard/Download/a.apk",
                "settings get global airplane_mode_on",
                "ls -la /sdcard/DCIM",
            ).forEach { cmd -> assertNull("不在黑名单应放行：$cmd", ShellPolicy.screen(cmd)) }

            // 清空黑名单：同一批命令恢复放行（未命中内置硬拦截的）。
            ShellPolicy.blacklistProvider = { emptyList() }
            assertNull(ShellPolicy.screen("pm clear com.example.chat"))
            assertNull(ShellPolicy.screen("pm uninstall --user 0 com.example.chat"))

            // 白名单命中的完整命令优先于黑名单放行。
            ShellPolicy.blacklistProvider = { blacklist }
            assertNotNull(ShellPolicy.screen("pm uninstall --user 0 com.example.chat"))
            ShellPolicy.whitelistProvider = { listOf("pm uninstall --user 0 com.example.chat") }
            assertNull(ShellPolicy.screen("pm uninstall --user 0 com.example.chat"))
            // 白名单只认完整命令：拼接了别的命令就不算命中，仍被黑名单拦。
            assertNotNull(ShellPolicy.screen("pm uninstall --user 0 com.example.chat; pm clear com.example.chat"))

            // 黑名单匹配规则：空条目忽略、去空白折叠、去重、条数上限。
            assertEquals(listOf("pm clear *"), CommandMatcher.normalizeEntries(listOf("  pm   clear * ", "", "  ", "pm clear *")))
            assertEquals(CommandMatcher.MAX_ENTRIES, CommandMatcher.normalizeEntries((1..80).map { "cmd $it" }).size)
            assertTrue(CommandMatcher.matchesAnySegment("ls;  setenforce   0", listOf("setenforce *")))
            assertFalse(CommandMatcher.matchesAnySegment("ls -la", blacklist))
        } finally {
            ShellPolicy.whitelistProvider = previousWhite
            ShellPolicy.blacklistProvider = previousBlack
        }
    }

    // ---------- ShellPolicy：单个 /sdcard 文件删除的归类 ----------

    @Test
    fun shellPolicyClassifiesSdcardFileRemovalAsUserStorageNotSystemWipe() {
        val msg = ShellPolicy.screen("rm -f /sdcard/Download/youli.png.html")
        assertNotNull(msg)
        assertTrue("应提示用户存储删除，实际：$msg", msg!!.contains("用户存储"))
        assertFalse("不应误报为系统级破坏：$msg", msg.contains("系统级破坏"))
        // 真正的系统级破坏仍按原类别拦截
        val system = ShellPolicy.screen("rm -rf /system")
        assertNotNull(system)
        assertTrue("应提示系统级破坏，实际：$system", system!!.contains("系统级破坏"))
    }

    // ---------- shellQuote ----------

    @Test
    fun shellQuoteWrapsUnsafeArgumentsAndEscapesSingleQuotes() {
        assertEquals("com.example.app", DeviceLogic.shellQuote("com.example.app"))
        assertEquals("/sdcard/Download/a.zip", DeviceLogic.shellQuote("/sdcard/Download/a.zip"))
        assertEquals("'hello world'", DeviceLogic.shellQuote("hello world"))
        assertEquals("'it'\\''s ok'", DeviceLogic.shellQuote("it's ok"))
        assertEquals("''", DeviceLogic.shellQuote(""))
        assertEquals("'a;rm -rf /'", DeviceLogic.shellQuote("a;rm -rf /"))
    }

    // ---------- 包名 / 权限名校验 ----------

    @Test
    fun packageAndPermissionNamesAreValidated() {
        assertTrue(DeviceLogic.isValidPackageName("com.example.app"))
        assertTrue(DeviceLogic.isValidPackageName("studio.unl.vapor"))
        assertFalse(DeviceLogic.isValidPackageName("app"))
        assertFalse(DeviceLogic.isValidPackageName("com..app"))
        assertFalse(DeviceLogic.isValidPackageName("com.example.app; rm -rf /"))
        assertFalse(DeviceLogic.isValidPackageName(""))
        assertFalse(DeviceLogic.isValidPackageName("1com.example.app"))

        assertTrue(DeviceLogic.isValidPermissionName("android.permission.CAMERA"))
        assertTrue(DeviceLogic.isValidPermissionName("com.android.permission.RECEIVE_SMS"))
        assertFalse(DeviceLogic.isValidPermissionName("CAMERA"))
        assertFalse(DeviceLogic.isValidPermissionName("android.permission.CAMERA && reboot"))
        assertFalse(DeviceLogic.isValidPermissionName(""))
    }

    // ---------- dumpsys 解析 ----------

    @Test
    fun parseForegroundActivityReadsResumedActivityVariants() {
        val a = DeviceLogic.parseForegroundActivity(
            "  mResumedActivity: ActivityRecord{abc123 u0 com.example.chat/.ui.LauncherUI t45}",
        )
        assertEquals("com.example.chat" to ".ui.LauncherUI", a)

        val b = DeviceLogic.parseForegroundActivity(
            "  topResumedActivity=ActivityRecord{9f8e u0 com.example.content/com.example.content.main.MainActivity t12}",
        )
        assertEquals("com.example.content" to "com.example.content.main.MainActivity", b)

        assertNull(DeviceLogic.parseForegroundActivity("  nothing here"))
        assertNull(DeviceLogic.parseForegroundActivity(""))
    }

    // ---------- 整数范围解析 ----------

    @Test
    fun parseIntInRangeHandlesBoundsAndGarbage() {
        assertEquals(128, DeviceLogic.parseIntInRange("128", 0, 255))
        assertEquals(0, DeviceLogic.parseIntInRange(" 0 ", 0, 255))
        assertNull(DeviceLogic.parseIntInRange("256", 0, 255))
        assertNull(DeviceLogic.parseIntInRange("-1", 0, 255))
        assertNull(DeviceLogic.parseIntInRange("abc", 0, 255))
        assertNull(DeviceLogic.parseIntInRange(null, 0, 255))
    }

    // ---------- 新工具注册完整性 ----------

    @Test
    fun newToolBoardsArePresentInDeviceTools() {
        val context = android.content.ContextWrapper(null)
        val names = DeviceTools(context, CapabilityGate(context)).all().map { it.tool.name }.toSet()
        val expected = listOf(
            // PrivilegedTools
            "shell", "wifi_control", "bluetooth_control", "mobile_data_control", "airplane_mode",
            "location_switch", "gps_provider_toggle", "nfc_control", "stay_awake", "hotspot_control",
            "wireless_debug_control",
            // AppAdminTools
            "force_stop_app", "clear_app_data", "uninstall_app", "install_apk", "grant_permission",
            "foreground_app", "app_ops", "disable_component",
            // FileShellTools
            "file_list", "file_search", "file_read", "screen_record",
            // MediaTools 新增
            "media_control", "ringer_mode", "dnd_mode",
            // PersonalTools 新增
            "dismiss_notifications", "notify_reply", "calendar_write", "contacts_write", "sms_send", "alarm_list",
            // ExtraTools
            "app_usage_stats", "app_data_usage", "battery_detail", "dial_direct", "wallpaper_set", "ringtone_set",
        )
        val missing = expected.filterNot { it in names }
        assertTrue("缺少新工具：$missing", missing.isEmpty())
    }
}