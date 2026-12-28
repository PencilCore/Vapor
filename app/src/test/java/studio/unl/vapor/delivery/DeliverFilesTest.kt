// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.delivery

import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.ChatItem
import studio.unl.vapor.Conversation
import studio.unl.vapor.chat.DELIVERED_KIND_FILE
import studio.unl.vapor.chat.DELIVERED_KIND_IMAGE
import studio.unl.vapor.chat.DeliveredFile
import studio.unl.vapor.chat.mergeDeliveredFiles
import studio.unl.vapor.chat.toRecord
import studio.unl.vapor.chat.toUi

class DeliverFilesTest {
    private val root: File = Files.createTempDirectory("deliver-test").toFile()

    @After
    fun cleanup() {
        root.deleteRecursively()
    }

    private fun file(path: String): File = File(root, path).apply {
        parentFile?.mkdirs()
        writeText("x")
    }

    @Test
    fun relativePathResolvesInProjectFolderFirst() {
        val project = File(root, "project").apply { mkdirs() }
        val terminal = File(root, "terminal").apply { mkdirs() }
        val projectFile = File(project, "report.docx").apply { writeText("p") }
        File(terminal, "report.docx").apply { writeText("t") }

        val resolved = resolveDeliverableSource("report.docx", project, terminal, File(root, "files"), null)
        assertEquals(projectFile.absolutePath, resolved?.absolutePath)
    }

    @Test
    fun relativePathFallsBackToTerminalWhenProjectMissing() {
        val terminal = File(root, "terminal").apply { mkdirs() }
        val terminalFile = File(terminal, "chart.png").apply { writeText("png") }
        val resolved = resolveDeliverableSource("chart.png", null, terminal, File(root, "files"), null)
        assertEquals(terminalFile.absolutePath, resolved?.absolutePath)
    }

    @Test
    fun sandboxWorkspacePathMapsToProjectFolderInProjectConversation() {
        val project = File(root, "project").apply { mkdirs() }
        val written = File(project, "out/result.pdf").apply {
            parentFile?.mkdirs()
            writeText("pdf")
        }
        val resolved = resolveDeliverableSource("/root/workspace/out/result.pdf", project, null, null, null)
        assertEquals(written.absolutePath, resolved?.absolutePath)
    }

    @Test
    fun sandboxWorkspacePathMapsToSharedLinuxWorkspaceInOrdinaryConversation() {
        val shared = File(root, "linux-workspace").apply { mkdirs() }
        val written = File(shared, "out/result.pdf").apply {
            parentFile?.mkdirs()
            writeText("pdf")
        }
        // 普通会话：/root/workspace 与相对路径都落到全局共用的沙盒工作区。
        assertEquals(written.absolutePath, resolveDeliverableSource("/root/workspace/out/result.pdf", null, null, null, null, shared)?.absolutePath)
        assertEquals(written.absolutePath, resolveDeliverableSource("out/result.pdf", null, null, null, null, shared)?.absolutePath)
    }

    @Test
    fun sandboxGuestPathResolvesThroughRootfsWithoutProject() {
        val rootfs = File(root, "rootfs").apply { mkdirs() }
        val guestFile = File(rootfs, "root/workspace/plot.png").apply {
            parentFile?.mkdirs()
            writeText("png")
        }
        val resolved = resolveDeliverableSource("/root/workspace/plot.png", null, null, null, rootfs)
        assertEquals(guestFile.absolutePath, resolved?.absolutePath)

        val tmpFile = File(rootfs, "tmp/t.txt").apply {
            parentFile?.mkdirs()
            writeText("t")
        }
        assertEquals(tmpFile.absolutePath, resolveDeliverableSource("/tmp/t.txt", null, null, null, rootfs)?.absolutePath)
    }

    @Test
    fun androidAbsolutePathIsUsedDirectly() {
        val actual = file("files/delivered/x/a.docx")
        val resolved = resolveDeliverableSource(actual.absolutePath, null, null, null, null)
        assertEquals(actual.absolutePath, resolved?.absolutePath)
        assertEquals(actual.absolutePath, resolveDeliverableSource("file://${actual.absolutePath}", null, null, null, null)?.absolutePath)
    }

