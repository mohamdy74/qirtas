package com.qirtas.scanner.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.qirtas.scanner.R
import com.qirtas.scanner.data.DatabaseProvider
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.pdf.Bookmark
import com.qirtas.scanner.pdf.LongOperation
import com.qirtas.scanner.pdf.MemoryGuard
import com.qirtas.scanner.pdf.MemoryLimits
import com.qirtas.scanner.pdf.OperationCancelledException
import com.qirtas.scanner.pdf.PdfAnnotations
import com.qirtas.scanner.pdf.PdfSecurity
import com.qirtas.scanner.pdf.PdfTools
import com.qirtas.scanner.pdf.ProgressListener
import com.qirtas.scanner.work.LargeOperationWorker
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One finished PDF-page edit (mvp-7): the PDF's Room id as a string,
 * the 0-based page index, and the edit JPEG's absolute path. It is a
 * return-channel value only — the working state itself lives in
 * PdfDetailScreen (rememberSaveable); this list just carries results
 * from ReviewScreen back to the detail screen, including edits made
 * from the viewer (where the savedStateHandle result lands on the
 * viewer entry instead of the detail entry).
 */
data class PdfEditResult(val pdfId: String, val page: Int, val path: String)

/**
 * Phase 1 view model: the PDF toolkit.
 * All files live in app-private storage; Room holds the records.
 * Every editing operation writes a NEW file — the original is never
 * overwritten.
 */
class PdfViewModel(app: Application) : AndroidViewModel(app) {

    companion object {
        /** Render DPI for PDF-page editing: A4 renders 1240×1754 px. */
        const val PDF_EDIT_DPI = 150f

        /** Longest side of any bitmap a PDF edit ever holds (OOM rule). */
        const val PDF_EDIT_MAX_SIDE = 3000
    }

    private val dao = DatabaseProvider.get(app).dao()
    private val pdfsDir = File(app.filesDir, "pdfs").apply { mkdirs() }

    /** The app-private directory holding the user's PDFs (for backup). */
    val pdfsDirectory: File get() = pdfsDir

    private val _pdfs = MutableStateFlow<List<PdfFile>>(emptyList())
    val pdfs: StateFlow<List<PdfFile>> = _pdfs

    /** Trash bin contents (live list, newest trashed first). */
    private val _trash = MutableStateFlow<List<PdfFile>>(emptyList())
    val trash: StateFlow<List<PdfFile>> = _trash

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query

    /** Files list sort (FilesScreen dropdown). DATE is the manual
     *  drag-reorder order (DAO: sortOrder DESC, newest first by
     *  default); NAME / SIZE are view-only sorts on top of it. */
    enum class PdfSort { DATE, NAME, SIZE }

    private val _sort = MutableStateFlow(PdfSort.DATE)
    val sort: StateFlow<PdfSort> = _sort

    fun setSort(sort: PdfSort) {
        _sort.value = sort
    }

    /** The library list with the current sort applied. */
    val sortedPdfs: StateFlow<List<PdfFile>> = combine(_pdfs, _sort) { pdfs, sort ->
        when (sort) {
            PdfSort.DATE -> pdfs
            PdfSort.NAME -> pdfs.sortedBy { it.name.lowercase() }
            PdfSort.SIZE -> pdfs.sortedByDescending { it.sizeBytes }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    // ---- Long operations: progress + cancel (large-files study, rec 8) ----
    // Any operation that can exceed ~2s reports here (label + page X of
    // Y); MainActivity shows one progress dialog with a working Cancel
    // button. Cancellation is cooperative: the PdfTools callbacks check
    // the flag after every page and throw OperationCancelledException.
    private val _operation = MutableStateFlow<LongOperation?>(null)
    val operation: StateFlow<LongOperation?> = _operation

    /** One-shot human-readable notice (cancelled / refused) for the
     *  screen that started the operation; read it with [consumeNotice]. */
    private val _notice = MutableStateFlow<String?>(null)

    /** PDF-page edit results awaiting pickup by PdfDetailScreen (mvp-7).
     *  The viewer only peeks (never consumes); the detail screen drains
     *  its own entries and consumes them, so no edit is ever lost. */
    private val _pendingPdfEdits = MutableStateFlow<List<PdfEditResult>>(emptyList())
    val pendingPdfEdits: StateFlow<List<PdfEditResult>> = _pendingPdfEdits

    fun postPdfEditResult(pdfId: String, page: Int, path: String) {
        _pendingPdfEdits.value = _pendingPdfEdits.value + PdfEditResult(pdfId, page, path)
    }

    fun consumePdfEdits(results: List<PdfEditResult>) {
        if (results.isEmpty()) return
        _pendingPdfEdits.value = _pendingPdfEdits.value - results.toSet()
    }

    fun consumeNotice(): String? {
        val n = _notice.value
        _notice.value = null
        return n
    }

    private val cancelRequested = AtomicBoolean(false)
    private var currentWorkId: UUID? = null

    /** Cancels the in-flight long operation (direct or WorkManager). */
    fun cancelOperation() {
        cancelRequested.set(true)
        currentWorkId?.let {
            WorkManager.getInstance(getApplication()).cancelWorkById(it)
        }
    }

    private fun progressListener(labelRes: Int): ProgressListener = { done, total ->
        _operation.value = LongOperation(labelRes, done, total, LongOperation.Source.PDF)
        !cancelRequested.get()
    }

    /** Runs [block] with progress reporting + cancel handling. Returns
     *  null when the user cancelled (and posts the notice).
     *  P0-5: PdfBox throws IOException on corrupt/truncated PDFs and
     *  InvalidPasswordException on protected ones. Without these
     *  catches the exception escapes the bare scope.launch callers in
     *  the screens (no CoroutineExceptionHandler) and crashes the app.
     *  Cancellation and bad-range errors are rethrown, never swallowed. */
    private suspend fun <T> withOperation(labelRes: Int, block: (ProgressListener) -> T): T? {
        cancelRequested.set(false)
        return try {
            block(progressListener(labelRes))
        } catch (e: OperationCancelledException) {
            _notice.value = getApplication<Application>().getString(R.string.operation_cancelled)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: InvalidPasswordException) {
            _notice.value = getApplication<Application>().getString(R.string.pdf_password_protected)
            null
        } catch (e: IOException) {
            _notice.value = getApplication<Application>().getString(R.string.pdf_corrupt)
            null
        } catch (e: OutOfMemoryError) {
            _notice.value = getApplication<Application>().getString(R.string.status_pdf_failed)
            null
        } catch (e: Exception) {
            _notice.value = getApplication<Application>().getString(R.string.status_pdf_failed)
            null
        } finally {
            _operation.value = null
        }
    }

    /**
     * P0-5: same PdfBox guard as [withOperation], for the operations
     * that do not report progress. Returns [fallback] and posts a
     * user-friendly notice instead of crashing on a corrupt PDF.
     */
    private suspend fun <T> guardPdf(fallback: T, block: suspend () -> T): T {
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: InvalidPasswordException) {
            _notice.value = getApplication<Application>().getString(R.string.pdf_password_protected)
            fallback
        } catch (e: IOException) {
            _notice.value = getApplication<Application>().getString(R.string.pdf_corrupt)
            fallback
        } catch (e: OutOfMemoryError) {
            _notice.value = getApplication<Application>().getString(R.string.status_pdf_failed)
            fallback
        } catch (e: Exception) {
            _notice.value = getApplication<Application>().getString(R.string.status_pdf_failed)
            fallback
        }
    }

    /**
     * Graceful degradation (study rec 12): returns true when the
     * operation must NOT start — the phone is too low on memory for a
     * file this big. Posts a polite refusal instead of crashing.
     * A Warn verdict proceeds (the progress dialog tells the user it
     * will take a while).
     */
    private fun guardRefuses(fileBytes: Long, pageCount: Int): Boolean {
        val app = getApplication<Application>()
        return when (val v = MemoryGuard.assess(app, fileBytes, pageCount)) {
            is MemoryGuard.Verdict.Refuse -> {
                _notice.value = if (v.availMb >= 0) {
                    app.getString(R.string.large_file_refused, v.fileMb, v.availMb)
                } else {
                    app.getString(R.string.large_file_refused_low, v.fileMb)
                }
                true
            }
            else -> false
        }
    }

    /**
     * Small in-memory thumbnail cache (page renders are the slow part).
     * P0-2: eviction must NEVER recycle. An evicted bitmap may still be
     * drawn by a visible card (Files/PdfHome/QuickPreview hold the
     * cache bitmap directly), and recycling it mid-draw crashes with
     * "Canvas: trying to use a recycled bitmap". Evicted bitmaps are
     * reclaimed by the GC; explicit recycle() is an optimization, not
     * a requirement. Callers must still never recycle the returned
     * bitmap — the cache owns it.
     */
        // P0: two-tier thumbnail cache. L1 is a byte-bounded LruCache; L2 is a
    // disk JPEG cache under cacheDir/thumbs/<pdfId>_<lastModified>/.
    private val thumbCacheMaxBytes: Int =
        minOf(32 * 1024 * 1024, (Runtime.getRuntime().maxMemory() / 16).toInt())

    private val thumbCache = object : LruCache<String, Bitmap>(thumbCacheMaxBytes) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    fun trimThumbnailCache(level: Int) {
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> thumbCache.trimToSize(thumbCacheMaxBytes / 2)
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> thumbCache.trimToSize((thumbCacheMaxBytes * 3) / 4)
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> thumbCache.evictAll()
        }
    }

