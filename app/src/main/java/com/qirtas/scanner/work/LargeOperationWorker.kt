package com.qirtas.scanner.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.qirtas.scanner.pdf.PdfTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Long PDF operations in the background (large-files study, rec 9):
 * a big compress runs here instead of in the UI's coroutine scope, so
 * it survives screen rotation and the app going to the background, and
 * reports real progress (page X of Y) the UI observes.
 *
 * No network, no foreground service: the work is local and
 * WorkManager's own scheduling is enough for the rotation /
 * backgrounding cases. A truly backgrounded hour-long job on a
 * Doze-restricted device may be deferred by the OS — the progress
 * dialog stays truthful about that (it shows the last known page).
 *
 * Input Data: inputPath, outputPath, dpi (float), quality (int),
 * targetBytes (long, -1 = plain compress).
 * Output Data on success: outputPath, outputBytes.
 * Progress Data: done, total.
 */
class LargeOperationWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val inputPath = inputData.getString(KEY_INPUT) ?: return Result.failure(
            workDataOf(KEY_ERROR to "missing input")
        )
        val outputPath = inputData.getString(KEY_OUTPUT) ?: return Result.failure(
            workDataOf(KEY_ERROR to "missing output")
        )
        val dpi = inputData.getFloat(KEY_DPI, 150f)
        val quality = inputData.getInt(KEY_QUALITY, 92)
        val targetBytes = inputData.getLong(KEY_TARGET_BYTES, -1L)
        val input = File(inputPath)
        val output = File(outputPath)
        if (!input.isFile) return Result.failure(workDataOf(KEY_ERROR to "input missing"))
        val outputParent = output.parentFile ?: applicationContext.cacheDir
        if (!outputParent.exists() && !outputParent.mkdirs()) {
            return Result.failure(workDataOf(KEY_ERROR to "output directory unavailable"))
        }
        val tempOutput = File(outputParent, "${output.name}.worker-${id}.tmp")

        val done = AtomicInteger(0)
        val total = AtomicInteger(0)
        return coroutineScope {
            val reporter = launch {
                while (isActive) {
                    delay(400)
                    val t = total.get()
                    if (t > 0) {
                        try {
                            setProgress(workDataOf(KEY_DONE to done.get(), KEY_TOTAL to t))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Progress is best-effort; a reporting failure
                            // must not cancel the actual PDF operation.
                        }
                    }
                }
            }
            try {
                val listener: (Int, Int) -> Boolean = { d, t ->
                    done.set(d)
                    total.set(t)
                    !isStopped
                }
                if (targetBytes >= 0) {
                    PdfTools.compressToTargetSize(input, tempOutput, targetBytes, listener, applicationContext.cacheDir)
                } else {
                    PdfTools.compress(input, tempOutput, dpi, quality, listener, applicationContext.cacheDir)
                }
                if (isStopped) throw CancellationException("PDF compression worker stopped")
                if (!tempOutput.isFile || tempOutput.length() == 0L) {
                    throw java.io.IOException("compression produced no output")
                }
                if (output.exists() && !output.delete()) {
                    throw java.io.IOException("cannot replace compression output")
                }
                if (!tempOutput.renameTo(output)) {
                    throw java.io.IOException("cannot finalize compression output")
                }
                Result.success(
                    workDataOf(KEY_OUTPUT to output.absolutePath, KEY_SIZE to output.length())
                )
            } catch (e: com.qirtas.scanner.pdf.OperationCancelledException) {
                if (isStopped) throw CancellationException("PDF compression worker stopped")
                Result.failure(workDataOf(KEY_ERROR to "cancelled"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(workDataOf(KEY_ERROR to (e.message ?: "failed")))
            } finally {
                try {
                    reporter.cancelAndJoin()
                } finally {
                    tempOutput.delete()
                }
            }
        }
    }

    companion object {
        const val OP_COMPRESS = "compress"
        const val KEY_OP = "op"
        const val KEY_INPUT = "inputPath"
        const val KEY_OUTPUT = "outputPath"
        const val KEY_DPI = "dpi"
        const val KEY_QUALITY = "quality"
        const val KEY_TARGET_BYTES = "targetBytes"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_SIZE = "outputBytes"
        const val KEY_ERROR = "error"

        fun compressInput(
            input: File,
            output: File,
            dpi: Float,
            quality: Int,
            targetBytes: Long?
        ): Data = Data.Builder()
            .putString(KEY_OP, OP_COMPRESS)
            .putString(KEY_INPUT, input.absolutePath)
            .putString(KEY_OUTPUT, output.absolutePath)
            .putFloat(KEY_DPI, dpi)
            .putInt(KEY_QUALITY, quality)
            .putLong(KEY_TARGET_BYTES, targetBytes ?: -1L)
            .build()
    }
}