    @Test
    fun missingPathDirectoryAndEscapeAreRejected() {
        val rootfs = File(root, "rootfs").apply { mkdirs() }
        val dir = File(root, "project/folder").apply { mkdirs() }
        assertNull(resolveDeliverableSource("missing.docx", dir, null, null, null))
        assertNull(resolveDeliverableSource("folder", dir, null, null, null))
        // 访客路径里的 .. 不能跑出 rootfs（/etc/passwd 在 rootfs 里不存在）
        assertNull(resolveDeliverableSource("/../../etc/passwd", null, null, null, rootfs))
        assertNull(resolveDeliverableSource("  ", dir, null, null, null))
    }

    @Test
    fun promptStyleRelativeFilesPathResolvesFromDataDir() {
        val filesDir = File(root, "data/files").apply { mkdirs() }
        val projectFile = File(root, "data/files/projects/p1/report.docx").apply {
            parentFile?.mkdirs()
            writeText("doc")
        }
        val resolved = resolveDeliverableSource("files/projects/p1/report.docx", null, null, filesDir, null)
        assertEquals(projectFile.absolutePath, resolved?.absolutePath)
    }

    @Test
    fun mimeAndImageClassification() {
        assertEquals("image/png", deliverMimeFor("a.PNG"))
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", deliverMimeFor("报告.docx"))
        assertEquals("application/octet-stream", deliverMimeFor("noext"))
        assertTrue(isDeliverableImage("a.png"))
        assertTrue(isDeliverableImage("a.JPEG"))
        assertTrue(!isDeliverableImage("a.svg"))
        assertTrue(!isDeliverableImage("a.docx"))
    }

    @Test
    fun normalizeAcceptsPathAliasesAndFileObjects() {
        val single = normalizeDeliverArguments(JsonObject(mapOf("path" to JsonPrimitive("/root/workspace/a.docx"))))
        assertEquals(listOf("/root/workspace/a.docx"), parseDeliverPaths(single))

        val stringPaths = normalizeDeliverArguments(JsonObject(mapOf("paths" to JsonPrimitive("a.png"))))
        assertEquals(listOf("a.png"), parseDeliverPaths(stringPaths))

        val files = JsonObject(
            mapOf(
                "files" to buildJsonArray {
                    add(JsonPrimitive("a.png"))
                    add(buildJsonObject { put("path", "b.docx") })
                },
            ),
        )
        assertEquals(listOf("a.png", "b.docx"), parseDeliverPaths(normalizeDeliverArguments(files)))

        val dup = JsonObject(mapOf("paths" to buildJsonArray { add(JsonPrimitive(" a ")); add(JsonPrimitive("a")); add(JsonPrimitive("")) }))
        assertEquals(listOf("a"), parseDeliverPaths(dup))
    }

    @Test
    fun detailsRoundTripKeepsDeliveredFiles() {
        val delivered = listOf(
            DeliveredFile(
                id = "abc123",
                kind = DELIVERED_KIND_FILE,
                name = "报告.docx",
                mimeType = deliverMimeFor("报告.docx"),
                sizeBytes = 1234L,
                localPath = "/data/files/delivered/abc123/报告.docx",
                sourcePath = "/root/workspace/报告.docx",
            ),
            DeliveredFile(
                id = "def456",
                kind = DELIVERED_KIND_IMAGE,
                name = "plot.png",
                mimeType = "image/png",
                sizeBytes = 4321L,
                localPath = "/data/files/delivered/def456/plot.png",
                sourcePath = "/root/workspace/plot.png",
                width = 800,
                height = 600,
            ),
        )
        val parsed = parseDeliveredFilesDetails(deliveredFilesDetails(delivered))
        assertEquals(delivered, parsed)
        assertTrue(parseDeliveredFilesDetails(null).isEmpty())
        assertTrue(parseDeliveredFilesDetails(JsonObject(emptyMap())).isEmpty())
    }

