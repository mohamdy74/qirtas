package com.qirtas.scanner.backup

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupExporterTest {
    @Test
    fun missingFileValidationReportsTheFullCount() {
        val error = try {
            BackupExporter.requireNoMissingFiles(listOf("page1.jpg", "page2.jpg", "doc.pdf"))
            null
        } catch (expected: BackupExporter.MissingBackupFilesException) {
            expected
        }

        assertEquals(3, error?.fileCount)
    }

    @Test
    fun missingFileValidationAllowsCompleteBackups() {
        BackupExporter.requireNoMissingFiles(emptyList())
    }
}
