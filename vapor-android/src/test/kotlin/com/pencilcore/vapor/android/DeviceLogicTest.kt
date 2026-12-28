// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceLogicTest {
    @Test
    fun shellCommandsAreRestrictedToTheReadOnlyWhitelist() {
        val allowed = listOf("date", "getprop ro.product.model", "df -h", "uptime")
        allowed.forEach { command ->
            assertNull("应允许：$command", DeviceLogic.validateShellCommand(command))
        }

        val blocked = listOf(
            "",
            "rm -rf /sdcard",
            "echo hello",
            "getprop; reboot",
            "getprop | grep model",
            "cat /proc/cpuinfo",
            "getprop \$(reboot)",
            "df /sdcard/../data",
            "getprop \"quoted\"",
        )
        blocked.forEach { command ->
            assertNotNull("应拒绝：$command", DeviceLogic.validateShellCommand(command))
        }
    }

    @Test
    fun webUrlAcceptsOnlyHttpSchemesWithAHost() {
        val expectations = linkedMapOf(
            "https://example.com" to true,
            "http://example.com/path?q=1" to true,
            "javascript:alert(1)" to false,
            "file:///etc/passwd" to false,
            "intent://example.com" to false,
            "https://" to false,
            "not a url" to false,
            "" to false,
        )
        for ((input, expected) in expectations) {
            assertEquals("输入 $input", expected, DeviceLogic.isWebUrl(input))
        }
    }

    @Test
    fun outputHelpersTruncateAndFormatSizes() {
        assertEquals("abc", DeviceLogic.truncate("abc", 5))

        val clipped = DeviceLogic.truncate("abcdefghij", 5)
        assertTrue(clipped.startsWith("abcde"))
        assertTrue(clipped.contains("已截断") && clipped.contains("10"))

        assertEquals("512 B", DeviceLogic.formatBytes(512))
        assertEquals("1.50 KB", DeviceLogic.formatBytes(1536))
        assertTrue(DeviceLogic.formatBytes(5L * 1024 * 1024 * 1024).endsWith("GB"))
    }
}