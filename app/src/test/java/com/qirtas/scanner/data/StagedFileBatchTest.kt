package com.qirtas.scanner.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class StagedFileBatchTest {
    @Test
    fun stagedOutputIsNotVisibleUntilPromoted() {
        val directory = Files.createTempDirectory("qirtas-stage").toFile()
        try {
            val batch = StagedFileBatch(directory)
            val target = batch.stage("page.jpg") { it.writeText("image-bytes") }

            assertFalse(target.exists())
            batch.promote()
            assertTrue(target.isFile)
            assertEquals("image-bytes", target.readText())
            batch.commit()
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rollbackRemovesEveryPromotedTarget() {
        val directory = Files.createTempDirectory("qirtas-rollback").toFile()
        try {
            val batch = StagedFileBatch(directory)
            val first = batch.stage("first.jpg") { it.writeText("one") }
            val second = batch.stage("second.jpg") { it.writeText("two") }
            batch.promote()

            batch.rollback()

            assertFalse(first.exists())
            assertFalse(second.exists())
            assertEquals(0, directory.listFiles()?.size ?: 0)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun existingTargetIsNeverOverwritten() {
        val directory = Files.createTempDirectory("qirtas-existing").toFile()
        try {
            val existing = File(directory, "page.jpg").apply { writeText("original") }
            val batch = StagedFileBatch(directory)

            try {
                batch.stage("page.jpg") { it.writeText("replacement") }
                throw AssertionError("Expected collision to fail")
            } catch (_: IOException) {
                // Expected: an existing document page must remain untouched.
            }

            assertEquals("original", existing.readText())
            assertEquals(1, directory.listFiles()?.size)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun emptyStagedOutputIsRejectedAndCleaned() {
        val directory = Files.createTempDirectory("qirtas-empty").toFile()
        try {
            val batch = StagedFileBatch(directory)
            try {
                batch.stage("empty.jpg") { /* deliberately write nothing */ }
                throw AssertionError("Expected empty output to fail")
            } catch (_: IOException) {
                // Expected.
            }
            assertEquals(0, directory.listFiles()?.size ?: 0)
        } finally {
            directory.deleteRecursively()
        }
    }
}
