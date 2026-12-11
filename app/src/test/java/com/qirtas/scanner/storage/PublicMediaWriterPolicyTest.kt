package com.qirtas.scanner.storage

import android.os.Environment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PublicMediaWriterPolicyTest {
    @Test
    fun routesDownloadsAndPicturesToTheirAppSpecificDirectories() {
        val downloads = PublicMediaWriterPolicy.resolve("Download/Qirtas")
        val pictures = PublicMediaWriterPolicy.resolve("Pictures/Qirtas")

        assertEquals(Environment.DIRECTORY_DOWNLOADS, downloads?.directoryType)
        assertEquals("Qirtas", downloads?.childDirectory)
        assertEquals("Download/Qirtas", downloads?.mediaStoreRelativePath)
        assertEquals(Environment.DIRECTORY_PICTURES, pictures?.directoryType)
        assertEquals("Pictures/Qirtas", pictures?.mediaStoreRelativePath)
    }

    @Test
    fun rejectsTraversalAndUnapprovedFolders() {
        assertNull(PublicMediaWriterPolicy.resolve("../private"))
        assertNull(PublicMediaWriterPolicy.resolve("Download/../private"))
        assertNull(PublicMediaWriterPolicy.resolve("Download/Other"))
        assertNull(PublicMediaWriterPolicy.resolve("Documents/Qirtas"))
        assertNull(PublicMediaWriterPolicy.resolve("Download/Qirtas/child"))
    }

    @Test
    fun sanitizesFileNames() {
        val safe = PublicMediaWriterPolicy.sanitizeDisplayName("../../receipt.pdf")
        assertTrue('/' !in safe)
        assertEquals("Qirtas-export", PublicMediaWriterPolicy.sanitizeDisplayName(".."))
        assertEquals("Qirtas-export", PublicMediaWriterPolicy.sanitizeDisplayName("  "))
    }
}
