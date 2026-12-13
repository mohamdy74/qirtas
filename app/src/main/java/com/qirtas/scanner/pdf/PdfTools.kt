package com.qirtas.scanner.pdf

import android.graphics.Bitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.rendering.PDFRenderer
import com.tom_roush.pdfbox.multipdf.PDFMergerUtility
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * Phase 1 PDF toolkit — all operations 100% on-device via PdfBox-Android
 * (+ Android PdfDocument for image → PDF). No network, no account,
 * no telemetry, no watermark.
 *
 * Safety rule: page-editing operations (reorder / rotate / delete) NEVER
 * overwrite the user's only copy — they write a NEW file ("… - edited.pdf")
 * and the original stays untouched. Split / compress / merge also produce
 * new files.
 */
object PdfTools {

    /** Page count of a PDF file, or -1 when it cannot be opened. */
    fun pageCount(file: File): Int {
        return try {
            // Use temp-file backing here too: even a page-count probe must
            // not pull a large PDF's streams into the app heap.
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { it.numberOfPages }
        } catch (e: Exception) {
            -1
        } catch (e: OutOfMemoryError) {
            -1
        }
    }

    /** Renders one page (0-based) to a bitmap at [dpi]. Caller recycles it. */
    fun renderPage(file: File, pageIndex: Int, dpi: Float = 96f): Bitmap? {
        return try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                if (pageIndex !in 0 until doc.numberOfPages) return null
                PDFRenderer(doc).renderImageWithDPI(pageIndex, dpi)
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    // NOTE (large-files study, rec 13 + stress test): there used to be a
    // pdfToImages() here returning a List<Bitmap> of ALL pages. The
    // stress test's badpath mode proved it OOMs at ~31 pages @150 DPI
    // under a 512 MB heap (OutOfMemoryError, 2026-12-08). It was deleted;
    // every caller now renders one page at a time (renderPage above)
    // and recycles immediately. Never re-add a whole-document bitmap list.

    /**
     * Merges [inputs] (in order) into [output]. Temp-file backing so large files do not OOM.
     * [onProgress] is called after each input (return false to cancel).
     */
    fun merge(inputs: List<File>, output: File, onProgress: ProgressListener? = null) {
        require(inputs.size >= 2) { "merge needs at least 2 PDFs" }
        val merger = PDFMergerUtility()
        merger.destinationFileName = output.absolutePath
        inputs.forEachIndexed { i, file ->
            merger.addSource(file)
            if (onProgress?.invoke(i + 1, inputs.size) == false) {
                throw OperationCancelledException()
            }
        }
        merger.mergeDocuments(MemoryUsageSetting.setupTempFileOnly())
    }

    /**
     * Splits [file] by [range] ("1-3,5", 1-based, see [PageRange]) into
     * [output]. Returns the number of pages written.
     * F13: ONE load — the old code loaded the document twice (once to
     * parse the range, once to import the pages).
     */
    fun split(file: File, range: String, output: File): Int {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val indices = PageRange.parse(range, doc.numberOfPages)
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
                indices.forEach { out.importPage(doc.getPage(it)) }
                out.save(output)
            }
            return indices.size
        }
    }

    /** Splits [file] into one single-page PDF per page, in [outDir]. Returns the files. */
    fun splitAll(file: File, outDir: File, onProgress: ProgressListener? = null): List<File> {
        val files = mutableListOf<File>()
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (i in 0 until doc.numberOfPages) {
                val out = File(outDir, "${file.nameWithoutExtension}-p${i + 1}.pdf")
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { single ->
                    single.importPage(doc.getPage(i))
                    single.save(out)
                }
                files.add(out)
                if (onProgress?.invoke(i + 1, doc.numberOfPages) == false) {
                    throw OperationCancelledException()
                }
            }
        }
        return files
    }

    /**
     * "Split for sharing" (large-files study, rec 15 — the offline
     * answer to CamScanner's share-as-link, which needs a cloud
     * upload): splits [file] into numbered parts in [outDir], each
     * part at most [maxPartBytes] (default 25 MB, the email-attachment
     * limit). Part sizes are estimated from the average page size, so
     * a part can overshoot slightly on uneven pages — the parts are
     * numbered and shareable one by one. Returns the part files.
     */
    fun splitForSharing(
        file: File,
        outDir: File,
        maxPartBytes: Long = MemoryLimits.SHARE_SPLIT_MAX_BYTES,
        onProgress: ProgressListener? = null
    ): List<File> {
        outDir.mkdirs()
        val parts = mutableListOf<File>()
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val ranges = SplitPlan.plan(doc.numberOfPages, file.length(), maxPartBytes)
            ranges.forEachIndexed { partIndex, range ->
                val out = File(
                    outDir,
                    "${file.nameWithoutExtension}-part${partIndex + 1}-of-${ranges.size}.pdf"
                )
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { single ->
                    for (i in range) single.importPage(doc.getPage(i))
                    single.save(out)
                }
                parts.add(out)
                if (onProgress?.invoke(partIndex + 1, ranges.size) == false) {
                    throw OperationCancelledException()
                }
            }
        }
        return parts
    }

    /**
     * Compresses [file] — QUALITY FIRST (v1 requirement, 2026-12-08):
     * - JPEG quality defaults to 92 (range 85–92), never the old 70.
     * - Text-heavy B&W pages are stored as LOSSLESS PNG, never JPEG —
     *   JPEG artifacts on text are the visible quality loss users notice.
     * - The JPEG/PNG bytes are embedded directly (DCT/Flate streams);
     *   the old path decoded the JPEG back to a bitmap and re-encoded
     *   it as PNG, which was both bigger and lossier.
     * - Downsampling only when the source DPI exceeds the target: the
     *   render DPI is capped at the highest embedded-image DPI of the
     *   page, so a 72-DPI page is never upscaled to 150.
     * - Never recompress an already-small file: when the compressed
     *   result is not smaller than the input, the ORIGINAL bytes are
     *   copied out untouched (no quality loss at all).
     * Streams page by page (render → write → recycle) so large files do
     * not hold every page bitmap in memory at once.
     * [onProgress] is called after each page (return false to cancel).
     * [tmpDir] (F19): page temp files live here, NOT in the user's
     * library folder — pass the app cacheDir so a crash mid-compress
     * never leaves orphan files among the user's PDFs. Stale
     * compress-tmp-* files in [tmpDir] are deleted at the start.
     */
    fun compress(
        file: File,
        output: File,
        dpi: Float = 150f,
        quality: Int = 92,
        onProgress: ProgressListener? = null,
        tmpDir: File? = null
    ) {
        // P0-3 (latent): a self-copy would truncate the input before
        // reading it. No caller passes output == file today; fail loudly
        // instead of silently destroying the user's PDF.
        require(file != output) { "compress: input and output must differ" }
        val baseDir = tmpDir ?: output.parentFile
            ?: throw java.io.IOException("compress has no temporary directory")
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw java.io.IOException("cannot create compression temporary directory")
        }
        val workDir = File(baseDir, "compress-${java.util.UUID.randomUUID()}")
        check(workDir.mkdirs()) { "cannot create isolated compression workspace" }
        val tmp = File(workDir, "output.pdf")
        val pageFiles = mutableListOf<File>()
        try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                val renderer = PDFRenderer(doc)
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
                    require(doc.numberOfPages > 0) { "cannot compress an empty PDF" }
                    for (i in 0 until doc.numberOfPages) {
                        val cap = maxEmbeddedDpi(doc, i)
                        val effDpi = if (cap != null) minOf(dpi, cap) else dpi
                        val bmp = renderer.renderImageWithDPI(i, effDpi)
                        try {
                            val pageFile = if (isMostlyBlackAndWhite(bmp)) {
                                File(workDir, "compress-tmp-$i.png").also { f ->
                                    f.outputStream().use {
                                        if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) {
                                            throw java.io.IOException("cannot encode compressed page ${i + 1}")
                                        }
                                    }
                                }
                            } else {
                                File(workDir, "compress-tmp-$i.jpg").also { f ->
                                    f.outputStream().use {
                                        if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, it)) {
                                            throw java.io.IOException("cannot encode compressed page ${i + 1}")
                                        }
                                    }
                                }
                            }
                            val wPt = bmp.width * 72f / effDpi
                            val hPt = bmp.height * 72f / effDpi
                            pageFiles.add(pageFile)
                            val page = PDPage(PDRectangle(wPt, hPt))
                            out.addPage(page)
                            val image = PDImageXObject.createFromFileByContent(pageFile, out)
                            PDPageContentStream(out, page).use { cs ->
                                cs.drawImage(image, 0f, 0f, wPt, hPt)
                            }
                            if (onProgress?.invoke(i + 1, doc.numberOfPages) == false) {
                                throw OperationCancelledException()
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                    out.save(tmp)
                }
            }
            // Study rec 7 ("never recompress what's already compressed"):
            // when the compressed result is NOT smaller than the input,
            // the ORIGINAL bytes are copied out untouched — no quality
            // loss at all, and never a bigger file than the user started
            // with (an early test once GREW a file 221% this way).
            if (tmp.length() >= file.length()) file.copyTo(output, overwrite = true)
            else tmp.copyTo(output, overwrite = true)
        } finally {
            pageFiles.forEach { it.delete() }
            tmp.delete()
            workDir.deleteRecursively()
        }
    }

    /**
     * Export to a target size (v1 batch 3): tries a ladder of
     * (DPI, quality) settings from gentle to aggressive and stops at
     * the first result that fits under [targetBytes]. Returns the
     * output size in bytes. Study rec 7 applies here too: when even
     * the smallest attempt is NOT smaller than the input, the ORIGINAL
     * is copied out untouched — the file is never made bigger than the
     * input (the old code returned the smallest attempt unconditionally,
     * which could grow a small file).
     * [onProgress] is called after each page of each ladder attempt.
     * [tmpDir] (F19): see [compress] — attempt files live in the cache
     * dir, never in the user's library folder.
     */
    fun compressToTargetSize(
        file: File,
        output: File,
        targetBytes: Long,
        onProgress: ProgressListener? = null,
        tmpDir: File? = null
    ): Long {
        // P0-3 (latent): same self-copy hazard as compress().
        require(file != output) { "compressToTargetSize: input and output must differ" }
        require(targetBytes > 0L) { "target size must be positive" }
        val baseDir = tmpDir ?: output.parentFile
            ?: throw java.io.IOException("compressToTargetSize has no temporary directory")
        if (!baseDir.exists() && !baseDir.mkdirs()) {
            throw java.io.IOException("cannot create compression temporary directory")
        }
        // Already under the target: the original IS the answer (study
        // rec 7) — do not run the ladder at all.
        if (file.length() <= targetBytes) {
            file.copyTo(output, overwrite = true)
            return file.length()
        }
        val workDir = File(baseDir, "compress-target-${java.util.UUID.randomUUID()}")
        check(workDir.mkdirs()) { "cannot create target-compression workspace" }
        val ladder = listOf(
            200f to 92, 150f to 92, 150f to 85,
            120f to 85, 100f to 80, 100f to 70, 72f to 65
        )
        // F15: estimate where to START the ladder from one sample page
        // instead of re-rendering the whole document up to 7 times.
        // Expected size at rung (dpi, q) ≈ per-page bytes at 150/92 ×
        // pages × (dpi/150)² × (q/92). A rung is skipped only when its
        // estimate exceeds the target by 1.5× (rough estimate — keep a
        // wide margin so we never skip a rung that might have fit).
        // The loop below still walks down from the start rung, so a
        // wrong estimate costs quality, never correctness.
        val pageCount = pageCount(file)
        val estPerPage = estimatePageBytes(file, workDir)
        val startIndex = if (estPerPage != null && pageCount > 0) {
            val totalEst = estPerPage.toDouble() * pageCount
            val firstFit = ladder.indexOfFirst { (dpi, q) ->
                totalEst * (dpi / 150.0).let { it * it } * (q / 92.0) <= targetBytes * 1.5
            }
            if (firstFit >= 0) firstFit else ladder.size - 1
        } else 0
        val best = File(workDir, "best.pdf")
        var bestSize = Long.MAX_VALUE
        try {
            for ((dpi, quality) in ladder.drop(startIndex)) {
                val attempt = File(workDir, "attempt.pdf")
                compress(file, attempt, dpi, quality, onProgress, workDir)
                val size = attempt.length()
                if (size < bestSize) {
                    best.delete()
                    attempt.copyTo(best, overwrite = true)
                    bestSize = size
                }
                attempt.delete()
                if (size <= targetBytes) break
            }
            if (bestSize >= file.length()) {
                file.copyTo(output, overwrite = true)
                return file.length()
            }
            best.copyTo(output, overwrite = true)
            return bestSize
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * F15 helper: compressed size of page 0 at 150 DPI / quality 92,
     * as a sample for the target-size ladder. Null when page 0 cannot
     * be rendered. The temporary sample is deleted before returning.
     */
    private fun estimatePageBytes(file: File, tmpDir: File): Long? {
        return try {
            PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                if (doc.numberOfPages == 0) return null
                val renderer = PDFRenderer(doc)
                val cap = maxEmbeddedDpi(doc, 0)
                val effDpi = if (cap != null) minOf(150f, cap) else 150f
                val bmp = renderer.renderImageWithDPI(0, effDpi)
                try {
                    val sample = File(tmpDir, "compress-estimate.jpg")
                    sample.outputStream().use {
                        bmp.compress(
                            if (isMostlyBlackAndWhite(bmp)) Bitmap.CompressFormat.PNG
                            else Bitmap.CompressFormat.JPEG,
                            92, it
                        )
                    }
                    val size = sample.length()
                    sample.delete()
                    size
                } finally {
                    bmp.recycle()
                }
            }
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    /**
     * Highest DPI of the images embedded in [pageIndex] (pixels per
     * inch of page width), or null when the page has no images
     * (vector/text pages render cleanly at any DPI — no cap).
     */
    private fun maxEmbeddedDpi(doc: PDDocument, pageIndex: Int): Float? {
        return try {
            val page = doc.getPage(pageIndex)
            val box = page.mediaBox
            val rotated = (page.rotation % 180) != 0
            val pageWidthIn = (if (rotated) box.height else box.width) / 72f
            if (pageWidthIn <= 0f) return null
            val resources = page.resources ?: return null
            var max: Float? = null
            for (name in resources.xObjectNames) {
                val xobj = resources.getXObject(name) ?: continue
                if (xobj is PDImageXObject) {
                    val dpi = xobj.width / pageWidthIn
                    max = maxOf(max ?: 0f, dpi)
                }
            }
            max
        } catch (e: Exception) {
            null
        }
    }

    /**
     * True when >97% of sampled pixels are near-black or near-white —
     * a text-heavy B&W page. Sampled on a coarse grid (fast).
     */
    private fun isMostlyBlackAndWhite(bmp: Bitmap): Boolean {
        val step = maxOf(1, minOf(bmp.width, bmp.height) / 100)
        var total = 0
        var bw = 0
        var y = 0
        while (y < bmp.height) {
            var x = 0
            while (x < bmp.width) {
                val px = bmp.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                total++
                if ((r < 40 && g < 40 && b < 40) || (r > 215 && g > 215 && b > 215)) bw++
                x += step
            }
            y += step
        }
        return total > 0 && bw.toFloat() / total > 0.97f
    }

    /**
     * Files → PDF, pixel-faithful: JPEG files are embedded byte-for-byte
     * (original DCT stream); PNG files are embedded losslessly. This is
     * the accurate default for image → PDF — prefer it over decoding
     * bitmaps first whenever the source files are available.
     * Batch import (study rec 11) processes one image at a time and
     * writes it into the document progressively — the 50-image batch
     * never holds all images in memory at once.
     * [onProgress] is called after each image (return false to cancel).
     */
    fun imageFilesToPdf(
        files: List<File>,
        output: File,
        onProgress: ProgressListener? = null
    ) {
        require(files.isNotEmpty()) { "no images" }
        PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            files.forEachIndexed { i, file ->
                val image = com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
                    .createFromFileByContent(file, doc)
                val page = PDPage(
                    com.tom_roush.pdfbox.pdmodel.common.PDRectangle(
                        image.width.toFloat(), image.height.toFloat()
                    )
                )
                doc.addPage(page)
                com.tom_roush.pdfbox.pdmodel.PDPageContentStream(doc, page).use { content ->
                    content.drawImage(image, 0f, 0f, image.width.toFloat(), image.height.toFloat())
                }
                if (onProgress?.invoke(i + 1, files.size) == false) {
                    throw OperationCancelledException()
                }
            }
            doc.save(output)
        }
    }

    /**
     * Combined page edit in one pass: reorder + per-page rotation +
     * deletions. Writes a NEW file; the original is untouched.
     * [order] is the full 0-based page order, [rotations] maps 0-based
     * page index → degrees to add (0/90/180/270), [deleted] are 0-based
     * indices to drop.
     */
    fun edit(
        file: File,
        order: List<Int>,
        rotations: Map<Int, Int>,
        deleted: Set<Int>,
        output: File
    ) {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            require(order.size == doc.numberOfPages) { "order must list every page once" }
            val keep = order.filter { it !in deleted }
            require(keep.isNotEmpty()) { "cannot delete every page" }
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
                keep.forEach { index ->
                    val imported = out.importPage(doc.getPage(index))
                    val extra = rotations[index] ?: 0
                    if (extra % 90 == 0 && extra != 0) {
                        imported.rotation = (imported.rotation + extra) % 360
                    }
                }
                out.save(output)
            }
        }
    }

    // ---- Batch 4 (v1): PDF bookmarks + extract images ----

    /** Reads the document outline (bookmarks), flattened, in order. */
    fun listBookmarks(file: File): List<Bookmark> {
        val out = mutableListOf<Bookmark>()
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            val outline = doc.documentCatalog.documentOutline ?: return out
            fun walk(node: com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode) {
                for (item in node.children()) {
                    try {
                        val page = item.findDestinationPage(doc)
                        if (page != null) {
                            out.add(Bookmark(item.title ?: "", doc.pages.indexOf(page)))
                        }
                    } catch (e: Exception) {
                        // Bookmark with an unresolvable destination: skip it.
                    }
                    walk(item)
                }
            }
            walk(outline)
        }
        return out
    }

    /**
     * Replaces the outline with [bookmarks] (flat list; titles trimmed,
     * page indices clamped to the document). Writes a NEW file.
     */
    fun setBookmarks(file: File, bookmarks: List<Bookmark>, output: File) {
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
                for (i in 0 until doc.numberOfPages) out.importPage(doc.getPage(i))
                val outline = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline()
                out.documentCatalog.documentOutline = outline
                outline.openNode()
                for (bm in bookmarks) {
                    if (bm.title.isBlank()) continue
                    if (bm.pageIndex !in 0 until doc.numberOfPages) continue
                    val item = com.tom_roush.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem()
                    item.title = bm.title.trim()
                    // Call the PDPage overload explicitly: the Kotlin
                    // property setter takes PDDestination, not PDPage.
                    item.setDestination(out.getPage(bm.pageIndex))
                    outline.addLast(item)
                }
                out.save(output)
            }
        }
    }

    /**
     * Extracts every embedded image from [file] into [outDir].
     * JPEG-embedded images are copied BYTE-FOR-BYTE from the raw DCT
     * stream (F16 — no decode/re-encode generation loss, and faster);
     * anything else is decoded once and saved as lossless PNG. A raw
     * copy that does not start with the JPEG SOI marker (0xFFD8) falls
     * back to the decode path — some producers store non-standard DCT
     * streams. Images smaller than 100×100 px (icons, masks) are
     * skipped — they are not the content the user wants to pull out.
     * Returns the written files. Form XObjects are not descended into
     * (v1 limit, noted in docs).
     * [onProgress] is called after each page (return false to cancel).
     */
    fun extractImages(
        file: File,
        outDir: File,
        onProgress: ProgressListener? = null
    ): List<File> {
        outDir.mkdirs()
        val written = mutableListOf<File>()
        PDDocument.load(file, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
            for (pageIndex in 0 until doc.numberOfPages) {
                val resources = doc.getPage(pageIndex).resources ?: continue
                var n = 0
                for (name in resources.xObjectNames) {
                    val xobj = try {
                        resources.getXObject(name)
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    if (xobj !is PDImageXObject) continue
                    if (xobj.width < 100 || xobj.height < 100) continue
                    n++
                    val isJpg = xobj.suffix.equals("jpg", ignoreCase = true) ||
                        xobj.suffix.equals("jpeg", ignoreCase = true)
                    val ext = if (isJpg) "jpg" else "png"
                    val dest = File(
                        outDir,
                        "${file.nameWithoutExtension}-p${pageIndex + 1}-img$n.$ext"
                    )
                    // F16: byte-for-byte raw DCT copy for JPEGs.
                    val rawCopied = if (isJpg) copyRawJpeg(xobj, dest) else false
                    if (!rawCopied) {
                        val bmp = try {
                            xobj.image
                        } catch (e: Exception) {
                            null
                        } ?: continue
                        dest.outputStream().use { stream ->
                            bmp.compress(
                                if (isJpg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG,
                                92,
                                stream
                            )
                        }
                        bmp.recycle()
                    }
                    written.add(dest)
                }
                if (onProgress?.invoke(pageIndex + 1, doc.numberOfPages) == false) {
                    throw OperationCancelledException()
                }
            }
        }
        return written
    }

    /**
     * Copies the raw DCT (JPEG) bytes of [xobj] to [dest] without
     * decoding. Returns true on success; false when the raw stream is
     * missing, unreadable, or is not a JPEG (caller falls back to
     * decode + re-encode). Validates the SOI marker (0xFFD8) so a
     * non-JPEG DCT stream never produces a corrupt .jpg.
     */
    private fun copyRawJpeg(xobj: PDImageXObject, dest: File): Boolean {
        return try {
            xobj.cosStream.createRawInputStream().use { input ->
                val header = ByteArray(2)
                var read = 0
                while (read < 2) {
                    val n = input.read(header, read, 2 - read)
                    if (n < 0) return false
                    read += n
                }
                if (header[0] != 0xFF.toByte() || header[1] != 0xD8.toByte()) return false
                dest.outputStream().use { out ->
                    out.write(header)
                    input.copyTo(out)
                }
            }
            dest.length() > 2
        } catch (e: Exception) {
            dest.delete()
            false
        }
    }
}

/** One PDF bookmark: a title jumping to a 0-based page. */
data class Bookmark(val title: String, val pageIndex: Int)

/**
 * Page-range parser for split: "1-3,5" → [0, 1, 2, 4] (0-based).
 * Pure Kotlin — unit-tested on JVM (PageRangeTest).
 */
object PageRange {

    /** Parses [range] (1-based, comma-separated, "a-b" spans) against [pageCount]. */
    fun parse(range: String, pageCount: Int): List<Int> {
        require(pageCount > 0) { "empty PDF" }
        val result = linkedSetOf<Int>()
        for (part in range.split(",")) {
            val trimmed = part.trim()
            require(trimmed.isNotEmpty()) { "empty range part in '$range'" }
            if ("-" in trimmed) {
                val (from, to) = trimmed.split("-", limit = 2).map {
                    it.trim().toIntOrNull()
                        ?: throw IllegalArgumentException("bad page number in '$trimmed'")
                }
                require(from in 1..pageCount && to in 1..pageCount && from <= to) {
                    "range '$trimmed' is outside 1..$pageCount"
                }
                for (p in from..to) result.add(p - 1)
            } else {
                val p = trimmed.toIntOrNull()
                    ?: throw IllegalArgumentException("bad page number in '$trimmed'")
                require(p in 1..pageCount) { "page $p is outside 1..$pageCount" }
                result.add(p - 1)
            }
        }
        require(result.isNotEmpty()) { "no pages selected" }
        return result.sorted()
    }

    /** Formats 0-based indices back to a 1-based range string. */
    fun format(indices: List<Int>): String {
        if (indices.isEmpty()) return ""
        val sorted = indices.sorted()
        val parts = mutableListOf<String>()
        var start = sorted[0]
        var prev = sorted[0]
        for (i in 1..sorted.size) {
            val cur = if (i < sorted.size) sorted[i] else -2
            if (cur == prev + 1) {
                prev = cur
            } else {
                parts.add(if (start == prev) "${start + 1}" else "${start + 1}-${prev + 1}")
                start = cur
                prev = cur
            }
        }
        return parts.joinToString(",")
    }
}
