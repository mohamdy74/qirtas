package com.qirtas.scanner.data

import java.io.File

/** Crash-recovery for the file side of scan-page/Room operations. */
internal object DocumentFileRecovery {
    data class Result(val restored: Int, val deleted: Int, val failures: Int)

    fun recover(directory: File, referencedImagePaths: Set<String>): Result {
        val files = directory.listFiles() ?: return Result(0, 0, 0)
        var restored = 0
        var deleted = 0
        var failures = 0

        files.forEach { file ->
            when {
                file.name.startsWith(".qirtas-") && file.name.endsWith(".stage") -> {
                    if (file.delete() || !file.exists()) deleted++ else failures++
                }
                file.name.startsWith(".") && file.name.endsWith(".deleting") -> {
                    val originalName = file.name.removePrefix(".").removeSuffix(".deleting")
                    val original = File(directory, originalName)
                    if (originalName in referencedImagePaths && !original.exists()) {
                        if (file.renameTo(original)) restored++ else failures++
                    } else {
                        if (file.delete() || !file.exists()) deleted++ else failures++
                    }
                }
                file.isFile &&
                    file.name.startsWith("page_") &&
                    file.extension.equals("jpg", ignoreCase = true) &&
                    file.name !in referencedImagePaths -> {
                    if (file.delete() || !file.exists()) deleted++ else failures++
                }
            }
        }
        return Result(restored, deleted, failures)
    }
}
