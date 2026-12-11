package com.qirtas.scanner.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.qirtas.scanner.OcrEnginePref
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.data.DatabaseProvider
import com.qirtas.scanner.data.Document
import com.qirtas.scanner.data.DocumentTagCrossRef
import com.qirtas.scanner.data.Expense
import com.qirtas.scanner.data.Folder
import com.qirtas.scanner.data.Page
import com.qirtas.scanner.data.Tag
import com.qirtas.scanner.pdf.LongOperation
import com.qirtas.scanner.pdf.OperationCancelledException
import com.qirtas.scanner.scan.FilterPipeline
import com.qirtas.scanner.scan.ScanPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

class ScannerViewModel(app: Application) : AndroidViewModel(app) {

    private val dao = DatabaseProvider.get(app).dao()
    private val docsDir = File(app.filesDir, "documents").apply { mkdirs() }

    private val _documents = MutableStateFlow<List<Document>>(emptyList())
    val documents: StateFlow<List<Document>> = _documents

    private val _folders = MutableStateFlow<List<Folder>>(emptyList())
    val folders: StateFlow<List<Folder>> = _folders

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    /** Null = all folders; otherwise only documents in that folder. */
    private val _folderFilter = MutableStateFlow<Long?>(null)
    val folderFilter: StateFlow<Long?> = _folderFilter

    // ---- Long operations: progress + cancel (large-files study, rec 8) ----
    // Same pattern as PdfViewModel: chunked OCR and PDF export report
    // here; MainActivity shows one progress dialog with Cancel.
    private val _operation = MutableStateFlow<LongOperation?>(null)
    val operation: StateFlow<LongOperation?> = _operation

    private val _notice = MutableStateFlow<String?>(null)

    fun consumeNotice(): String? {
        val n = _notice.value
        _notice.value = null
        return n
    }

    private val cancelRequested = AtomicBoolean(false)

    /** Cancels the in-flight chunked OCR / export. */
    fun cancelOperation() {
        cancelRequested.set(true)
    }

