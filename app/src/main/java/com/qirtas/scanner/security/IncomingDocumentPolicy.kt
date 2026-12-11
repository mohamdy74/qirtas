package com.qirtas.scanner.security

/** Strict allow-list for externally supplied document intents. */
internal object IncomingDocumentPolicy {
    private val supportedImageMimes = setOf(
        "image/jpeg", "image/jpg", "image/png", "image/webp",
        "image/bmp", "image/gif", "image/heic", "image/heif"
    )

    fun isAllowedUriScheme(scheme: String?): Boolean =
        scheme.equals("content", ignoreCase = true) ||
            scheme.equals("file", ignoreCase = true)

    fun isSupportedMime(mime: String?): Boolean {
        val normalized = mime?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return normalized == "application/pdf" ||
            normalized == "application/x-pdf" ||
            normalized in supportedImageMimes
    }

    fun isGenericMime(mime: String): Boolean {
        val normalized = mime.substringBefore(';').trim().lowercase()
        return normalized == "application/octet-stream" ||
            normalized == "application/binary" ||
            normalized == "binary/octet-stream"
    }

    fun isImageMime(mime: String?): Boolean {
        val normalized = mime?.substringBefore(';')?.trim()?.lowercase() ?: return false
        return normalized in supportedImageMimes
    }
}
