package com.qirtas.scanner.data

import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Coordinates a small group of same-directory file writes with a database
 * transaction. Staging keeps incomplete output invisible; promote() makes
 * every target visible before the caller commits Room; rollback() removes
 * promoted targets if the Room transaction fails.
 *
 * This is process-level rollback, not a crash-proof multi-file transaction.
 * Staged files are kept on the same filesystem as their targets so rename
 * does not cross filesystem boundaries.
 */
internal class StagedFileBatch(private val directory: File) {
    private val staged = mutableListOf<Pair<File, File>>()
    private val promoted = mutableListOf<File>()

    fun stage(targetName: String, write: (File) -> Unit): File {
        require(targetName.isNotBlank() && File(targetName).name == targetName) {
            "Target must be a file name within the staging directory"
        }
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw IOException("Unable to create file directory: ${directory.absolutePath}")
        }
        val target = File(directory, targetName)
        if (target.exists()) throw IOException("Target already exists: $targetName")
        val temporary = File.createTempFile(".qirtas-", ".stage", directory)
        try {
            write(temporary)
            if (!temporary.isFile || temporary.length() <= 0L) {
                throw IOException("Staged file is empty: $targetName")
            }
            // Force file contents to storage before the Room transaction can
            // commit a reference to the promoted target.
            java.io.FileOutputStream(temporary, true).use { it.fd.sync() }
            staged += temporary to target
            return target
        } catch (e: Exception) {
            temporary.delete()
            throw e
        }
    }

    fun promote() {
        try {
            staged.forEach { (temporary, target) ->
                if (target.exists() || !temporary.renameTo(target)) {
                    throw IOException("Unable to promote staged file: ${target.name}")
                }
                promoted += target
            }
        } catch (e: Exception) {
            rollback()
            throw e
        }
    }

    fun commit() {
        staged.forEach { (temporary, _) -> temporary.delete() }
        staged.clear()
        promoted.clear()
    }

    fun rollback() {
        staged.forEach { (temporary, _) -> temporary.delete() }
        promoted.asReversed().forEach { target -> target.delete() }
        staged.clear()
        promoted.clear()
    }
}