    override fun onCleared() {
        // F11: the lazily created OCR engines hold native sessions
        // (ONNX sessions, TessBaseAPI) — close them with the ViewModel
        // instead of leaking them for the whole process lifetime.
        try { paddleEngine?.close() } catch (e: Exception) { /* best effort */ }
        try { tesseractEngine?.close() } catch (e: Exception) { /* best effort */ }
        super.onCleared()
    }

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            _folders.value = dao.allFolders()
            val q = _query.value
            val folder = _folderFilter.value
            _documents.value = if (q.isBlank()) {
                if (folder == null) dao.allDocuments() else dao.documentsInFolder(folder)
            } else {
                // Search covers title + page OCR text + tag names (DAO).
                val found = dao.search(q)
                if (folder == null) found else found.filter { it.folderId == folder }
            }
        }
    }

    fun setQuery(q: String) {
        _query.value = q
        refresh()
    }

    fun setFolderFilter(folderId: Long?) {
        _folderFilter.value = folderId
        refresh()
    }

    // ---- Folders + tags (v1) ----

    fun createFolder(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            if (dao.allFolders().any { it.name.equals(clean, ignoreCase = true) }) return@launch
            dao.insertFolder(Folder(name = clean))
            refresh()
        }
    }

    fun deleteFolder(folder: Folder) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.allDocuments().filter { it.folderId == folder.id }.forEach {
                dao.updateDocument(it.copy(folderId = null))
            }
            dao.deleteFolder(folder.id)
            if (_folderFilter.value == folder.id) _folderFilter.value = null
            refresh()
        }
    }

    fun setDocumentFolder(docId: Long, folderId: Long?) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.document(docId)?.let {
                dao.updateDocument(it.copy(folderId = folderId, updatedAt = System.currentTimeMillis()))
            }
            refresh()
        }
    }

    suspend fun tagsOf(docId: Long): List<Tag> = withContext(Dispatchers.IO) {
        dao.tagsOf(docId)
    }

    fun addTag(docId: Long, name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val existing = dao.tagByName(clean)
                ?: dao.insertTag(Tag(name = clean)).let { dao.tagByName(clean) }!!
            if (dao.tagsOf(docId).any { it.id == existing.id }) return@launch
            dao.insertCrossRef(DocumentTagCrossRef(docId, existing.id))
        }
    }

    fun removeTag(docId: Long, tag: Tag) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteCrossRef(docId, tag.id)
            // Drop the tag row itself when no document uses it any more.
            if (dao.countCrossRefsForTag(tag.id) == 0) dao.deleteTag(tag.id)
        }
    }

    /** Stores the ready preset chosen in Review; its DPI is used at PDF export. */
    fun setScanPreset(docId: Long, preset: com.qirtas.scanner.scan.ScanPreset) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.document(docId)?.let {
                dao.updateDocument(
                    it.copy(
                        scanPreset = preset.name,
                        exportDpi = preset.dpi,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    // ---- Smart receipt mode: expenses (v1) ----

    private val _expenses = MutableStateFlow<List<Expense>>(emptyList())
    val expenses: StateFlow<List<Expense>> = _expenses

    fun refreshExpenses() {
        viewModelScope.launch(Dispatchers.IO) {
            _expenses.value = dao.allExpenses()
        }
    }

    /** Parses [ocrText] as a receipt and saves the expense. Null when no amount was found. */
    suspend fun addExpenseFromReceipt(docId: Long, ocrText: String): Expense? =
        withContext(Dispatchers.IO) {
            val parsed = com.qirtas.scanner.receipt.ReceiptParser.parse(ocrText)
            val amount = parsed.amount ?: return@withContext null
            val expense = Expense(
                docId = docId,
                storeName = parsed.storeName ?: "",
                amount = amount,
                currency = parsed.currency ?: "EGP",
                date = parsed.date ?: ""
            )
            val id = dao.insertExpense(expense)
            refreshExpenses()
            expense.copy(id = id)
        }

    fun deleteExpense(expense: Expense) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deleteExpense(expense.id)
            refreshExpenses()
        }
    }

    private fun isDecodableImage(file: File): Boolean {
        if (!file.isFile || file.length() == 0L) return false
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth > 0 && options.outHeight > 0
    }

    private fun copyUriToStagedImage(uri: Uri, stagedFile: File): Boolean {
        return try {
            val input = getApplication<Application>().contentResolver.openInputStream(uri)
                ?: return false
            input.use { source -> FileOutputStream(stagedFile).use { source.copyTo(it) } }
            isDecodableImage(stagedFile)
        } catch (e: kotlinx.coroutines.CancellationException) {
            stagedFile.delete()
            throw e
        } catch (e: Exception) {
            stagedFile.delete()
            false
        }
    }

    /** Creates a document from a captured photo only after the image is safely staged. */
    suspend fun addCapturedPhoto(photoFile: File, presetName: String = FilterPipeline.FilterPreset.AS_CAPTURED.name): Long =
        withContext(Dispatchers.IO) {
            val staged = File(docsDir, "capture-${java.util.UUID.randomUUID()}.tmp")
            var docId: Long? = null
            var pageFile: File? = null
            try {
                photoFile.copyTo(staged, overwrite = true)
                if (!isDecodableImage(staged)) throw IOException("captured image is invalid")
                val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date())
                val insertedDocId = dao.insertDocument(Document(title = "Scan $date"))
                docId = insertedDocId
                val target = File(docsDir, "doc_${insertedDocId}_p0.jpg")
                pageFile = target
                if (!staged.renameTo(target)) {
                    staged.copyTo(target, overwrite = true)
                    staged.delete()
                }
                val pageId = dao.insertPage(
                    Page(docId = insertedDocId, orderIndex = 0, imagePath = target.name, filter = presetName)
                )
                refresh()
                pageId
            } catch (e: Throwable) {
                staged.delete()
                pageFile?.delete()
                docId?.let { id -> try { dao.deleteDocument(id) } catch (_: Exception) { } }
                throw e
            } finally {
                staged.delete()
            }
        }

    /**
     * Creates ONE document from valid gallery images. Files are staged
     * before the Room document is inserted, so a failed picker/copy cannot
     * leave an empty document or a truncated page in the library.
     */
    suspend fun importImageUris(uris: List<Uri>): List<Long> =
        withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val stagedFiles = mutableListOf<File>()
            try {
                for (uri in uris) {
                    val staged = File(docsDir, "import-${java.util.UUID.randomUUID()}.tmp")
                    if (copyUriToStagedImage(uri, staged)) stagedFiles.add(staged)
                    else staged.delete()
                }
                if (stagedFiles.isEmpty()) return@withContext emptyList()

                val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                    .format(java.util.Date())
                val docId = dao.insertDocument(
                    Document(title = app.getString(R.string.imported_images_title, date))
                )
                val pageFiles = mutableListOf<File>()
                val ids = mutableListOf<Long>()
                try {
                    stagedFiles.forEachIndexed { index, staged ->
                        val target = File(docsDir, "doc_${docId}_p$index.jpg")
                        pageFiles.add(target)
                        if (!staged.renameTo(target)) {
                            staged.copyTo(target, overwrite = true)
                            staged.delete()
                        }
                        ids += dao.insertPage(
                            Page(
                                docId = docId,
                                orderIndex = index,
                                imagePath = target.name,
                                filter = FilterPipeline.FilterPreset.AS_CAPTURED.name
                            )
                        )
                    }
                } catch (e: Throwable) {
                    pageFiles.forEach { it.delete() }
                    try { dao.deleteDocument(docId) } catch (_: Exception) { }
                    throw e
                }
                refresh()
                ids
            } finally {
                stagedFiles.forEach { it.delete() }
            }
        }

    /**
     * Review queue: after picking N images, the Review screen is opened
     * for the first page; each Done/Retake pops the next page until the
     * queue is empty, then the flow returns to the Scans tab.
     */
    private val reviewQueue = ArrayDeque<Long>()
    fun queueReviews(ids: List<Long>) {
        reviewQueue.clear()
        reviewQueue.addAll(ids)
    }
    fun popNextReview(): Long? = reviewQueue.removeFirstOrNull()

    /** Imports images and queues them for Review. Returns the first queued
     *  review id, or null if nothing was imported. */
    suspend fun importImagesForReview(uris: List<Uri>): Long? {
        val ids = importImageUris(uris)
        if (ids.isEmpty()) return null
        queueReviews(ids)
        return popNextReview()
    }

    /**
     * P0-8: Review-screen workbench state, hoisted here so rotation
     * (which recreates the Activity + composition) does not wipe
     * manually dragged corners, the chosen preset, or slider tweaks.
     * Bitmaps stay in the screen and are re-derived from the page file
     * + these values on recreation. Plain vars (not StateFlow) — the
     * screen reads/writes them, they never drive recomposition.
     * Corners are 8 floats: x0,y0,x1,y1,x2,y2,x3,y3.
     */
    var reviewPageId: Long? = null
    var reviewCorners: List<Float>? = null
    var reviewScanPreset: ScanPreset = ScanPreset.DOCUMENT
    var reviewPreset: FilterPipeline.FilterPreset = ScanPreset.DOCUMENT.filter
    var reviewControls: FilterPipeline.FilterControls = FilterPipeline.FilterControls()

    // F14: direct row lookup (was pagesOfAll() + linear scan per call).
    suspend fun pageById(id: Long): Page? = withContext(Dispatchers.IO) {
        dao.page(id)
    }

    suspend fun documentById(id: Long): Document? = withContext(Dispatchers.IO) {
        dao.document(id)
    }

    suspend fun pagesOf(docId: Long): List<Page> = withContext(Dispatchers.IO) {
        dao.pagesOf(docId)
    }

    // ---- OCR (PaddleOCR primary, Tesseract fallback — restored
    // 2026-12-08 21:29 after a mistaken one-engine simplification:
    // the user meant the TTS engine, not the OCR engines) ----

    private var paddleEngine: com.qirtas.scanner.ocr.OcrEngine? = null
    private var tesseractEngine: com.qirtas.scanner.ocr.OcrEngine? = null
    /** F11: serializes Tesseract calls — one shared TessBaseAPI. */
    private val tesseractMutex = Mutex()

    private fun paddle(): com.qirtas.scanner.ocr.OcrEngine =
        paddleEngine ?: run {
            com.qirtas.scanner.ocr.PaddleOcrEngine(getApplication()).also { paddleEngine = it }
        }

    private fun tesseract(): com.qirtas.scanner.ocr.TesseractOcrEngine =
        (tesseractEngine as? com.qirtas.scanner.ocr.TesseractOcrEngine)
            ?: com.qirtas.scanner.ocr.TesseractOcrEngine(getApplication()).also { tesseractEngine = it }

    /**
     * Runs OCR on a page and stores the text. Returns null when the OCR
     * models are not installed yet (assets/ocr + assets/tessdata).
     * On the FIRST page, an auto-generated document title is replaced
     * by the OCR-detected title (v1 auto-naming).
     * F11: the decoded bitmap is recycled in `finally` (it used to
     * leak — 48 MB per 12MP page, GC only). F10: decoded bounded to
     * 2048 px longest side (PaddleOCR downscales to 960 internally;
     * Tesseract does not need more than 2048 px for printed text).
     */
    suspend fun runOcr(page: Page): com.qirtas.scanner.ocr.OcrResult? =
        withContext(Dispatchers.Default) {
            val bitmap = loadBitmap(pageFile(page), maxSide = 2048) ?: return@withContext null
            try {
                val result = runOcrOnBitmap(bitmap)
                if (result != null) {
                    dao.updatePage(page.copy(ocrText = result.text, ocrDone = true))
                    maybeAutoRename(page, result.text)
                }
                result
            } finally {
                bitmap.recycle()
            }
        }

    /**
     * Chunked OCR (large-files study, rec 10): OCRs every page of the
     * document one at a time, saving each page's text to Room the
     * moment it is done — if the app dies on page 150, pages 1–149 are
     * already saved. Pages already OCR'd are SKIPPED, so re-running
     * after an interruption resumes instead of starting over. Reports
     * progress (page X of Y) and is cancellable. Returns how many pages
     * were newly OCR'd (0 when everything was already done).
     */
    suspend fun runOcrAll(docId: Long): Int = withContext(Dispatchers.Default) {
        val pages = dao.pagesOf(docId)
        if (pages.isEmpty()) return@withContext 0
        cancelRequested.set(false)
        var done = 0
        try {
            pages.forEachIndexed { i, page ->
                _operation.value = LongOperation(
                    R.string.operation_ocr, i + 1, pages.size, LongOperation.Source.SCAN
                )
                if (cancelRequested.get()) throw OperationCancelledException()
                if (page.ocrDone) return@forEachIndexed
                if (runOcr(page) != null) done++
            }
        } catch (e: OperationCancelledException) {
            _notice.value = getApplication<Application>().getString(R.string.operation_cancelled)
        } finally {
            _operation.value = null
        }
        refresh()
        done
    }

    private suspend fun maybeAutoRename(page: Page, ocrText: String) {
        if (page.orderIndex != 0) return
        val doc = dao.document(page.docId) ?: return
        if (!isAutoTitle(doc.title)) return
        val title = deriveTitle(ocrText) ?: return
        dao.updateDocument(doc.copy(title = title, updatedAt = System.currentTimeMillis()))
        refresh()
    }

    /** Titles we generated ("Scan 2026-…", "Imported images 2026-…") may be replaced by OCR. */
    fun isAutoTitle(title: String): Boolean {
        val importedPrefix = getApplication<Application>()
            .getString(R.string.imported_images_title, "").trim()
        return title.startsWith("Scan ") || title.startsWith(importedPrefix)
    }

    /** First meaningful OCR line as a title: letters first, max 40 chars. Null when nothing usable. */
    fun deriveTitle(ocrText: String): String? {
        for (raw in ocrText.lines()) {
            val line = raw.trim().trimStart { !it.isLetterOrDigit() }.trimEnd { !it.isLetterOrDigit() }
            if (line.length < 3) continue
            if (line.count { it.isLetter() } < 3) continue
            return line.take(40).trim()
        }
        return null
    }

    /**
     * Runs OCR on a bitmap, honoring the user's engine switch
     * (OcrEnginePref): AUTO = PaddleOCR first, Tesseract fallback;
     * PADDLEOCR / TESSERACT force one engine. Null when the models
     * are unavailable.
     * F11: the old code latched `ocrUnavailable = true` FOREVER on any
     * single failure (including a transient OOM on one big page),
     * killing OCR for the rest of the session. A failure now fails
     * only this page — the next page tries again. Tesseract calls are
     * serialized with a mutex: the engine holds one TessBaseAPI
     * instance per language (cached, pattern 7), and two concurrent
     * calls corrupt its state.
     */
    suspend fun runOcrOnBitmap(bitmap: Bitmap): com.qirtas.scanner.ocr.OcrResult? =
        withContext(Dispatchers.Default) {
            val mode = OcrEnginePref.getMode(getApplication())
            try {
                when (mode) {
                    OcrEnginePref.Mode.PADDLEOCR -> paddle().recognize(bitmap)
                    OcrEnginePref.Mode.TESSERACT -> tesseractMutex.withLock {
                        tesseract().recognize(bitmap)
                    }
                    OcrEnginePref.Mode.AUTO -> try {
                        paddle().recognize(bitmap)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // PaddleOCR unavailable (models missing?) — try Tesseract.
                        tesseractMutex.withLock { tesseract().recognize(bitmap) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                com.qirtas.scanner.diagnostics.Crumbs.mark("ocr.oom mode=$mode")
                null
            } catch (e: Exception) {
                null
            }
        }

    /**
     * Auto-rotate (v1 batch 3): detects the page orientation from its
     * text (Tesseract OSD) and rotates the stored page image when it is
     * sideways/upside-down. Returns the degrees applied (0 = already
     * upright, or detection failed). The caller reloads the page.
     */
    suspend fun autoRotatePage(page: Page): Int = withContext(Dispatchers.Default) {
        // F10: OSD orientation detection works fine downscaled.
        val bmp = loadBitmap(pageFile(page), maxSide = 1024) ?: return@withContext 0
        val degrees = try {
            tesseractMutex.withLock { tesseract().detectOrientationDegrees(bmp) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            bmp.recycle()
            throw e
        } catch (e: OutOfMemoryError) {
            bmp.recycle()
            com.qirtas.scanner.diagnostics.Crumbs.mark("ocr.orientation.oom")
            return@withContext 0
        } catch (e: Exception) {
            0
        }
        if (degrees == 0) {
            bmp.recycle()
            return@withContext 0
        }
        val matrix = android.graphics.Matrix().apply { postRotate(degrees.toFloat()) }
        val rotated = try {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        } catch (e: OutOfMemoryError) {
            bmp.recycle()
            com.qirtas.scanner.diagnostics.Crumbs.mark("ocr.orientation.rotate.oom")
            return@withContext 0
        }
        bmp.recycle()
        // P0-3: atomic replace — a crash mid-write must not destroy the
        // only copy of this scanned page.
        val written = try {
            withContext(Dispatchers.IO) { writeJpegAtomically(rotated, pageFile(page)) }
        } finally {
            if (!rotated.isRecycled) rotated.recycle()
        }
        if (!written) return@withContext 0
        degrees
    }

    // ---- Export ----

    /** Exports the document as a watermark-free PDF into Downloads/Qirtas. Returns the file name or null.
     *  When [stamp] is true and a saved signature exists, the default
     *  signature is stamped at the bottom of every page first.
     *  STREAMING (F1/F20): pages are decoded one at a time from their
     *  files, drawn, and recycled — the old code loaded EVERY full-res
     *  page bitmap into one list (~2.4 GB for 50 12MP pages) and only
     *  recycled on the success path. Progress + cancel included. */
    private suspend fun buildPdfExportFile(
        docId: Long,
        password: String?,
        stamp: Boolean
    ): Pair<File, String>? {
        val app = getApplication<Application>()
        val doc = dao.document(docId) ?: return null
        val pages = dao.pagesOf(docId)
        if (pages.isEmpty()) return null
        val pageFiles = pages.map { pageFile(it) }
        if (pageFiles.any { !it.isFile || it.length() == 0L }) return null
        val ocrTexts = pages.map { it.ocrText }
        val suffix = System.nanoTime()
        val tmp = File(app.cacheDir, "export_${docId}_$suffix.pdf")
        var stamped: File? = null
        var finalFile: File? = null
        var succeeded = false
        cancelRequested.set(false)
        try {
            com.qirtas.scanner.pdf.PdfExporter.exportPdfFromFiles(
                pageFiles, tmp, ocrTexts, dpi = doc.exportDpi
            ) { done, total ->
                _operation.value = LongOperation(
                    R.string.operation_exporting_pdf, done, total, LongOperation.Source.SCAN
                )
                !cancelRequested.get()
            }

            val stampedFile = if (stamp) {
                val signature = SignatureStampManager.loadDefaultSignature(app)
                if (signature != null) {
                    val out = File(app.cacheDir, "export_${docId}_${suffix}_stamped.pdf")
                    stamped = out
                    try {
                        com.qirtas.scanner.pdf.PdfAnnotations.stampAllPages(
                            tmp, signature,
                            SignatureStampManager.getPosition(app),
                            SignatureStampManager.getWidthPt(app),
                            out
                        )
                        out
                    } finally {
                        if (!signature.isRecycled) signature.recycle()
                    }
                } else tmp
            } else tmp
            stamped = stampedFile

            val finalOutput = if (password.isNullOrBlank()) stampedFile else {
                val protectedFile = File(app.cacheDir, "export_${docId}_${suffix}_protected.pdf")
                finalFile = protectedFile
                com.qirtas.scanner.pdf.PdfSecurity.protectPdf(stampedFile, protectedFile, password)
                protectedFile
            }
            finalFile = finalOutput
            val safeTitle = doc.title.replace(Regex("[/\\:*?\"<>|]"), "_").trim()
                .ifBlank { "Qirtas" }
            val fileName = "$safeTitle.pdf"
            succeeded = true
            finalOutput to fileName
        } catch (e: OperationCancelledException) {
            _notice.value = app.getString(R.string.operation_cancelled)
            null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            _notice.value = app.getString(R.string.pdf_corrupt)
            null
        } catch (e: Exception) {
            _notice.value = app.getString(R.string.pdf_corrupt)
            null
        } finally {
            _operation.value = null
            if (!succeeded) {
                tmp.delete()
                stamped?.takeIf { it != tmp }?.delete()
                finalFile?.takeIf { it != tmp && it != stamped }?.delete()
            } else {
                tmp.takeIf { it != finalFile }?.delete()
                stamped?.takeIf { it != finalFile && it != tmp }?.delete()
            }
        }
    }

    suspend fun exportPdfToDownloads(docId: Long, password: String? = null, stamp: Boolean = false): String? =
        withContext(Dispatchers.IO) {
            val built = buildPdfExportFile(docId, password, stamp) ?: return@withContext null
            val (file, fileName) = built
            val app = getApplication<Application>()
            try {
                val saved = com.qirtas.scanner.storage.PublicMediaWriter.write(
                    app,
                    fileName,
                    "application/pdf",
                    "Download/Qirtas",
                    android.net.Uri.parse("content://media/external/downloads")
                ) { output -> file.inputStream().use { it.copyTo(output) } }
                if (saved) fileName else null
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _notice.value = app.getString(R.string.pdf_corrupt)
                null
            } finally {
                file.delete()
            }
        }

    /** Creates a cache PDF specifically for ACTION_SEND; it is retained until a later cleanup pass. */
    suspend fun exportPdfForSharing(docId: Long, password: String? = null, stamp: Boolean = false): File? =
        withContext(Dispatchers.IO) {
            val built = buildPdfExportFile(docId, password, stamp) ?: return@withContext null
            val (file, _) = built
            val app = getApplication<Application>()
            val cutoff = System.currentTimeMillis() - 24L * 60L * 60L * 1000L
            app.cacheDir.listFiles { candidate ->
                candidate.name.startsWith("qirtas-share-") && candidate.lastModified() < cutoff
            }?.forEach { it.delete() }
            val shareFile = File(app.cacheDir, "qirtas-share-${docId}-${System.nanoTime()}.pdf")
            try {
                if (!file.renameTo(shareFile)) file.copyTo(shareFile, overwrite = true)
                if (!shareFile.isFile || shareFile.length() == 0L) throw IOException("share PDF is empty")
                shareFile
            } catch (e: Exception) {
                shareFile.delete()
                null
            } finally {
                file.delete()
            }
        }

    /** Local backup (v1): one zip with manifest + page images + PDFs + expenses.
     * Destination follows [com.qirtas.scanner.backup.BackupPrefs]: the app's
     * own "backup" folder by default, or a user-chosen folder (SAF). */
    suspend fun exportBackup(pdfsDir: File): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val tmp = File(app.cacheDir, "qirtas-backup-${System.nanoTime()}.zip")
        try {
            val result = com.qirtas.scanner.backup.BackupExporter.exportBackup(dao, docsDir, pdfsDir, tmp)
            val fileName = "qirtas-backup-${java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())}.zip"
            val written = writeBackupToDestination(app, tmp, fileName)
            if (!written) return@withContext null
            "$fileName (${result.documents} docs, ${result.pdfs} PDFs, ${result.expenses} expenses)"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } finally {
            tmp.delete()
        }
    }

    /** Writes the finished zip to the chosen destination. True on success. */
    private fun writeBackupToDestination(app: Application, tmp: File, fileName: String): Boolean {
        val prefs = com.qirtas.scanner.backup.BackupPrefs
        // Custom folder first (falls through to the app folder on any failure).
        if (prefs.getMode(app) == com.qirtas.scanner.backup.BackupPrefs.Mode.CUSTOM_FOLDER) {
            val treeUri = prefs.getTreeUri(app)
            if (treeUri != null) {
                try {
                    val parentUri = android.provider.DocumentsContract.buildDocumentUriUsingTree(
                        treeUri,
                        android.provider.DocumentsContract.getTreeDocumentId(treeUri)
                    )
                    val docUri = android.provider.DocumentsContract.createDocument(
                        app.contentResolver, parentUri, "application/zip", fileName
                    )
                    if (docUri != null) {
                        try {
                            val output = app.contentResolver.openOutputStream(docUri)
                                ?: throw IOException("cannot open custom backup destination")
                            output.use { out -> tmp.inputStream().use { it.copyTo(out) } }
                            return true
                        } catch (e: Exception) {
                            try { android.provider.DocumentsContract.deleteDocument(app.contentResolver, docUri) }
                            catch (_: Exception) { }
                            throw e
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("Backup", "Custom backup folder failed, falling back to app folder", e)
                }
            }
        }
        // App folder: <external app files>/backup/ (visible in the Files app),
        // internal filesDir/backup/ when external storage is unavailable.
        val dir = app.getExternalFilesDir("backup")
            ?: File(app.filesDir, "backup")
        val staged = File(dir, "$fileName.tmp-${System.nanoTime()}")
        return try {
            if (!dir.exists() && !dir.mkdirs()) throw IOException("cannot create backup folder")
            val dest = File(dir, fileName)
            FileOutputStream(staged).use { output ->
                tmp.inputStream().use { it.copyTo(output) }
                output.fd.sync()
            }
            if (staged.length() == 0L) throw IOException("backup archive is empty")
            if (dest.exists() && !dest.delete()) throw IOException("cannot replace previous backup")
            if (!staged.renameTo(dest)) throw IOException("cannot finalize backup")
            true
        } catch (e: Exception) {
            android.util.Log.w("Backup", "App-folder backup failed", e)
            false
        } finally {
            staged.delete()
        }
    }

    fun pageFile(page: Page): File = File(docsDir, page.imagePath)

    /**
     * Decodes a page image file. F10: with [maxSide] > 0 the decode is
     * bounded — `inSampleSize` (power of two) keeps the longest side
     * at or under [maxSide] instead of decoding a 50MP sensor shot at
     * full resolution. Pass 0 for the (rare) callers that genuinely
     * need full resolution. Every caller that only displays, rotates
     * for detection, or OCRs must pass a bound.
     */
    /**
     * Central bitmap decode (F10): bounds-only first pass, then a
     * power-of-two `inSampleSize` so the longest side is at most
     * [maxSide] px (0 = full-res, for the rare genuine need).
     *
     * CamScanner architecture study, pattern 2: catch OOM and retry
     * smaller instead of crashing. A decode that throws
     * OutOfMemoryError is retried at half the requested size (full-res
     * falls back to 2048 px first), up to 3 attempts, never below
     * 256 px — below that the result is useless for OCR/export, so
     * null is returned and the caller reports the failure.
     */
    fun loadBitmap(file: File, maxSide: Int = 0): Bitmap? {
        var attemptMaxSide = maxSide
        repeat(3) {
            try {
                if (attemptMaxSide <= 0) {
                    return BitmapFactory.decodeFile(file.absolutePath)
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                val longest = maxOf(bounds.outWidth, bounds.outHeight)
                if (longest <= 0) return null
                var sample = 1
                while (longest / sample > attemptMaxSide) sample *= 2
                return BitmapFactory.decodeFile(
                    file.absolutePath,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } catch (e: OutOfMemoryError) {
                System.gc()
                attemptMaxSide = if (attemptMaxSide <= 0) 2048 else attemptMaxSide / 2
                if (attemptMaxSide < 256) return null
            }
        }
        return null
    }

    /**
     * P0-3: writes a JPEG to [target] atomically — temp file in the same
     * directory (same filesystem, so the rename is atomic), fsync, then
     * rename over the original. A crash mid-write leaves the original
     * untouched and only an orphan temp behind. Returns false on
     * failure (temp deleted, original untouched).
     */
    private fun writeJpegAtomically(bitmap: Bitmap, target: File): Boolean {
        val tmp = File(target.parentFile, "${target.name}.tmp-${System.nanoTime()}")
        return try {
            FileOutputStream(tmp).use { out ->
                if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                    throw IOException("JPEG encoder failed")
                }
                out.fd.sync()
            }
            if (tmp.length() == 0L || !tmp.renameTo(target)) {
                tmp.delete()
                false
            } else true
        } catch (e: OutOfMemoryError) {
            tmp.delete()
            false
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    /** Saves a processed bitmap over the page file (P0-3: atomic replace). */
    suspend fun saveProcessedBitmap(page: Page, bitmap: Bitmap, presetName: String): Boolean =
        withContext(Dispatchers.IO) {
            val original = pageFile(page)
            val replacement = File(docsDir, "page_${page.id}_edited_${System.nanoTime()}.jpg")
            if (!writeJpegAtomically(bitmap, replacement)) {
                _notice.value = getApplication<Application>().getString(R.string.status_save_failed)
                return@withContext false
            }
            try {
                val updated = page.copy(imagePath = replacement.name, filter = presetName)
                dao.updatePage(updated)
                val persisted = dao.page(page.id)
                if (persisted?.imagePath != replacement.name) {
                    throw IOException("edited page path was not committed")
                }
                // The database now points at the complete new image. The old
                // image is safe to remove only after that commit is verified.
                original.delete()
                refresh()
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                // Keep both files: the Room transaction may have committed
                // immediately before cancellation was delivered.
                throw e
            } catch (e: Exception) {
                val committed = try {
                    withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                        dao.page(page.id)?.imagePath == replacement.name
                    }
                } catch (_: Exception) {
                    null
                }
                when (committed) {
                    true -> {
                        original.delete()
                        refresh()
                        true
                    }
                    false -> {
                        replacement.delete()
                        _notice.value = getApplication<Application>().getString(R.string.status_save_failed)
                        false
                    }
                    null -> {
                        // Preserve both files if the commit state cannot be
                        // determined; an orphan is safer than a broken page.
                        _notice.value = getApplication<Application>().getString(R.string.status_save_failed)
                        false
                    }
                }
            }
        }

    fun deleteDocument(docId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            // Remove the Room row first. If the DB operation fails, the
            // original page files remain intact and the document is usable.
            val pages = dao.pagesOf(docId)
            dao.deleteDocument(docId)
            pages.forEach { pageFile(it).delete() }
            refresh()
        }
    }
}
