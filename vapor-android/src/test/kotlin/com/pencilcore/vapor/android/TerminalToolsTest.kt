// SPDX-License-Identifier: GPL-3.0-only
package com.pencilcore.vapor.android

import com.pencilcore.vapor.core.AgentToolResult
import com.pencilcore.vapor.core.ConversationScope
import com.pencilcore.vapor.core.TextContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalToolsTest {

    private data class ExecCall(
        val command: String,
        val sessionId: String?,
        val cwd: String?,
        val timeoutMs: Long,
        val mergeStderr: Boolean,
    )

    private class RecordingDriver(override var available: Boolean = true) : TerminalDriver {
        val execCalls = mutableListOf<ExecCall>()
        val openCalls = mutableListOf<String?>()
        val closeCalls = mutableListOf<String>()
        var execOutcome: () -> TerminalExecOutcome = { TerminalExecOutcome(status = "exited", exitCode = 0) }
        var openOutcome: () -> TerminalExecOutcome = {
            TerminalExecOutcome(status = "exited", exitCode = 0, sessionId = "term_abc12345", cwd = "/data/terminal")
        }
        var closeResult: (String) -> Boolean = { true }
        var listResult: () -> List<TerminalSessionInfo> = { emptyList() }

        override suspend fun exec(
            command: String,
            sessionId: String?,
            cwd: String?,
            timeoutMs: Long,
            mergeStderr: Boolean,
        ): TerminalExecOutcome {
            execCalls += ExecCall(command, sessionId, cwd, timeoutMs, mergeStderr)
            return execOutcome()
        }

        override suspend fun openSession(cwd: String?): TerminalExecOutcome {
            openCalls += cwd
            return openOutcome()
        }

        override suspend fun closeSession(sessionId: String): Boolean {
            closeCalls += sessionId
            return closeResult(sessionId)
        }

        override suspend fun listSessions(): List<TerminalSessionInfo> = listResult()
    }

    private fun textOf(result: AgentToolResult<Any?>): String =
        (result.content.single() as TextContent).text

    private fun call(driver: TerminalDriver?, params: JsonElement?): AgentToolResult<Any?> = runBlocking {
        handleTerminalToolCall(resolve = { driver }, params = params)
    }

    @Test
    fun execIsDefaultActionAndClampsTimeout() {
        val driver = RecordingDriver()
        val result = call(driver, buildJsonObject { put("command", " echo hi ") })
        assertFalse(result.isError)
        assertEquals(1, driver.execCalls.size)
        with(driver.execCalls.single()) {
            assertEquals("echo hi", command)
            assertNull(sessionId)
            assertNull(cwd)
            assertEquals(30_000L, timeoutMs)
            assertEquals(false, mergeStderr)
        }
        val text = textOf(result)
        assertTrue(text.startsWith("env: android\nstatus: exited\nexit_code: 0\n"))
        assertTrue(text.contains("stdout:\n(空)"))
    }

    @Test
    fun execClampsTimeoutAndPassesSessionAndMergeFlag() {
        val driver = RecordingDriver()
        call(
            driver,
            buildJsonObject {
                put("action", " EXEC ")
                put("command", "sleep 5")
                put("session_id", " term_1 ")
                put("cwd", "/ignored")
                put("timeout_ms", 500)
                put("merge_stderr", true)
            },
        )
        call(driver, buildJsonObject { put("command", "pwd"); put("timeout_ms", 999_999) })
        assertEquals(2, driver.execCalls.size)
        with(driver.execCalls[0]) {
            assertEquals("sleep 5", command)
            assertEquals("term_1", sessionId)
            assertEquals("/ignored", cwd)
            assertEquals(1_000L, timeoutMs)
            assertEquals(true, mergeStderr)
        }
        assertEquals(180_000L, driver.execCalls[1].timeoutMs)
        assertNull(driver.execCalls[1].sessionId)
    }

    @Test
    fun execRejectsBlankCommandWithoutCallingDriver() {
        val driver = RecordingDriver()
        val result = call(driver, buildJsonObject { put("action", "exec"); put("command", "   ") })
        assertTrue(result.isError)
        assertEquals("command 不能为空", textOf(result))
        assertTrue(driver.execCalls.isEmpty())
    }

    @Test
    fun unavailableDriverReportsNotReady() {
        val result = call(null, buildJsonObject { put("command", "id") })
        assertTrue(result.isError)
        assertEquals("内置终端尚未就绪", textOf(result))
    }

    @Test
    fun outcomeFormattingIncludesEverySectionThatHasData() {
        val driver = RecordingDriver()
        driver.execOutcome = {
            TerminalExecOutcome(
                status = "exited",
                exitCode = 3,
                cwd = "/data/terminal/proj",
                sessionId = "term_abc12345",
                stdout = "line1\nline2",
                stderr = "boom\n",
                truncated = true,
                message = "退出码非零",
            )
        }
        val text = textOf(call(driver, buildJsonObject { put("command", "false") }))
        assertEquals(
            "env: android\n" +
                "status: exited\n" +
                "exit_code: 3\n" +
                "session_id: term_abc12345\n" +
                "cwd: /data/terminal/proj\n" +
                "output_truncated: true\n" +
                "stdout:\nline1\nline2\n" +
                "stderr:\nboom\n\n" +
                "note: 退出码非零",
            text,
        )
    }

    @Test
    fun linuxEnvRoutesToLinuxDriverAndMarksResult() = runBlocking {
        val android = RecordingDriver()
        val linux = RecordingDriver()
        linux.execOutcome = {
            TerminalExecOutcome(status = "exited", exitCode = 0, cwd = "/root/workspace", stdout = "uid=0(root)", env = "linux")
        }
        val result = handleTerminalToolCall(
            resolve = { android },
            params = buildJsonObject { put("env", " Linux "); put("command", "id") },
            resolveLinux = { linux },
        )
        assertFalse(result.isError)
        assertEquals(1, linux.execCalls.size)
        assertTrue("env=linux 不能落到 Android 终端", android.execCalls.isEmpty())
        val text = textOf(result)
        assertTrue(text.startsWith("env: linux\nstatus: exited\nexit_code: 0\n"))
        assertTrue(text.contains("cwd: /root/workspace"))
    }

    @Test
    fun linuxEnvWithoutDriverReportsSandboxNotReady() = runBlocking {
        val android = RecordingDriver()
        val result = handleTerminalToolCall(
            resolve = { android },
            params = buildJsonObject { put("env", "linux"); put("command", "id") },
            resolveLinux = { null },
        )
        assertTrue(result.isError)
        assertTrue(textOf(result).contains("Linux 沙盒尚未就绪"))
        assertTrue(android.execCalls.isEmpty())
    }

    @Test
    fun unknownEnvIsRejected() {
        val result = call(RecordingDriver(), buildJsonObject { put("env", "windows"); put("command", "id") })
        assertTrue(result.isError)
        assertEquals("env 仅支持 android / linux：windows", textOf(result))
    }

    @Test
    fun linuxCloseAndListIncludeEnvHeader() = runBlocking {
        val linux = RecordingDriver()
        val closed = handleTerminalToolCall(
            resolve = { null },
            params = buildJsonObject { put("env", "linux"); put("action", "close"); put("session_id", "linux_1") },
            resolveLinux = { linux },
        )
        assertFalse(closed.isError)
        assertEquals("env: linux\nstatus: closed\nsession_id: linux_1", textOf(closed))

        linux.listResult = { listOf(TerminalSessionInfo(id = "linux_a", cwd = "/root/workspace", createdAt = 1L, lastActiveAt = 2L)) }
        val listed = handleTerminalToolCall(
            resolve = { null },
            params = buildJsonObject { put("env", "linux"); put("action", "list") },
            resolveLinux = { linux },
        )
        assertTrue(textOf(listed).startsWith("env: linux\nsessions: 1"))
    }

    @Test
    fun openPassesTrimmedCwdAndReturnsSessionId() {
        val driver = RecordingDriver()
        val text = textOf(call(driver, buildJsonObject { put("action", "open"); put("cwd", " proj/sub ") }))
        assertEquals(listOf<String?>("proj/sub"), driver.openCalls)
        assertTrue(text.contains("session_id: term_abc12345"))
        assertTrue(text.contains("cwd: /data/terminal"))

        call(driver, buildJsonObject { put("action", "open") })
        assertEquals(listOf("proj/sub", null), driver.openCalls)
    }

    @Test
    fun closeRequiresSessionIdAndReportsMissingSession() {
        val driver = RecordingDriver()
        val missing = call(driver, buildJsonObject { put("action", "close") })
        assertTrue(missing.isError)
        assertEquals("关闭会话需要 session_id", textOf(missing))
        assertTrue(driver.closeCalls.isEmpty())

        val closed = call(driver, buildJsonObject { put("action", "close"); put("session_id", " term_x ") })
        assertFalse(closed.isError)
        assertEquals("status: closed\nsession_id: term_x", textOf(closed))

        driver.closeResult = { false }
        val unknown = call(driver, buildJsonObject { put("action", "close"); put("session_id", "term_gone") })
        assertTrue(unknown.isError)
        assertEquals("未找到 terminal session：term_gone", textOf(unknown))
    }

    @Test
    fun listFormatsSessions() {
        val driver = RecordingDriver()
        assertFalse(call(driver, buildJsonObject { put("action", "list") }).isError)
        assertEquals("sessions: 0", textOf(call(driver, buildJsonObject { put("action", "list") })))

        driver.listResult = {
            listOf(
                TerminalSessionInfo(id = "term_a", cwd = "/w", createdAt = 100L, lastActiveAt = 200L),
                TerminalSessionInfo(id = "term_b", cwd = "/w/sub", createdAt = 300L, lastActiveAt = 400L),
            )
        }
        assertEquals(
            "sessions: 2\n" +
                "- term_a  cwd=/w  created_at=100  last_active_at=200\n" +
                "- term_b  cwd=/w/sub  created_at=300  last_active_at=400",
            textOf(call(driver, buildJsonObject { put("action", "list") })),
        )
    }

    @Test
    fun unknownActionAndDriverExceptionsBecomeErrors() {
        val driver = RecordingDriver()
        val unknown = call(driver, buildJsonObject { put("action", "fork") })
        assertTrue(unknown.isError)
        assertEquals("action 仅支持 exec / open / close / list：fork", textOf(unknown))

        driver.execOutcome = { throw IllegalStateException("pty 崩溃") }
        val failed = call(driver, buildJsonObject { put("command", "id") })
        assertTrue(failed.isError)
        assertEquals("终端操作失败：pty 崩溃", textOf(failed))

        driver.closeResult = { throw IllegalStateException("关闭失败") }
        val closeFailed = call(driver, buildJsonObject { put("action", "close"); put("session_id", "t") })
        assertTrue(closeFailed.isError)
        assertEquals("关闭终端会话失败：关闭失败", textOf(closeFailed))

        driver.listResult = { throw IllegalStateException("读不到") }
        val listFailed = call(driver, buildJsonObject { put("action", "list") })
        assertTrue(listFailed.isError)
        assertEquals("列出终端会话失败：读不到", textOf(listFailed))
    }

    @Test
    fun builtinTerminalResolvesByConversationThenFallsBack() = runBlocking {
        val fallback = RecordingDriver()
        val bound = RecordingDriver()
        val unavailable = RecordingDriver(available = false)
        try {
            BuiltinTerminal.driver = fallback
            BuiltinTerminal.driverResolver = { id -> if (id == "c1") bound else null }
            assertTrue(BuiltinTerminal.resolve() === fallback)
            assertTrue(BuiltinTerminal.resolve(ConversationScope("c1")) === bound)
            assertTrue(BuiltinTerminal.resolve(ConversationScope("c2")) === fallback)

            BuiltinTerminal.driverResolver = { id -> if (id == "c1") unavailable else null }
            assertNull("会话绑定的驱动不可用时直接视为未就绪", BuiltinTerminal.resolve(ConversationScope("c1")))
            assertTrue("解析不到会话驱动时退回默认驱动", BuiltinTerminal.resolve(ConversationScope("c2")) === fallback)

            BuiltinTerminal.driver = unavailable
            BuiltinTerminal.driverResolver = { unavailable }
            assertNull(BuiltinTerminal.resolve())
        } finally {
            BuiltinTerminal.driver = null
            BuiltinTerminal.driverResolver = null
        }
    }

    @Test
    fun builtinLinuxTerminalResolvesSeparatelyFromAndroid() = runBlocking {
        val android = RecordingDriver()
        val linuxFallback = RecordingDriver()
        val linuxBound = RecordingDriver()
        try {
            BuiltinTerminal.driver = android
            BuiltinTerminal.linuxDriver = linuxFallback
            BuiltinTerminal.linuxDriverResolver = { id -> if (id == "c1") linuxBound else null }
            assertTrue(BuiltinTerminal.resolve(BuiltinTerminal.ENV_ANDROID) === android)
            assertTrue(BuiltinTerminal.resolve(BuiltinTerminal.ENV_LINUX) === linuxFallback)
            assertTrue(BuiltinTerminal.resolve(BuiltinTerminal.ENV_LINUX, ConversationScope("c1")) === linuxBound)
            assertTrue(BuiltinTerminal.resolve(BuiltinTerminal.ENV_LINUX, ConversationScope("c2")) === linuxFallback)

            // Linux 沙盒未就绪（linuxDriver 为 null）时不能回落到 Android 终端。
            BuiltinTerminal.linuxDriver = null
            BuiltinTerminal.linuxDriverResolver = null
            assertNull(BuiltinTerminal.resolve(BuiltinTerminal.ENV_LINUX))
            assertTrue("Android 终端不受影响", BuiltinTerminal.resolve(BuiltinTerminal.ENV_ANDROID) === android)
        } finally {
            BuiltinTerminal.driver = null
            BuiltinTerminal.driverResolver = null
            BuiltinTerminal.linuxDriver = null
            BuiltinTerminal.linuxDriverResolver = null
        }
    }

    private suspend fun BuiltinTerminal.resolve(env: String, scope: ConversationScope): TerminalDriver? =
        kotlinx.coroutines.withContext(scope) { BuiltinTerminal.resolve(env) }

    private suspend fun BuiltinTerminal.resolve(scope: ConversationScope): TerminalDriver? =
        kotlinx.coroutines.withContext(scope) { BuiltinTerminal.resolve() }
}