package com.qirtas.scanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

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

    @Test
    fun recoveryWaitsForCapturePromotionAndRoomCommit() = runBlocking {
        val directory = Files.createTempDirectory("qirtas-active-capture").toFile()
        val pageName = "page_active.jpg"
        val referenced = mutableSetOf<String>()
        val promoted = CompletableDeferred<Unit>()
        val allowRoomCommit = CompletableDeferred<Unit>()
        try {
            val capture = launch(Dispatchers.IO) {
                DocumentFileRecovery.withFileMutation {
                    File(directory, pageName).writeText("captured image")
                    promoted.complete(Unit)
                    allowRoomCommit.await()
                    referenced += pageName
                }
            }
            promoted.await()

            val recovery = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                DocumentFileRecovery.withFileMutation {
                    DocumentFileRecovery.recover(directory, referenced)
                }
            }
            // UNDIDSPATCHED runs recovery until it suspends on the capture lock.
            assertFalse(recovery.isCompleted)
            allowRoomCommit.complete(Unit)
            capture.join()
            val result = recovery.await()

            assertEquals(0, result.deleted)
            assertTrue(File(directory, pageName).exists())
            assertTrue(pageName in referenced)
        } finally {
            allowRoomCommit.complete(Unit)
            directory.deleteRecursively()
        }
    }

}