    @Test
    fun sanitizedNameStripsSeparators() {
        assertEquals("report.docx", sanitizeDeliveredName("report.docx"))
        assertEquals("a_b.txt", sanitizeDeliveredName("a/b.txt"))
        assertEquals("_", sanitizeDeliveredName("/"))
    }

    @Test
    fun privilegedStageOnlyTargetsAndroidAbsolutePaths() {
        assertEquals("/sdcard/Download/youli.png", deliverableStagePath("/sdcard/Download/youli.png"))
        assertEquals("/data/local/tmp/vapor/youli_card.png", deliverableStagePath("/data/local/tmp/vapor/youli_card.png"))
        assertEquals("/storage/emulated/0/Download/a b.png", deliverableStagePath("\"/storage/emulated/0/Download/a b.png\""))
        assertNull(deliverableStagePath("report.docx"))
        assertNull(deliverableStagePath("/root/workspace/report.docx"))
        assertNull(deliverableStagePath("/tmp/t.txt"))
        assertNull(deliverableStagePath("/home/user/a.png"))
        assertNull(deliverableStagePath("/"))
    }

    @Test
    fun privilegedStageCommandQuotesSourceDestAndCreatesParentDir() {
        val cmd = buildPrivilegedStageCommand(
            "/sdcard/Download/it's a card.png",
            "/storage/emulated/0/Android/data/studio.unl.vapor/cache/deliver_stage/ab12/youli.png",
        )
        assertTrue(cmd.contains("mkdir -p /storage/emulated/0/Android/data/studio.unl.vapor/cache/deliver_stage/ab12"))
        assertTrue(cmd.contains("cp '/sdcard/Download/it'\\''s a card.png' /storage/emulated/0/Android/data/studio.unl.vapor/cache/deliver_stage/ab12/youli.png"))
        assertTrue(cmd.contains("chmod 644 /storage/emulated/0/Android/data/studio.unl.vapor/cache/deliver_stage/ab12/youli.png"))
    }

    @Test
    fun failureMessageExplainsPermissionAndNextStep() {
        val terminal = File(root, "terminal").apply { mkdirs() }
        val msg = deliverFailureMessage("/sdcard/Download/youli_card.png", terminal, "cp: Permission denied")
        assertTrue(msg.contains("file not found or not readable"))
        assertTrue(msg.contains("所有文件访问"))
        assertTrue(msg.contains(terminal.absolutePath))
        assertTrue(msg.contains("cp: Permission denied"))
        assertTrue(msg.contains("/sdcard/Download/youli_card.png"))

        val relative = deliverFailureMessage("missing.docx", terminal, null)
        assertTrue(relative.contains("project folder / terminal working directory"))

        val dir = deliverFailureMessage("/sdcard/Download/", terminal, null)
        assertTrue(dir.contains("that is a directory"))
    }

    @Test
    fun mergeDeliveredFilesReplacesById() {
        val first = DeliveredFile(id = "1", kind = DELIVERED_KIND_FILE, name = "a.txt")
        val updated = first.copy(name = "b.txt")
        val second = DeliveredFile(id = "2", kind = DELIVERED_KIND_IMAGE, name = "c.png")
        val merged = mergeDeliveredFiles(listOf(first), listOf(updated, second, second))
        assertEquals(listOf("b.txt", "c.png"), merged.map { it.name })
        assertEquals(listOf("1", "2"), merged.map { it.id })
    }

    @Test
    fun conversationPersistenceRoundTripKeepsDeliveredFiles() {
        val delivered = DeliveredFile(
            id = "abc123",
            kind = DELIVERED_KIND_FILE,
            name = "报告.docx",
            mimeType = deliverMimeFor("报告.docx"),
            sizeBytes = 1234L,
            localPath = "/data/files/delivered/abc123/报告.docx",
            sourcePath = "/root/workspace/报告.docx",
        )
        val conversation = Conversation(
            id = "conv1",
            title = "交付测试",
            items = listOf(ChatItem(id = 1L, role = "assistant", text = "", deliveredFiles = listOf(delivered))),
            updatedAt = 1L,
        )
        val restored = conversation.toRecord { false }.toUi()
        assertEquals(listOf(delivered), restored.items.first().deliveredFiles)
    }
}