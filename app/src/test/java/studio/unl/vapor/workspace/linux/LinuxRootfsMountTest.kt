// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import studio.unl.vapor.delivery.resolveDeliverableSource

/** 每个会话的 /root/workspace 通过 mounts 映射到自己的宿主机工作区，互不串文件。 */
class LinuxRootfsMountTest {
    @Test
    fun sessionWorkspaceMountsOverDefaultWorkspace() {
        val base = Files.createTempDirectory("vapor-rootfs-mount").toFile()
        try {
            val rootfsDir = File(base, "rootfs").apply { mkdirs() }
            File(rootfsDir, "etc").mkdirs()
            File(rootfsDir, "etc/hostname").writeText("shared\n")
            File(rootfsDir, "root/workspace").apply { mkdirs() }
            File(rootfsDir, "root/workspace/shared.txt").writeText("from-rootfs\n")

            val sessionWorkspace = File(base, "session-a").apply { mkdirs() }
            File(sessionWorkspace, "mine.txt").writeText("session-a\n")

            val rootfs = LinuxRootfs(rootfsDir, mounts = mapOf("/root/workspace" to sessionWorkspace))

            val resolved = rootfs.resolve("/root/workspace")
            assertNotNull(resolved)
            assertEquals(sessionWorkspace.canonicalPath, resolved!!.canonicalPath)

            val state = rootfs.readDirectory("/root/workspace") as LinuxDirState.Ready
            assertEquals(listOf("mine.txt"), state.entries.map { it.name })
            assertEquals("session-a\n", File(sessionWorkspace, "mine.txt").readText())

            // 不影响沙盒里其它目录：/etc 仍在 rootfs 内。
            val etc = rootfs.readDirectory("/etc") as LinuxDirState.Ready
            assertTrue(etc.entries.any { it.name == "hostname" })

            // 在 /root/workspace 里新建 / 重命名 / 删除都落到会话工作区，不碰 rootfs 默认目录。
            assertEquals(LinuxFileOpResult.Ok, rootfs.createDirectory("/root/workspace", "sub"))
            assertTrue(File(sessionWorkspace, "sub").isDirectory)
            assertFalse(File(rootfsDir, "root/workspace/sub").exists())
            assertEquals(LinuxFileOpResult.Ok, rootfs.rename("/root/workspace/sub", "renamed"))
            assertTrue(File(sessionWorkspace, "renamed").isDirectory)
            assertTrue(rootfs.delete("/root/workspace/renamed"))
            assertFalse(File(sessionWorkspace, "renamed").exists())

            // 父目录列表里的 workspace 指向挂载后的会话工作区（不是 rootfs 里的空壳）。
            val rootListing = rootfs.readDirectory("/root") as LinuxDirState.Ready
            val entry = rootListing.entries.first { it.name == "workspace" }
            assertTrue(entry.isDirectory)
            assertFalse(File(rootfsDir, "root/workspace").listFiles().orEmpty().any { it.name == "mine.txt" })
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun deliverFilesResolvesGuestWorkspaceIntoSessionWorkspace() {
        val base = Files.createTempDirectory("vapor-deliver-session").toFile()
        try {
            val rootfsDir = File(base, "rootfs").apply { mkdirs() }
            File(rootfsDir, "root/workspace").mkdirs()
            val terminalDir = File(base, "terminal/session-a").apply { mkdirs() }
            val workspace = File(terminalDir, "linux-workspace").apply { mkdirs() }
            val pdf = File(workspace, "out/result.pdf").apply {
                parentFile?.mkdirs()
                writeText("pdf")
            }
            val guest = resolveDeliverableSource("/root/workspace/out/result.pdf", null, terminalDir, null, rootfsDir)
            assertEquals(pdf.canonicalPath, guest?.canonicalPath)
            val relative = resolveDeliverableSource("out/result.pdf", null, terminalDir, null, rootfsDir)
            assertEquals(pdf.canonicalPath, relative?.canonicalPath)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun twoSessionsDoNotSeeEachOthersWorkspace() {
        val base = Files.createTempDirectory("vapor-rootfs-isolated").toFile()
        try {
            val rootfsDir = File(base, "rootfs").apply { mkdirs() }
            File(rootfsDir, "root/workspace").mkdirs()
            val wsA = File(base, "a").apply { mkdirs() }
            val wsB = File(base, "b").apply { mkdirs() }
            File(wsA, "only-a.txt").writeText("a")
            File(wsB, "only-b.txt").writeText("b")

            val a = LinuxRootfs(rootfsDir, mounts = mapOf("/root/workspace" to wsA))
            val b = LinuxRootfs(rootfsDir, mounts = mapOf("/root/workspace" to wsB))
            val namesA = (a.readDirectory("/root/workspace") as LinuxDirState.Ready).entries.map { it.name }
            val namesB = (b.readDirectory("/root/workspace") as LinuxDirState.Ready).entries.map { it.name }
            assertEquals(listOf("only-a.txt"), namesA)
            assertEquals(listOf("only-b.txt"), namesB)
        } finally {
            base.deleteRecursively()
        }
    }
}