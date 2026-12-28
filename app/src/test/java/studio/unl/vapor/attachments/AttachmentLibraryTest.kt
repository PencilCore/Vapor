// SPDX-License-Identifier: GPL-3.0-only
package studio.unl.vapor.attachments

import org.junit.Assert.assertEquals
import org.junit.Test

class AttachmentLibraryTest {
    @Test
    fun manifestPathUsesOriginalExtensionAndSanitizedName() {
        val record = AttachmentRecord(
            id = "att-1",
            kind = "file",
            name = "报告.docx",
            mimeType = "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            sizeBytes = 12,
            sha256 = "abc",
            localPath = "/tmp/a/original.docx",
            originalPath = "/tmp/a/original.docx",
        )
        assertEquals("files/attachments/att-1/original.docx", record.sandboxPath)
        assertEquals("报告 .docx", AttachmentLibrary.sanitizeName("报告\n.docx"))
        assertEquals("attachment", AttachmentLibrary.sanitizeName("  \n "))
        assertEquals("xlsx", AttachmentLibrary.extensionFor("表格", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
        assertEquals("pdf", AttachmentLibrary.extensionFor("noext", "application/pdf"))
        assertEquals("jpg", AttachmentLibrary.extensionFor("pic", "image/jpeg"))
        assertEquals("png", AttachmentLibrary.extensionFor("pic.PNG", "application/octet-stream"))
    }
}