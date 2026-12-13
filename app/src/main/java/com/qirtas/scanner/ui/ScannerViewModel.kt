package com.qirtas.scanner.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.room.withTransaction
import androidx.lifecycle.viewModelScope
import com.qirtas.scanner.OcrEnginePref
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.data.DatabaseProvider
import com.qirtas.scanner.data.Document
import com.qirtas.scanner.data.DocumentTagCrossRef
import com.qirtas.scanner.data.DocumentFileRecovery
import com.qirtas.scanner.data.Expense
import com.qirtas.scanner.data.Folder
import com.qirtas.scanner.data.Page
import com.qirtas.scanner.data.StagedFileBatch
import com.qirtas.scanner.data.Tag
import com.qirtas.scanner.pdf.LongOperation
import com.qirtas.scanner.pdf.OperationCancelledException
import com.qirtas.scanner.scan.FilterPipeline
import com.qirtas.scanner.scan.ScanPreset
import kotlinx.coroutines.CancellationException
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
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class ScannerViewModel(app: Application) : AndroidViewModel(app) {

    private val database = DatabaseProvider.get(app)
    private val dao = database.dao()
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

    init {
        viewModelScope.launch(Dispatchers.IO) {
            recoverDocumentFiles()
            refresh()
        }
    }

    /**
     * Repairs file/Room crash windows left by staged imports or deletion.
     * A staged temp file is never committed; a promoted page_*.jpg without
     * a Room row was promoted before a process death; a .deleting file is
     * restored when its Room row survived, otherwise it is purged.
     */
    private suspend fun recoverDocumentFiles() {
        DocumentFileRecovery.withFileMutation {
            // Read Room only after acquiring the same lock held through promotion
            // and transaction by capture/import/delete operations.
            val referenced = dao.allPageImagePaths().toSet()
            val result = DocumentFileRecovery.recover(docsDir, referenced)
            if (result.failures > 0) {
                android.util.Log.w("ScannerViewModel", "Document file recovery had ${result.failures} failures")
            }
        }
    }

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

    /** Creates a document from a freshly captured photo. Returns the new page id. */
    suspend fun addCapturedPhoto(photoFile: File, presetName: String = FilterPipeline.FilterPreset.AS_CAPTURED.name): Long =
        withContext(Dispatchers.IO) {
            DocumentFileRecovery.withFileMutation {
                val batch = StagedFileBatch(docsDir)
                try {
                    val target = batch.stage("page_${UUID.randomUUID()}.jpg") { staged ->
                        photoFile.inputStream().use { input ->
                            staged.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    batch.promote()
                    val pageId = database.withTransaction {
                        val docId = dao.insertDocument(
                            Document(title = "Scan ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date())}")
                        )
                        dao.insertPage(
                            Page(docId = docId, orderIndex = 0, imagePath = target.name, filter = presetName)
                        )
                    }
                    batch.commit()
                    refresh()
                    pageId
                } catch (e: Exception) {
                    batch.rollback()
                    throw e
                }
            }
        }

    /**
     * Imports one complete gallery selection as one document. The operation
     * is all-or-nothing: files are staged first, then promoted, and the Room
     * rows are committed in one transaction. A failed URI never leaves an
     * empty document or a partially imported document behind.
     */
    suspend fun importImageUris(uris: List<Uri>): List<Long> =
        withContext(Dispatchers.IO) {
            if (uris.isEmpty()) return@withContext emptyList()
            val app = getApplication<Application>()
            DocumentFileRecovery.withFileMutation {
                val batch = StagedFileBatch(docsDir)
                try {
                    val targets = uris.map { uri ->
                        batch.stage("page_${UUID.randomUUID()}.jpg") { staged ->
                            val input = app.contentResolver.openInputStream(uri)
                                ?: throw IOException("Unable to open selected image")
                            input.use { source ->
                                staged.outputStream().use { output -> source.copyTo(output) }
                            }
                        }
                    }
                    batch.promote()
                    val date = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date())
                    val ids = database.withTransaction {
                        val docId = dao.insertDocument(
                            Document(title = app.getString(R.string.imported_images_title, date))
                        )
                        targets.mapIndexed { index, target ->
                            dao.insertPage(
                                Page(
                                    docId = docId,
                                    orderIndex = index,
                                    imagePath = target.name,
                                    filter = FilterPipeline.FilterPreset.AS_CAPTURED.name
                                )
                            )
                        }
                    }
                    batch.commit()
                    refresh()
                    ids
                } catch (e: CancellationException) {
                    batch.rollback()
                    throw e
                } catch (e: Exception) {
                    batch.rollback()
                    _notice.value = app.getString(R.string.status_import_failed) + " (${e.message ?: e.javaClass.simpleName})"
                    emptyList()
                }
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
                    } catch (e: Exception) {
                        // PaddleOCR unavailable (models missing?) — try Tesseract.
                        tesseractMutex.withLock { tesseract().recognize(bitmap) }
                    }
                }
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
        } catch (e: Exception) {
            0
        }
        if (degrees == 0) {
            bmp.recycle()
            return@withContext 0
        }
        val matrix = android.graphics.Matrix()
        matrix.postRotate(degrees.toFloat())
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, matrix, true)
        bmp.recycle()
        // P0-3: atomic replace — a crash mid-write must not destroy the
        // only copy of this scanned page.
        val written = withContext(Dispatchers.IO) {
            writeJpegAtomically(rotated, pageFile(page))
        }
        rotated.recycle()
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
    suspend fun exportPdfToDownloads(docId: Long, password: String? = null, stamp: Boolean = false): String? =
        withContext(Dispatchers.IO) {
            val app = getApplication<Application>()
            val doc = dao.document(docId) ?: return@withContext null
            val pages = dao.pagesOf(docId)
            if (pages.isEmpty()) return@withContext null
            val ocrTexts = pages.map { it.ocrText }
            val pageFiles = pages.map { pageFile(it) }
            if (pageFiles.any { !it.exists() }) return@withContext null
            // Share-export staging lives under cacheDir/shared/ — the only
            // cache root exposed through FileProvider (see file_paths.xml).
            val sharedDir = File(app.cacheDir, "shared").apply { mkdirs() }
            val tmp = File(sharedDir, "export_${docId}.pdf")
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
            } catch (e: OperationCancelledException) {
                tmp.delete()
                _notice.value = app.getString(R.string.operation_cancelled)
                return@withContext null
            } finally {
                _operation.value = null
            }
            val stamped = if (stamp) {
                val signature = SignatureStampManager.loadDefaultSignature(getApplication())
                if (signature != null) {
                    try {
                        val out = File(sharedDir, "export_${docId}_stamped.pdf")
                        com.qirtas.scanner.pdf.PdfAnnotations.stampAllPages(
                            tmp, signature,
                            SignatureStampManager.getPosition(getApplication()),
                            SignatureStampManager.getWidthPt(getApplication()),
                            out
                        )
                        out
                    } catch (e: IOException) {
                        // P0-5: a damaged working copy must fail with a
                        // notice, not crash the export.
                        _notice.value = app.getString(R.string.pdf_corrupt)
                        return@withContext null
                    } finally {
                        // F20: the decoded signature is recycled here,
                        // not only on the success path.
                        signature.recycle()
                    }
                } else tmp
            } else tmp
            val finalFile = if (password.isNullOrBlank()) stamped
            else try {
                File(sharedDir, "export_${docId}_protected.pdf").also {
                    com.qirtas.scanner.pdf.PdfSecurity.protectPdf(stamped, it, password)
                }
            } catch (e: IOException) {
                _notice.value = app.getString(R.string.pdf_corrupt)
                return@withContext null
            }
            val fileName = "${doc.title.replace(Regex("[^A-Za-z0-9_\\- ]"), "_")}.pdf"
            val written = com.qirtas.scanner.storage.PublicMediaWriter.write(
                app,
                fileName,
                "application/pdf",
                "Download/Qirtas",
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
            ) { out -> finalFile.inputStream().use { it.copyTo(out) } }
            if (!written) return@withContext null
            // F20: no bitmap list exists any more — every page bitmap
            // was decoded and recycled inside exportPdfFromFiles, on
            // all paths including failure/cancel. Nothing left to recycle.
            fileName
        }

    /** Local backup (v1): one zip with manifest + page images + PDFs + expenses.
     * Destination follows [com.qirtas.scanner.backup.BackupPrefs]: the app's
     * own "backup" folder by default, or a user-chosen folder (SAF). */
    suspend fun exportBackup(pdfsDir: File): String? = withContext(Dispatchers.IO) {
        val app = getApplication<Application>()
        val tmp = File(app.cacheDir, "qirtas-backup.zip")
        val result = com.qirtas.scanner.backup.BackupExporter.exportBackup(dao, docsDir, pdfsDir, tmp)
        val fileName = "qirtas-backup-${java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date())}.zip"
        val written = writeBackupToDestination(app, tmp, fileName)
        tmp.delete()
        if (!written) return@withContext null
        "$fileName (${result.documents} docs, ${result.pdfs} PDFs, ${result.expenses} expenses)"
    }

    /** Writes the finished zip to the chosen destination. True on success. */
    private fun writeBackupToDestination(app: Application, tmp: File, fileName: String): Boolean {
        val prefs = com.qirtas.scanner.backup.BackupPrefs
        // Custom folder first (falls through to the app folder on any failure).
        if (prefs.getMode(app) == com.qirtas.scanner.backup.BackupPrefs.Mode.CUSTOM_FOLDER) {
            val treeUri = prefs.getTreeUri(app)
            if (treeUri != null) {
                try {
                    val docUri = android.provider.DocumentsContract.createDocument(
                        app.contentResolver, treeUri, "application/zip", fileName
                    )
                    if (docUri != null) {
                        val copied = app.contentResolver.openOutputStream(docUri)?.use { out ->
                            tmp.inputStream().use { it.copyTo(out) }
                        } != null
                        if (copied) return true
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
        return try {
            dir.mkdirs()
            val dest = File(dir, fileName)
            tmp.inputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            true
        } catch (e: Exception) {
            android.util.Log.w("Backup", "App-folder backup failed", e)
            false
        }
    }

    fun pageFile(page: Page): File {
        val root = docsDir.canonicalFile
        val candidate = File(root, page.imagePath).canonicalFile
        require(candidate.parentFile == root) { "Invalid page image path" }
        return candidate
    }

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
        val tmp = File(target.parentFile, "${target.name}.tmp-${System.currentTimeMillis()}")
        return try {
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.fd.sync()
            }
            if (!tmp.renameTo(target)) {
                tmp.delete()
                false
            } else true
        } catch (e: Exception) {
            tmp.delete()
            false
        }
    }

    /** Saves a processed bitmap over the page file (P0-3: atomic replace).
     *  Returns true only when both the file replace and the Room update
     *  succeeded, so Review can keep the editor open on failure. */
    suspend fun saveProcessedBitmap(page: Page, bitmap: Bitmap, presetName: String): Boolean =
        withContext(Dispatchers.IO) {
            if (writeJpegAtomically(bitmap, pageFile(page))) {
                dao.updatePage(page.copy(filter = presetName))
                true
            } else {
                _notice.value = getApplication<Application>().getString(R.string.status_save_failed)
                false
            }
        }

    fun deleteDocument(docId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            DocumentFileRecovery.withFileMutation {
                val quarantined = mutableListOf<Pair<File, File>>()
                try {
                    // Move page files out of the live namespace first. If the
                    // database transaction fails, every moved file is restored.
                    dao.pagesOf(docId).forEach { page ->
                        val source = pageFile(page)
                        if (source.exists()) {
                            val tombstone = File(docsDir, ".${source.name}.deleting")
                            if (!source.renameTo(tombstone)) {
                                throw IOException("Unable to stage page file for deletion: ${source.name}")
                            }
                            quarantined += source to tombstone
                        }
                    }
                    database.withTransaction { dao.deleteDocument(docId) }
                    quarantined.forEach { (_, tombstone) ->
                        if (!tombstone.delete() && tombstone.exists()) {
                            android.util.Log.w("ScannerViewModel", "Could not remove deleted page file: ${tombstone.name}")
                        }
                    }
                    refresh()
                } catch (e: Exception) {
                    quarantined.asReversed().forEach { (source, tombstone) ->
                        if (tombstone.exists() && !tombstone.renameTo(source)) {
                            android.util.Log.e("ScannerViewModel", "Could not restore page file after failed document deletion: ${source.name}", e)
                        }
                    }
                    if (e is CancellationException) throw e
                    android.util.Log.e("ScannerViewModel", "Document delete failed for id=$docId", e)
                    _notice.value = getApplication<Application>().getString(R.string.status_delete_failed)
                }
            }
        }
    }
}
