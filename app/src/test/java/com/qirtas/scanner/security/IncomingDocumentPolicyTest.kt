package com.qirtas.scanner.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IncomingDocumentPolicyTest {
    @Test
    fun acceptsOnlyContentAndFileUris() {
        assertTrue(IncomingDocumentPolicy.isAllowedUriScheme("content"))
        assertTrue(IncomingDocumentPolicy.isAllowedUriScheme("file"))
        assertFalse(IncomingDocumentPolicy.isAllowedUriScheme("http"))
        assertFalse(IncomingDocumentPolicy.isAllowedUriScheme("intent"))
        assertFalse(IncomingDocumentPolicy.isAllowedUriScheme(null))
    }

    @Test
    fun acceptsPdfAndSupportedRasterMimeTypes() {
        assertTrue(IncomingDocumentPolicy.isSupportedMime("application/pdf"))
        assertTrue(IncomingDocumentPolicy.isSupportedMime("application/x-pdf"))
        assertTrue(IncomingDocumentPolicy.isSupportedMime("image/jpeg"))
        assertTrue(IncomingDocumentPolicy.isSupportedMime("image/png; charset=binary"))
        assertTrue(IncomingDocumentPolicy.isImageMime("image/webp"))
        assertTrue(IncomingDocumentPolicy.isGenericMime("application/octet-stream"))
        assertFalse(IncomingDocumentPolicy.isGenericMime("image/svg+xml"))
        assertFalse(IncomingDocumentPolicy.isSupportedMime("image/svg+xml"))
        assertFalse(IncomingDocumentPolicy.isSupportedMime("text/html"))
        assertFalse(IncomingDocumentPolicy.isSupportedMime("*/*"))
        assertFalse(IncomingDocumentPolicy.isSupportedMime(null))
    }
}
