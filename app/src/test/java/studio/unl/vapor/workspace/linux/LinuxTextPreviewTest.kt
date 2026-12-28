// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.workspace.linux

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Linux 文件页的文本预览：只读一段、大文件标截断、二进制文件与失效路径要稳定分类。 */
class LinuxTextPreviewTest {
    @Test
    fun textPreviewReadsTextAndMarksTruncated() {
        val base = Files.createTempDirectory("vapor-text-preview").toFile()
        try {
            val rootfsDir = File(base, "rootfs").apply { mkdirs() }
            File(rootfsDir, "notes").mkdirs()
            File(rootfsDir, "notes/hello.txt").writeText("你好\nworld\n")
            val big = File(rootfsDir, "notes/big.log")
            big.writeText("0123456789".repeat(100))
            val rootfs = LinuxRootfs(rootfsDir)

            val small = rootfs.readTextPreview("/notes/hello.txt") as LinuxTextPreview.Text
            assertEquals("你好\nworld\n", small.text)
            assertFalse(small.truncated)

            val truncated = rootfs.readTextPreview("/notes/big.log", maxBytes = 64) as LinuxTextPreview.Text
            assertEquals(64, truncated.text.length)
            assertTrue(truncated.truncated)

            File(rootfsDir, "notes/empty.txt").writeText("")
            val empty = rootfs.readTextPreview("/notes/empty.txt") as LinuxTextPreview.Text
            assertEquals("", empty.text)
            assertFalse(empty.truncated)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test
    fun binaryAndInvalidTargetsAreClassified() {
        val base = Files.createTempDirectory("vapor-text-preview-binary").toFile()
        try {
            val rootfsDir = File(base, "rootfs").apply { mkdirs() }
            File(rootfsDir, "bin/data.bin").apply {
                parentFile?.mkdirs()
                writeBytes(byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0, 1, 2, 3))
            }
            File(rootfsDir, "dir").mkdirs()
            val rootfs = LinuxRootfs(rootfsDir)

            assertEquals(LinuxTextPreview.Binary, rootfs.readTextPreview("/bin/data.bin"))
            assertTrue(rootfs.readTextPreview("/dir") is LinuxTextPreview.Failed)
            assertTrue(rootfs.readTextPreview("/missing.txt") is LinuxTextPreview.Failed)
        } finally {
            base.deleteRecursively()
        }
    }
}