    fun clearThumbnailCache() = thumbCache.evictAll()

    // P0: working edit state for the detail grid and the viewer, keyed by pdfId.
    // It lives here (in memory), never in a Bundle: order / rotations /
    // deleted / edited pages / bookmarks can hold 500 entries, which would
    // exceed the Binder transaction limit if passed through savedStateHandle
    // or rememberSaveable. The screens read it via pdfEditState(pdfId).
    class PdfEditState {
        val order = mutableStateOf<List<Int>>(emptyList())
        val rotations = mutableStateOf<Map<Int, Int>>(emptyMap())
        val deleted = mutableStateOf<Set<Int>>(emptySet())
        val editedPages = mutableStateOf<Map<Int, String>>(emptyMap())
        val bookmarks = mutableStateOf<List<Bookmark>>(emptyList())
    }

    private val pdfEditStates = HashMap<String, PdfEditState>()

    fun pdfEditState(pdfId: String): PdfEditState =
        pdfEditStates.getOrPut(pdfId) { PdfEditState() }

    // Native PdfRenderer session: PdfRenderer allows only one open page at a
    // time, so all rendering is serialized by thumbMutex. The session is
    // opened once per active document and closed in onCleared() and whenever
    // the active record changes.
    private val thumbMutex = Mutex()
    private var thumbPfd: ParcelFileDescriptor? = null
    private var thumbRenderer: PdfRenderer? = null
    private var thumbRendererId: Long? = null
    private var thumbRendererModified: Long? = null

    private fun thumbLastModified(record: PdfFile): Long = try {
        pdfFile(record).lastModified()
    } catch (e: Exception) {
        0L
    }

    private fun thumbKey(record: PdfFile, pageIndex: Int): String =
        record.id.toString() + "_" + thumbLastModified(record) + "_" + pageIndex

