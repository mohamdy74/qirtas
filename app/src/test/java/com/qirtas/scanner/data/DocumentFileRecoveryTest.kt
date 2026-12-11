package com.qirtas.scanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DocumentFileRecoveryTest {
    @Test
    fun removesStagingFilesAndUnreferencedPromotedPages() {
        val directory = Files.createTempDirectory("qirtas-recovery").toFile()
        try {
            File(directory, ".qirtas-abc.stage").writeText("partial")
            File(directory, "page_orphan.jpg").writeText("orphan")
            File(directory, "page_saved.jpg").writeText("referenced")

            val result = DocumentFileRecovery.recover(directory, setOf("page_saved.jpg"))

            assertEquals(2, result.deleted)
            assertEquals(0, result.failures)
            assertFalse(File(directory, ".qirtas-abc.stage").exists())
            assertFalse(File(directory, "page_orphan.jpg").exists())
            assertTrue(File(directory, "page_saved.jpg").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun restoresQuarantinedPageWhenRoomReferenceSurvives() {
        val directory = Files.createTempDirectory("qirtas-restore").toFile()
        try {
            val tombstone = File(directory, ".page_123.jpg.deleting")
            tombstone.writeText("page")
            val result = DocumentFileRecovery.recover(directory, setOf("page_123.jpg"))

            assertEquals(1, result.restored)
            assertTrue(File(directory, "page_123.jpg").exists())
            assertFalse(tombstone.exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun deletesQuarantinedPageWhenRoomReferenceWasDeleted() {
        val directory = Files.createTempDirectory("qirtas-purge").toFile()
        try {
            val tombstone = File(directory, ".page_123.jpg.deleting")
            tombstone.writeText("page")
            val result = DocumentFileRecovery.recover(directory, emptySet())

            assertEquals(1, result.deleted)
            assertFalse(tombstone.exists())
        } finally {
            directory.deleteRecursively()
        }
    }
}
