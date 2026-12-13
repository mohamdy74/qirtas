package com.qirtas.scanner.security

import java.io.File
import java.io.IOException

/** Resolves database-stored relative paths without allowing escape from a private root. */
internal object SafeFilePaths {
    @Throws(IOException::class)
    fun childOf(root: File, relativePath: String): File {
        if (relativePath.isBlank()) throw IOException("Empty stored file path")
        val canonicalRoot = root.canonicalFile
        val candidate = File(canonicalRoot, relativePath).canonicalFile
        val rootPrefix = canonicalRoot.path.trimEnd(File.separatorChar) + File.separator
        if (!candidate.path.startsWith(rootPrefix)) {
            throw IOException("Stored file path escapes its app-private directory")
        }
        return candidate
    }
}