    private fun thumbFile(record: PdfFile, pageIndex: Int): File {
        val dir = File(getApplication<Application>().cacheDir, "thumbs/" + record.id + "_" + thumbLastModified(record))
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "p_" + pageIndex + ".jpg")
    }

    private fun openThumbRenderer(record: PdfFile): PdfRenderer? {
        val modified = thumbLastModified(record)
        if (thumbRenderer != null && thumbRendererId == record.id && thumbRendererModified == modified) {
            return thumbRenderer
        }
        closeThumbRenderer()
        val pfd = try {
            ParcelFileDescriptor.open(pdfFile(record), ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: Exception) {
            return null
        }
        return try {
            val renderer = PdfRenderer(pfd)
            thumbPfd = pfd
            thumbRenderer = renderer
            thumbRendererId = record.id
            thumbRendererModified = modified
            renderer
        } catch (e: OutOfMemoryError) {
            try { pfd.close() } catch (_: Exception) { }
            throw e
        } catch (e: Exception) {
            try { pfd.close() } catch (_: Exception) { }
            null
        }
    }

    private fun closeThumbRenderer() {
        try { thumbRenderer?.close() } catch (e: Exception) { }
        try { thumbPfd?.close() } catch (e: Exception) { }
        thumbRenderer = null
        thumbPfd = null
        thumbRendererId = null
        thumbRendererModified = null
    }
    private var unregisterMemoryPressure: (() -> Unit)? = null

    init {
        refresh()
        purgeExpiredTrash()
        // P0: on memory pressure, trim the thumbnail cache gradually
        // (never clear it on light/moderate pressure, never recycle -
        // a visible card may still be drawing a cache-owned bitmap).
        unregisterMemoryPressure = com.qirtas.scanner.diagnostics.MemoryPressure.register { level ->
            trimThumbnailCache(level)
        }
    }

    override fun onCleared() {
        super.onCleared()
        unregisterMemoryPressure?.invoke()
        unregisterMemoryPressure = null
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            thumbMutex.withLock { closeThumbRenderer() }
        }
    }

    suspend fun findPdfFile(id: Long): PdfFile? =
        _pdfs.value.firstOrNull { it.id == id }
            ?: withContext(Dispatchers.IO) { dao.pdfFile(id) }

    fun refresh() {
        viewModelScope.launch {
            _pdfs.value = if (_query.value.isBlank()) dao.allPdfFiles()
            else dao.searchPdfFiles(_query.value)
            _trash.value = dao.trashedPdfFiles()
        }
    }

    fun setQuery(q: String) {
        _query.value = q
        refresh()
    }

    fun pdfFile(record: PdfFile): File = File(pdfsDir, record.fileName)

    fun fileNameFor(base: String, suffix: String): String {
        val clean = base.replace(Regex("[^A-Za-z0-9_\\- .]"), "_")
        return "$clean - $suffix.pdf"
    }

    private fun uniqueFile(name: String): File {
        var candidate = File(pdfsDir, name)
        var n = 1
        while (candidate.exists()) {
            candidate = File(pdfsDir, name.removeSuffix(".pdf") + " ($n).pdf")
            n++
        }
        return candidate
    }

    private fun hasPdfHeader(file: File): Boolean = try {
        if (!file.isFile || file.length() < 5L) false
        else file.inputStream().use { input ->
            val buffer = ByteArray(1024)
            var count = 0
            while (count < buffer.size) {
                val read = input.read(buffer, count, buffer.size - count)
                if (read <= 0) break
                count += read
            }
            String(buffer, 0, count, Charsets.ISO_8859_1).contains("%PDF-")
        }
    } catch (e: Exception) {
        false
    }

    private suspend fun register(
        file: File,
        displayName: String,
        expectedPageCount: Int? = null
    ): PdfFile {
        var insertedId: Long? = null
        try {
            if (!hasPdfHeader(file)) throw IOException("PDF output is empty or invalid")
            // Encrypted PDFs cannot be parsed without their password. The
            // protection operation passes the unchanged source page count.
            val count = expectedPageCount ?: PdfTools.pageCount(file)
            if (count <= 0) throw IOException("PDF output is not readable")
            val record = PdfFile(
                name = displayName.removeSuffix(".pdf"),
                fileName = file.name,
                pageCount = count,
                sizeBytes = file.length(),
                sortOrder = System.currentTimeMillis()
            )
            val id = dao.insertPdfFile(record)
            insertedId = id
            refresh()
            return record.copy(id = id)
        } catch (e: Throwable) {
            // All-or-nothing: if the row was inserted but a later step failed
            // (e.g. cancellation during refresh), roll the row back so it can
            // never point at a deleted file. Callers delete the file on failure;
            // that is only safe when no row is left behind.
            val id = insertedId
            if (id != null) {
                withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { dao.deletePdfFile(id) }
                }
            }
            file.delete()
            throw e
        }
    }

    /**
     * Persists a drag-and-drop file order (Files grid). Assigns
     * (n-i)*1000 so later drags have room; the list order is the grid order.
     */
    fun reorderPdfs(orderedIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = dao.allPdfFiles().associateBy { it.id }
            val n = orderedIds.size
            orderedIds.forEachIndexed { i, id ->
                current[id]?.let { dao.updatePdfFile(it.copy(sortOrder = (n - i) * 1000L)) }
            }
            refresh()
        }
    }

    /** Copies a picked URI into [dest]. False when the stream cannot be
     * opened or the copy fails; the partial file is deleted. */
    private fun copyUriToFile(resolver: android.content.ContentResolver, uri: Uri, dest: File): Boolean {
        return try {
            val input = resolver.openInputStream(uri) ?: run {
                dest.delete()
                return false
            }
            input.use { source ->
                dest.outputStream().use { output -> source.copyTo(output) }
            }
            dest.isFile && dest.length() > 0L
        } catch (e: CancellationException) {
            dest.delete()
            throw e
        } catch (e: OutOfMemoryError) {
            dest.delete()
            false
        } catch (e: Exception) {
            dest.delete()
            false
        }
    }

    /** Strips path-unsafe characters from a picked file name. */
    private fun sanitizeFileName(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_\\- .\\u0600-\\u06FF]"), "_")
            .ifBlank { "document.pdf" }

    /** Imports PDFs picked via SAF. Returns how many were imported. */
    suspend fun importPdfs(uris: List<Uri>): Int = withContext(Dispatchers.IO) {
        var imported = 0
        val resolver = getApplication<Application>().contentResolver
        for (uri in uris) {
            val displayName = sanitizeFileName(queryDisplayName(resolver, uri) ?: "document.pdf")
            val dest = uniqueFile(displayName)
            val copied = try {
                copyUriToFile(resolver, uri, dest) && PdfTools.pageCount(dest) > 0
            } catch (e: CancellationException) {
                dest.delete()
                throw e
            } catch (e: Exception) {
                dest.delete()
                false
            }
            if (copied) {
                try {
                    register(dest, displayName)
                    imported++
                } catch (e: CancellationException) {
                    dest.delete()
                    throw e
                } catch (e: Exception) {
                    dest.delete()
                }
            } else {
                dest.delete()
            }
        }
        imported
    }

    /** Imports one PDF picked via SAF. Returns the new record, or null when the file is not a valid PDF. */
    suspend fun importSinglePdf(uri: Uri): PdfFile? = withContext(Dispatchers.IO) {
        val resolver = getApplication<Application>().contentResolver
        val displayName = sanitizeFileName(queryDisplayName(resolver, uri) ?: "document.pdf")
        val dest = uniqueFile(displayName)
        val copied = try {
            copyUriToFile(resolver, uri, dest) && PdfTools.pageCount(dest) > 0
        } catch (e: CancellationException) {
            dest.delete()
            throw e
        } catch (e: Exception) {
            dest.delete()
            false
        }
        if (!copied) {
            dest.delete()
            null
        } else {
            try {
                register(dest, displayName)
            } catch (e: CancellationException) {
                dest.delete()
                throw e
            } catch (e: Exception) {
                dest.delete()
                null
            }
        }
    }

    /**
     * Deletes a PDF for good (file + record). Prefer [trashPdf] — this
     * is only for the trash bin's "delete forever" and "empty trash".
     */
    fun deletePdf(record: PdfFile) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.deletePdfFile(record.id)
            pdfFile(record).delete()
            refresh()
        }
    }

    // ---- Trash bin (v1 batch 4) ----

    /** Moves a PDF to the trash (file stays on disk, restorable for 30 days). */
    fun trashPdf(record: PdfFile) {
        viewModelScope.launch(Dispatchers.IO) {
            dao.updatePdfFile(record.copy(deletedAt = System.currentTimeMillis()))
            refresh()
        }
    }

    /** Moves several PDFs to the trash at once (multi-select bar) —
     *  one refresh for the whole batch, not one per file. */
    fun trashPdfs(records: List<PdfFile>) {
        viewModelScope.launch(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            records.forEach { dao.updatePdfFile(it.copy(deletedAt = now)) }
            refresh()
        }
    }

    /** Restores a trashed PDF to the library. */
    fun restorePdf(record: PdfFile) {
        viewModelScope.launch(Dispatchers.IO) {
            val file = pdfFile(record)
            if (!hasPdfHeader(file) || record.pageCount <= 0) {
                _notice.value = getApplication<Application>().getString(R.string.pdf_corrupt)
                return@launch
            }
            dao.updatePdfFile(record.copy(deletedAt = null))
            refresh()
        }
    }

    /** Permanently deletes every trashed file whose 30 days are up. Runs on start. */
    fun purgeExpiredTrash() {
        viewModelScope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - com.qirtas.scanner.pdf.TrashBin.RETENTION_MS
            val expired = dao.trashedPdfFiles().filter { it.deletedAt != null && it.deletedAt < cutoff }
            if (expired.isNotEmpty()) {
                dao.purgeTrash(cutoff)
                expired.forEach { pdfFile(it).delete() }
            }
            _trash.value = dao.trashedPdfFiles()
        }
    }

    /** Permanently deletes ALL trashed files right now (file + record). */
    fun emptyTrash() {
        viewModelScope.launch(Dispatchers.IO) {
            val files = dao.trashedPdfFiles().map { pdfFile(it) }
            dao.emptyTrash()
            files.forEach { it.delete() }
            refresh()
        }
    }

    // ---- Batch rename (v1 batch 4) ----

    /** Renames one PDF (display name + file on disk). Returns false on a name clash. */
    suspend fun renamePdf(record: PdfFile, newName: String): Boolean = withContext(Dispatchers.IO) {
        val clean = newName.trim().removeSuffix(".pdf")
        if (clean.isEmpty() || clean == record.name) return@withContext false
        val destName = fileNameFor(clean, "").removeSuffix(" - .pdf") + ".pdf"
        val dest = File(pdfsDir, destName)
        if (dest.exists()) return@withContext false
        val source = pdfFile(record)
        if (!source.isFile) return@withContext false
        var committed = false
        val renamed = try {
            source.copyTo(dest, overwrite = false)
            if (!hasPdfHeader(dest)) throw IOException("renamed PDF copy is invalid")
            dao.updatePdfFile(
                record.copy(name = clean, fileName = dest.name, sizeBytes = dest.length())
            )
            committed = true
            source.delete()
            true
        } catch (e: CancellationException) {
            if (!committed) dest.delete()
            throw e
        } catch (e: OutOfMemoryError) {
            if (!committed) dest.delete()
            false
        } catch (e: Exception) {
            if (!committed) dest.delete()
            false
        }
        // Outside the try on purpose: a failure/cancellation while refreshing
        // the list must never delete the renamed file the record now points to.
        if (renamed) refresh()
        renamed
    }

    /**
     * Renames [records] with one [pattern] (see [BatchRename]): the
     * first record in list order gets index 1. Files that would clash
     * with an existing name are skipped and reported in the result.
     * Returns how many were renamed.
     */
    suspend fun batchRename(records: List<PdfFile>, pattern: String): Int =
        withContext(Dispatchers.IO) {
            var renamed = 0
            records.forEachIndexed { i, record ->
                val name = com.qirtas.scanner.pdf.BatchRename.applyPattern(pattern, i + 1, records.size)
                if (renamePdf(record, name)) renamed++
            }
            renamed
        }

    // ---- Bookmarks (v1 batch 4) ----

    /** Reads the PDF's bookmarks (empty list when it has none). */
    suspend fun bookmarks(record: PdfFile): List<com.qirtas.scanner.pdf.Bookmark> =
        withContext(Dispatchers.IO) {
            guardPdf(emptyList()) { com.qirtas.scanner.pdf.PdfTools.listBookmarks(pdfFile(record)) }
        }

    /** Replaces the PDF's bookmarks. Writes a NEW file, original kept. */
    suspend fun setBookmarks(
        record: PdfFile,
        bookmarks: List<com.qirtas.scanner.pdf.Bookmark>
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "bookmarked"))
            com.qirtas.scanner.pdf.PdfTools.setBookmarks(pdfFile(record), bookmarks, dest)
            register(dest, dest.name)
        }
    }

    // ---- Extract images (v1 batch 4) ----

    /**
     * P2-a: the one MediaStore image-write path (Pictures/Qirtas).
     * Inserts the row, streams [write] into it, returns true when the
     * row was created (same counting as the two blocks it replaces —
     * both counted on a non-null Uri even if the stream failed to open).
     */
    private fun saveImageToPictures(
        displayName: String,
        mime: String,
        write: (OutputStream) -> Unit
    ): Boolean {
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) {
            // RELATIVE_PATH and scoped MediaStore publishing require API 29.
            // Keep the feature usable on minSdk 24 without requesting broad
            // storage permission by writing to app-specific external storage.
            val base = app.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
                ?: File(app.filesDir, "Pictures")
            val dir = File(base, "Qirtas")
            if (!dir.exists() && !dir.mkdirs()) return false
            val destination = File(dir, displayName)
            val staged = File(dir, "${displayName}.tmp-${System.nanoTime()}")
            return try {
                FileOutputStream(staged).use { output ->
                    write(output)
                    output.fd.sync()
                }
                if (staged.length() == 0L) return false
                if (destination.exists() && !destination.delete()) return false
                staged.renameTo(destination)
            } catch (e: OutOfMemoryError) {
                false
            } catch (e: Exception) {
                false
            } finally {
                staged.delete()
            }
        }

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Qirtas")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return false
        return try {
            val output = resolver.openOutputStream(uri) ?: throw IOException("cannot open image output")
            var bytesWritten = 0L
            output.use { stream ->
                val counting = object : java.io.FilterOutputStream(stream) {
                    override fun write(value: Int) {
                        out.write(value)
                        bytesWritten++
                    }
                    override fun write(buffer: ByteArray, offset: Int, length: Int) {
                        out.write(buffer, offset, length)
                        bytesWritten += length
                    }
                }
                write(counting)
                counting.flush()
            }
            if (bytesWritten <= 0L) throw IOException("image encoder produced no bytes")
            val published = resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) },
                null,
                null
            )
            if (published <= 0) throw IOException("cannot publish image output")
            true
        } catch (e: OutOfMemoryError) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            false
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
            false
        }
    }

    /**
     * Pulls every embedded image out of the PDF into Downloads/Qirtas.
     * Returns how many images were extracted.
     */
    suspend fun extractImages(record: PdfFile): Int = withContext(Dispatchers.IO) {
        val tmpDir = File(getApplication<Application>().cacheDir, "extract-images").apply { mkdirs() }
        tmpDir.listFiles()?.forEach { it.delete() }
        val files = withOperation(R.string.operation_extracting_images) { listener ->
            com.qirtas.scanner.pdf.PdfTools.extractImages(pdfFile(record), tmpDir, listener)
        } ?: return@withContext 0
        var count = 0
        files.forEach { f ->
            val mime = if (f.extension.equals("jpg", ignoreCase = true)) "image/jpeg" else "image/png"
            if (saveImageToPictures(f.name, mime) { out ->
                    f.inputStream().use { input -> input.copyTo(out) }
                }) count++
            f.delete()
        }
        count
    }

    suspend fun merge(ids: List<Long>): PdfFile? = withContext(Dispatchers.IO) {
        if (ids.size < 2) return@withContext null
        val records = ids.mapNotNull { dao.pdfFile(it) }
        if (records.size < 2) return@withContext null
        val files = records.map { pdfFile(it) }
        val totalBytes = files.sumOf { it.length() }
        val totalPages = records.sumOf { it.pageCount }
        if (guardRefuses(totalBytes, totalPages)) return@withContext null
        val dest = uniqueFile("Merged.pdf")
        val done = withOperation(R.string.operation_merging) { listener ->
            PdfTools.merge(files, dest, listener)
            true
        } ?: return@withContext null
        if (!done) return@withContext null
        register(dest, dest.name)
    }

    suspend fun split(record: PdfFile, range: String): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "split $range"))
            PdfTools.split(pdfFile(record), range, dest)
            register(dest, dest.name)
        }
    }

    suspend fun splitAll(record: PdfFile): List<PdfFile> = withContext(Dispatchers.IO) {
        val outDir = File(getApplication<Application>().cacheDir, "split").apply { mkdirs() }
        val files = withOperation(R.string.operation_splitting) { listener ->
            PdfTools.splitAll(pdfFile(record), outDir, listener)
        } ?: return@withContext emptyList()
        files.map { f ->
            val dest = uniqueFile(f.name)
            f.copyTo(dest, overwrite = true)
            register(dest, dest.name)
        }
    }

    /**
     * "Split for sharing" (study rec 15): parts of at most 25 MB each,
     * numbered, registered as separate PDFs so the user can share them
     * one by one — the offline answer to CamScanner's share-as-link.
     */
    suspend fun splitForSharing(record: PdfFile): List<PdfFile> = withContext(Dispatchers.IO) {
        val file = pdfFile(record)
        if (guardRefuses(file.length(), record.pageCount)) return@withContext emptyList()
        val outDir = File(getApplication<Application>().cacheDir, "split-share").apply { mkdirs() }
        outDir.listFiles()?.forEach { it.delete() }
        val parts = withOperation(R.string.operation_splitting) { listener ->
            PdfTools.splitForSharing(file, outDir, MemoryLimits.SHARE_SPLIT_MAX_BYTES, listener)
        } ?: return@withContext emptyList()
        parts.map { f ->
            val dest = uniqueFile(f.name)
            f.copyTo(dest, overwrite = true)
            register(dest, dest.name)
        }
    }

    /**
     * Quality-first compress (v1): default quality 92 (not 70).
     * When [targetBytes] is set, the (DPI, quality) ladder runs until
     * the file fits under the target (e.g. 5 MB for email).
     *
     * Large files (study rec 9): when the input exceeds
     * [MemoryLimits.LARGE_FILE_WORKER_BYTES], the compress runs in a
     * WorkManager worker instead of this coroutine — it survives
     * rotation and the app going to the background, and the same
     * progress dialog observes it. Smaller files compress inline.
     */
    suspend fun compress(
        record: PdfFile,
        dpi: Float = 150f,
        quality: Int = 92,
        targetBytes: Long? = null
    ): PdfFile? =
        withContext(Dispatchers.IO) {
            val file = pdfFile(record)
            if (guardRefuses(file.length(), record.pageCount)) return@withContext null
            val dest = uniqueFile(fileNameFor(record.name, "compressed"))
            val cacheDir = getApplication<Application>().cacheDir
            if (file.length() > MemoryLimits.LARGE_FILE_WORKER_BYTES) {
                return@withContext compressViaWorker(record, dest, dpi, quality, targetBytes)
            }
            val done = withOperation(R.string.operation_compressing) { listener ->
                if (targetBytes != null) {
                    PdfTools.compressToTargetSize(file, dest, targetBytes, listener, cacheDir)
                } else {
                    PdfTools.compress(file, dest, dpi, quality, listener, cacheDir)
                }
                true
            } ?: return@withContext null
            if (!done) return@withContext null
            register(dest, dest.name)
        }

    /** Compresses via [LargeOperationWorker]; observes its progress into
     *  the shared operation dialog and registers the output on success.
     *  Returns null on failure / cancellation (notice posted). */
    private suspend fun compressViaWorker(
        record: PdfFile,
        dest: File,
        dpi: Float,
        quality: Int,
        targetBytes: Long?
    ): PdfFile? {
        val app = getApplication<Application>()
        val wm = WorkManager.getInstance(app)
        val request = OneTimeWorkRequestBuilder<LargeOperationWorker>()
            .setInputData(
                LargeOperationWorker.compressInput(pdfFile(record), dest, dpi, quality, targetBytes)
            )
            .build()
        currentWorkId = request.id
        cancelRequested.set(false)
        return try {
            // No await on the enqueue result: the poll loop below treats a
            // not-yet-present WorkInfo as "keep waiting".
            wm.enqueue(request)
            while (true) {
                delay(500)
                val info = wm.getWorkInfoById(request.id).get() ?: continue
                val progress = info.progress
                val total = progress.getInt(LargeOperationWorker.KEY_TOTAL, 0)
                if (total > 0) {
                    _operation.value = LongOperation(
                        R.string.operation_compressing,
                        progress.getInt(LargeOperationWorker.KEY_DONE, 0),
                        total,
                        LongOperation.Source.PDF
                    )
                }
                when (info.state) {
                    WorkInfo.State.SUCCEEDED -> {
                        _operation.value = null
                        currentWorkId = null
                        return register(dest, dest.name)
                    }
                    WorkInfo.State.FAILED -> {
                        dest.delete()
                        _operation.value = null
                        currentWorkId = null
                        val error = info.outputData.getString(LargeOperationWorker.KEY_ERROR)
                        _notice.value = if (error == "cancelled") {
                            app.getString(R.string.operation_cancelled)
                        } else {
                            app.getString(R.string.status_compress_failed)
                        }
                        return null
                    }
                    WorkInfo.State.CANCELLED -> {
                        dest.delete()
                        _operation.value = null
                        currentWorkId = null
                        _notice.value = app.getString(R.string.operation_cancelled)
                        return null
                    }
                    else -> {
                        if (cancelRequested.get()) wm.cancelWorkById(request.id)
                    }
                }
            }
        } catch (e: CancellationException) {
            wm.cancelWorkById(request.id)
            dest.delete()
            throw e
        } catch (e: Exception) {
            wm.cancelWorkById(request.id)
            dest.delete()
            _notice.value = app.getString(R.string.status_compress_failed)
            null
        } finally {
            _operation.value = null
            currentWorkId = null
        }
    }

    suspend fun editPages(
        record: PdfFile,
        order: List<Int>,
        rotations: Map<Int, Int>,
        deleted: Set<Int>
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "edited"))
            PdfTools.edit(pdfFile(record), order, rotations, deleted, dest)
            register(dest, dest.name)
        }
    }

    /**
     * Same combined edit as [editPages], but every page with an entry in
     * [edited] (page index → edit JPEG, see [pdfEditFile]) is replaced
     * by an image page built from that JPEG instead of importing the
     * original page — the existing image-page insertion pattern from
     * PdfTools.compress (PDImageXObject + PDPage + content stream), not
     * a new one. The original file is never overwritten; a missing edit
     * file falls back to the untouched page, so a cleared cache degrades
     * to "edit lost", never to a blank page. The image is fitted inside
     * the source page's DISPLAYED size (mediaBox, swapped when the
     * source rotation is 90/270° — the edited bitmap already includes
     * that rotation), aspect preserved and centred: a crop changes
     * framing, never stretches; a filter-only edit fills the box
     * exactly. The working-state rotation is applied to the new image
     * page exactly as [PdfTools.edit] applies it to an imported page.
     */
    suspend fun editPagesWithEdits(
        record: PdfFile,
        order: List<Int>,
        rotations: Map<Int, Int>,
        deleted: Set<Int>,
        edited: Map<Int, File>
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "edited"))
            PDDocument.load(pdfFile(record), MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                require(order.size == doc.numberOfPages) { "order must list every page once" }
                val keep = order.filter { it !in deleted }
                require(keep.isNotEmpty()) { "cannot delete every page" }
                PDDocument(MemoryUsageSetting.setupTempFileOnly()).use { out ->
                    keep.forEach { index ->
                        val editFile = edited[index]?.takeIf { it.isFile }
                        if (editFile != null) {
                            val src = doc.getPage(index)
                            val box = src.mediaBox
                            val rotated = (src.rotation % 180) != 0
                            val wPt = if (rotated) box.height else box.width
                            val hPt = if (rotated) box.width else box.height
                            val image = PDImageXObject.createFromFileByContent(editFile, out)
                            val page = PDPage(PDRectangle(wPt, hPt))
                            out.addPage(page)
                            val scale = minOf(wPt / image.width, hPt / image.height)
                            val dw = image.width * scale
                            val dh = image.height * scale
                            PDPageContentStream(out, page).use { cs ->
                                cs.drawImage(image, (wPt - dw) / 2f, (hPt - dh) / 2f, dw, dh)
                            }
                            val extra = rotations[index] ?: 0
                            if (extra % 90 == 0 && extra != 0) page.rotation = extra % 360
                        } else {
                            val imported = out.importPage(doc.getPage(index))
                            val extra = rotations[index] ?: 0
                            if (extra % 90 == 0 && extra != 0) {
                                imported.rotation = (imported.rotation + extra) % 360
                            }
                        }
                    }
                    out.save(dest)
                }
            }
            register(dest, dest.name)
        }
    }

    suspend fun protect(record: PdfFile, password: String): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "protected"))
            PdfSecurity.protectPdf(pdfFile(record), dest, password)
            register(dest, dest.name, expectedPageCount = record.pageCount)
        }
    }

    // ---- E-signature + annotations (v1) ----

    /** Adds a sticky-note annotation on [pageIndex]. New file, original kept. */
    suspend fun addNote(
        record: PdfFile,
        pageIndex: Int,
        text: String,
        position: PdfAnnotations.AnnotPosition
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "annotated"))
            PdfAnnotations.addStickyNote(pdfFile(record), pageIndex, text, position, dest)
            register(dest, dest.name)
        }
    }

    /**
     * Stamps a SAVED signature (from the signatures library) on EVERY
     * page of the PDF. New file, original kept. This is the library flow,
     * not the removed one-time manual signing (2026-12-08).
     */
    suspend fun stampSavedSignature(
        record: PdfFile,
        signature: Bitmap,
        position: PdfAnnotations.AnnotPosition,
        widthPt: Float = 180f
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "signed"))
            try {
                PdfAnnotations.stampAllPages(pdfFile(record), signature, position, widthPt, dest)
            } finally {
                if (!signature.isRecycled) signature.recycle()
            }
            register(dest, dest.name)
        }
    }

    /** Flattens freehand strokes (drawn over the page thumbnail) into [pageIndex]. */
    suspend fun addDrawing(
        record: PdfFile,
        pageIndex: Int,
        strokes: List<List<Pair<Float, Float>>>,
        imageW: Float,
        imageH: Float
    ): PdfFile? = withContext(Dispatchers.IO) {
        guardPdf(null) {
            val dest = uniqueFile(fileNameFor(record.name, "annotated"))
            PdfAnnotations.addDrawing(pdfFile(record), pageIndex, strokes, imageW, imageH, dest)
            register(dest, dest.name)
        }
    }

    /**
     * Renders a page thumbnail (cached). The cache key is the document
     * id, its lastModified and the page index, so an edited document
     * never serves a stale thumbnail. The cache never recycles entries
     * (P0-2), so the returned bitmap stays valid while cached; caller
     * must still NOT recycle it — the cache owns it. */
        suspend fun renderThumbnail(record: PdfFile, pageIndex: Int, dpi: Float = 96f): Bitmap? {
        val key = thumbKey(record, pageIndex)
        thumbCache.get(key)?.let { return it }
        // L2: disk cache (decoded on IO as RGB_565, then promoted to L1).
        val diskBitmap = withContext(Dispatchers.IO) {
            try {
                val file = thumbFile(record, pageIndex)
                if (file.exists()) {
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
                    BitmapFactory.decodeFile(file.absolutePath, opts)?.also { thumbCache.put(key, it) }
                } else null
            } catch (e: OutOfMemoryError) {
                com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.disk.oom pdf=${record.id} page=$pageIndex")
                null
            } catch (e: Exception) {
                null
            }
        }
        if (diskBitmap != null) return diskBitmap
        // Render via the native PdfRenderer session, serialized by thumbMutex.
        // Pages that scrolled off-screen while waiting are not rendered.
        return try {
            currentCoroutineContext().ensureActive()
            withContext(Dispatchers.IO) {
                thumbMutex.withLock {
                    currentCoroutineContext().ensureActive()
                    thumbCache.get(key)?.let { return@withLock it }
                    renderThumbnailLocked(record, pageIndex, key, dpi)
                }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.oom pdf=${record.id} page=$pageIndex")
            null
        } catch (e: Exception) {
            null
        }
    }

    // Synchronous L1-only read for grid cells: never does IO or rendering.
    fun peekThumbnail(record: PdfFile, pageIndex: Int): Bitmap? {
        return thumbCache.get(thumbKey(record, pageIndex))
    }

    // Must be called with thumbMutex held, on Dispatchers.IO.
    private fun renderThumbnailLocked(record: PdfFile, pageIndex: Int, key: String, dpi: Float): Bitmap? {
        val rendered = try {
            val renderer = openThumbRenderer(record)
            if (renderer == null || pageIndex !in 0 until renderer.pageCount) {
                null
            } else {
                val page = renderer.openPage(pageIndex)
                var pageBitmap: Bitmap? = null
                try {
                    val maxSide = 400
                    val scale = maxSide.toFloat() / maxOf(page.width, page.height).toFloat()
                    val width = maxOf(1, (page.width * scale).toInt())
                    val height = maxOf(1, (page.height * scale).toInt())
                    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
                    pageBitmap = bitmap
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                } catch (e: OutOfMemoryError) {
                    pageBitmap?.recycle()
                    throw e
                } catch (e: Exception) {
                    pageBitmap?.recycle()
                    throw e
                } finally {
                    page.close()
                }
            }
        } catch (e: OutOfMemoryError) {
            com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.render.oom pdf=${record.id} page=$pageIndex")
            return null
        } catch (e: Exception) {
            null
        }
        var bitmap = rendered
        if (bitmap == null) {
            // PdfRenderer may reject a file the PdfBox backend can still read.
            bitmap = try {
                PdfTools.renderPage(pdfFile(record), pageIndex, dpi)
            } catch (e: OutOfMemoryError) {
                com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.fallback.oom pdf=${record.id} page=$pageIndex")
                return null
            } catch (e: Exception) {
                null
            }
        }
        val source = bitmap ?: return null
        // Keep the cache bounded: downscale the PdfBox fallback to maxSide 400.
        val finalBitmap = try {
            if (maxOf(source.width, source.height) > 400) {
                val scale = 400f / maxOf(source.width, source.height).toFloat()
                val scaled = Bitmap.createScaledBitmap(
                    source,
                    maxOf(1, (source.width * scale).toInt()),
                    maxOf(1, (source.height * scale).toInt()),
                    true
                )
                source.recycle()
                scaled
            } else source
        } catch (e: OutOfMemoryError) {
            if (!source.isRecycled) source.recycle()
            com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.scale.oom pdf=${record.id} page=$pageIndex")
            return null
        }
        try {
            val file = thumbFile(record, pageIndex)
            file.parentFile?.mkdirs()
            java.io.FileOutputStream(file).use { out ->
                if (!finalBitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)) file.delete()
            }
        } catch (e: OutOfMemoryError) {
            thumbFile(record, pageIndex).delete()
            if (!finalBitmap.isRecycled) finalBitmap.recycle()
            com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.cachewrite.oom pdf=${record.id} page=$pageIndex")
            return null
        } catch (e: Exception) {
            thumbFile(record, pageIndex).delete()
        }
        try {
            thumbCache.put(key, finalBitmap)
        } catch (e: OutOfMemoryError) {
            if (!finalBitmap.isRecycled) finalBitmap.recycle()
            com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.thumbnail.lru.oom pdf=${record.id} page=$pageIndex")
            return null
        }
        return finalBitmap
    }

    // ---- PDF-page editing (mvp-7) ----

    /** Edit JPEG for one PDF page: cacheDir/pdf-edits/<pdfId>/page_<n>.jpg.
     *  A file, so it survives rotation and navigation; the detail
     *  screen's working state holds only this path, never a bitmap. */
    fun pdfEditFile(pdfId: String, pageIndex: Int): File {
        val safeId = pdfId.filter { it.isDigit() }.ifBlank { "0" }
        return File(
            File(getApplication<Application>().cacheDir, "pdf-edits/$safeId").apply { mkdirs() },
            "page_$pageIndex.jpg"
        )
    }

    /**
     * Renders one page for the full-page viewer at the requested [dpi] in
      * [Bitmap.Config.ARGB_8888], bounded to [PDF_EDIT_MAX_SIDE] on the longest
       * side so a big page does not OOM the viewer. Unlike [renderThumbnail],
        * this never downscales to the 400px thumbnail size and never touches
         * [thumbCache] or the disk thumbnail cache. The caller owns the returned
          * bitmap - never recycle a displayed bitmap.
          */
    suspend fun renderPageForViewer(record: PdfFile, pageIndex: Int, dpi: Float = 150f): Bitmap? {
        return withContext(Dispatchers.IO) {
            thumbMutex.withLock {
                val file = pdfFile(record)
                val renderer = try {
                    openThumbRenderer(record)
                } catch (e: OutOfMemoryError) {
                    com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.viewer.open.oom pdf=${record.id}")
                    return@withLock null
                }
                if (renderer != null) {
                    var renderedBitmap: Bitmap? = null
                    try {
                        val page = renderer.openPage(pageIndex)
                        try {
                            val width = (page.width * dpi / 72f).toInt().coerceAtLeast(1)
                            val height = (page.height * dpi / 72f).toInt().coerceAtLeast(1)
                            val scale = if (maxOf(width, height) > PDF_EDIT_MAX_SIDE) {
                                PDF_EDIT_MAX_SIDE.toFloat() / maxOf(width, height)
                            } else {
                                1f
                            }
                            val bitmap = Bitmap.createBitmap(
                                maxOf(1, (width * scale).toInt()),
                                maxOf(1, (height * scale).toInt()),
                                Bitmap.Config.ARGB_8888
                            )
                            renderedBitmap = bitmap
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            return@withLock bitmap
                        } finally {
                            page.close()
                        }
                    } catch (e: CancellationException) {
                        renderedBitmap?.recycle()
                        throw e
                    } catch (e: OutOfMemoryError) {
                        renderedBitmap?.recycle()
                        com.qirtas.scanner.diagnostics.Crumbs.mark("pdf.viewer.render.oom pdf=${record.id} page=$pageIndex")
                        return@withLock null
                    } catch (e: Exception) {
                        renderedBitmap?.recycle()
                        null
                    }
                }
                // Fallback: PdfBox, for files the platform renderer cannot open.
                val fallback = try {
                    PdfTools.renderPage(file, pageIndex, dpi)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    null
                } catch (e: Exception) {
                    null
                } ?: return@withLock null
                val longest = maxOf(fallback.width, fallback.height)
                if (longest <= PDF_EDIT_MAX_SIDE) return@withLock fallback
                try {
                    val scale = PDF_EDIT_MAX_SIDE.toFloat() / longest
                    val down = Bitmap.createScaledBitmap(
                        fallback,
                        (fallback.width * scale).toInt().coerceAtLeast(1),
                        (fallback.height * scale).toInt().coerceAtLeast(1),
                        true
                        )
                    fallback.recycle()
                    down
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    fallback.recycle()
                    null
                } catch (e: Exception) {
                    fallback.recycle()
                    null
                }
            }
        }
    }
    
    /**
     * Renders one page for the editor at [PDF_EDIT_DPI], bounded to
     * [PDF_EDIT_MAX_SIDE] on the longest side (same OOM rule as the
     * scan review: the render is downscaled, never held full-res
     * alongside the working copies). Caller owns the bitmap.
     */
    suspend fun renderPageForEdit(record: PdfFile, pageIndex: Int, dpi: Float = PDF_EDIT_DPI): Bitmap? =
        withContext(Dispatchers.IO) {
            val bmp = try {
                PdfTools.renderPage(pdfFile(record), pageIndex, dpi)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: Exception) {
                null
            } ?: return@withContext null
            val longest = maxOf(bmp.width, bmp.height)
            if (longest <= PDF_EDIT_MAX_SIDE) return@withContext bmp
            try {
                val scale = PDF_EDIT_MAX_SIDE.toFloat() / longest
                val down = Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                bmp.recycle()
                down
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                bmp.recycle()
                null
            } catch (e: Exception) {
                bmp.recycle()
                null
            }
        }

    /**
     * Bounded decode of an edit JPEG (same bounds-first +
     * power-of-two inSampleSize pattern as ScannerViewModel.loadBitmap,
     * with the OOM retry). Caller owns the bitmap.
     */
    suspend fun decodeBounded(file: File, maxSide: Int = PDF_EDIT_MAX_SIDE): Bitmap? =
        withContext(Dispatchers.IO) {
            var attemptMaxSide = maxSide
            repeat(3) {
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    val longest = maxOf(bounds.outWidth, bounds.outHeight)
                    if (longest <= 0) return@withContext null
                    var sample = 1
                    while (longest / sample > attemptMaxSide) sample *= 2
                    return@withContext BitmapFactory.decodeFile(
                        file.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sample }
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    System.gc()
                    attemptMaxSide /= 2
                    if (attemptMaxSide < 256) return@withContext null
                } catch (e: Exception) {
                    return@withContext null
                }
            }
            null
        }

    /**
     * Writes an edited page bitmap to its edit file (atomic replace:
     * temp file in the same directory, fsync, rename — a crash
     * mid-write leaves the previous edit untouched). Returns the file,
     * or null on failure.
     */
    suspend fun savePdfEditBitmap(pdfId: String, pageIndex: Int, bitmap: Bitmap): File? =
        withContext(Dispatchers.IO) {
            try {
                val dest = pdfEditFile(pdfId, pageIndex)
                val tmp = File(dest.parentFile, "${dest.name}.tmp-${System.nanoTime()}")
                try {
                    FileOutputStream(tmp).use { out ->
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)) {
                            throw IOException("JPEG encoder failed")
                        }
                        out.fd.sync()
                    }
                    if (tmp.length() == 0L || !tmp.renameTo(dest)) {
                        tmp.delete()
                        null
                    } else dest
                } catch (e: OutOfMemoryError) {
                    tmp.delete()
                    null
                } catch (e: Exception) {
                    tmp.delete()
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
        }

    /**
     * Exports every page of the PDF as a JPG in Downloads/Qirtas.
     * STREAMING (large-files study + stress test): renders ONE page at
     * a time via [PdfTools.renderPage], writes it, recycles it — never
     * the old whole-document bitmap list, which OOMs at ~31 pages
     * @150 DPI under a 512 MB heap (stress-test badpath mode).
     * Returns the count (0 when refused / cancelled / empty).
     */
    suspend fun exportPagesAsImages(record: PdfFile, dpi: Float = 150f): Int =
        withContext(Dispatchers.IO) {
            val file = pdfFile(record)
            val pageCount = PdfTools.pageCount(file)
            if (pageCount <= 0) return@withContext 0
            if (guardRefuses(file.length(), pageCount)) return@withContext 0
            cancelRequested.set(false)
            var count = 0
            try {
                for (i in 0 until pageCount) {
                    val bmp = PdfTools.renderPage(file, i, dpi) ?: continue
                    try {
                        if (saveImageToPictures("${record.name}-p${i + 1}.jpg", "image/jpeg") { out ->
                                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                            }) count++
                    } finally {
                        bmp.recycle()
                    }
                    _operation.value = LongOperation(
                        R.string.operation_exporting_images,
                        i + 1,
                        pageCount,
                        LongOperation.Source.PDF
                    )
                    if (cancelRequested.get()) throw OperationCancelledException()
                }
            } catch (e: OperationCancelledException) {
                _notice.value =
                    getApplication<Application>().getString(R.string.operation_cancelled)
            } finally {
                _operation.value = null
            }
            count
        }

    private fun queryDisplayName(
        resolver: android.content.ContentResolver,
        uri: Uri
    ): String? {
        return try {
            resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        } catch (e: Exception) {
            null
        }
    }
}
