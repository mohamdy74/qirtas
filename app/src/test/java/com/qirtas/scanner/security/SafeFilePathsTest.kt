package com.qirtas.scanner.security

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SafeFilePathsTest {
    @Test
    fun resolvesFilesInsidePrivateRoot() {
        val root = Files.createTempDirectory("qirtas-safe-root").toFile()
        try {
            assertEquals(File(root, "pdfs/document.pdf").canonicalFile,
                SafeFilePaths.childOf(root, "pdfs/document.pdf"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsParentTraversal() {
        val root = Files.createTempDirectory("qirtas-safe-root").toFile()
        try {
            assertThrows(java.io.IOException::class.java) {
                SafeFilePaths.childOf(root, "../outside.txt")
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun rejectsAbsolutePathsOutsideRoot() {
        val root = Files.createTempDirectory("qirtas-safe-root").toFile()
        val outside = Files.createTempFile("qirtas-outside", ".pdf").toFile()
        try {
            assertThrows(java.io.IOException::class.java) {
                SafeFilePaths.childOf(root, outside.absolutePath)
            }
        } finally {
            root.deleteRecursively()
            outside.delete()
        }
    }
}
