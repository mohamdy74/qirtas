package com.qirtas.scanner.storage

import android.os.Environment

/** Pure routing and filename rules shared by the public export writer and its tests. */
internal object PublicMediaWriterPolicy {
    data class Destination(
        val directoryType: String,
        val childDirectory: String,
        val mediaStoreRelativePath: String
    )

    fun sanitizeDisplayName(displayName: String): String {
        val safe = displayName.replace(Regex("[/\\\\:*?\"<>|]"), "_").trim()
        return if (safe.isBlank() || safe == "." || safe == "..") "Qirtas-export" else safe
    }

    fun resolve(relativePath: String): Destination? {
        val segments = relativePath.split('/').filter { it.isNotBlank() }
        if (segments.size != 2 || segments[1] != "Qirtas" ||
            segments.any { it == "." || it == ".." || '\\\\' in it }
        ) return null

        val directoryType = when (segments[0]) {
            "Download", Environment.DIRECTORY_DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
            "Pictures", Environment.DIRECTORY_PICTURES -> Environment.DIRECTORY_PICTURES
            else -> return null
        }
        val normalized = if (directoryType == Environment.DIRECTORY_PICTURES) {
            "Pictures/Qirtas"
        } else {
            "Download/Qirtas"
        }
        return Destination(directoryType, "Qirtas", normalized)
    }
}
