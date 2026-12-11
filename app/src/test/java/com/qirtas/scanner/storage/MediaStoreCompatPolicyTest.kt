package com.qirtas.scanner.storage

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaStoreCompatPolicyTest {
    @Test fun acceptsOnlyAppExportFolders() {
        assertTrue(MediaStoreCompat.isSupportedRelativePathForTest("Download/Qirtas"))
        assertTrue(MediaStoreCompat.isSupportedRelativePathForTest("Pictures/Qirtas"))
        assertFalse(MediaStoreCompat.isSupportedRelativePathForTest("../private"))
        assertFalse(MediaStoreCompat.isSupportedRelativePathForTest("Download/../private"))
        assertFalse(MediaStoreCompat.isSupportedRelativePathForTest("Download/Other"))
    }
}
