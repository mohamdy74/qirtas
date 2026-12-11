package com.qirtas.scanner.ui.screens

import android.content.ContentValues
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.MediaStore
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.data.Page
import com.qirtas.scanner.data.Tag
import com.qirtas.scanner.docx.DocxExporter
import com.qirtas.scanner.ui.ScannerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Document detail: pages, per-page OCR, export (PDF / JPG / TXT / DOCX),
 * share via the system share sheet, optional PDF password.
 * v1 additions: tags + folder picker, signature-stamp toggle on PDF
 * export (saved-signature library), smart-receipt "add to expenses".
 * Everything local; the only network-free share path is the OS share sheet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DocumentScreen(
    docId: String,
    onBack: () -> Unit,
    // Parity gap 8 (re-edit): the coordinator wires this to navigate
    // to the Review screen for the pageId. Default keeps existing
    // call sites compiling.
    onEditPage: (String) -> Unit = {},
    viewModel: ScannerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember { mutableStateOf("") }
    var folderId by remember { mutableStateOf<Long?>(null) }
    var pages by remember { mutableStateOf<List<Page>>(emptyList()) }
    var tags by remember { mutableStateOf<List<Tag>>(emptyList()) }
    var newTag by rememberSaveable { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var stampSignature by rememberSaveable {
        mutableStateOf(SignatureStampManager.isAutoStamp(context))
    }
    val folders by viewModel.folders.collectAsState()
    val hasSavedSignature = remember { SignatureStampManager.hasSignature(context) }

    // Metadata only — page images are decoded lazily, at display size,
    // by the visible LazyColumn rows below. Decoding every page
    // full-res into a map OOMs on multi-page documents (~2.4 GB for
    // 50 12MP pages) and was never recycled.
    fun load() {
        scope.launch {
            val id = docId.toLongOrNull() ?: return@launch
            val doc = viewModel.documentById(id)
            title = doc?.title ?: ""
            folderId = doc?.folderId
            val ps = viewModel.pagesOf(id)
            pages = ps
            tags = viewModel.tagsOf(id)
        }
    }

    LaunchedEffect(docId) { load() }

    // Re-edit return: reload when the screen resumes so a page saved
    // from Review shows its new image instead of the stale decoded one.
    // (load() is an idempotent DB read, so the extra run on first
    // composition is harmless.)
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) load()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    /** OCR text of every page (runs OCR first where it is missing). */
    suspend fun allOcrTexts(): List<String> {
        val id = docId.toLongOrNull() ?: return emptyList()
        val ps = viewModel.pagesOf(id)
        val texts = mutableListOf<String>()
        for (p in ps) {
            val page = viewModel.pageById(p.id) ?: p
            val text = if (page.ocrDone) page.ocrText
            else viewModel.runOcr(page)?.text ?: ""
            texts += text
        }
        // Refresh page metadata (newly OCR'd text) from Room only —
        // never decode the page images again.
        pages = viewModel.pagesOf(id)
        return texts
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title)
        // Folder picker (v1).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = folderId == null,
                onClick = {
                    docId.toLongOrNull()?.let { viewModel.setDocumentFolder(it, null) }
                    folderId = null
                },
                label = { Text(stringResource(R.string.folder_all)) }
            )
            folders.forEach { folder ->
                FilterChip(
                    selected = folderId == folder.id,
                    onClick = {
                        docId.toLongOrNull()?.let { viewModel.setDocumentFolder(it, folder.id) }
                        folderId = folder.id
                    },
                    label = { Text(folder.name) }
                )
            }
        }
        // Tags (v1).
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.Center
        ) {
            tags.forEach { tag ->
                FilterChip(
                    selected = true,
                    onClick = {
                        docId.toLongOrNull()?.let { id ->
                            viewModel.removeTag(id, tag)
                            scope.launch { tags = viewModel.tagsOf(id) }
                        }
                    },
                    label = { Text(tag.name) },
                    trailingIcon = {
                        Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                )
            }
            OutlinedTextField(
                value = newTag,
                onValueChange = { newTag = it },
                label = { Text(stringResource(R.string.tag_add_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(0.5f)
            )
            Button(onClick = {
                docId.toLongOrNull()?.let { id ->
                    viewModel.addTag(id, newTag)
                    newTag = ""
                    scope.launch { tags = viewModel.tagsOf(id) }
                }
            }) { Text(stringResource(R.string.tag_add_button)) }
        }
        // Export actions: 2-column grid, one label line per button.
        // The old 3-per-Row layout let labels wrap mid-word ("Add to"
        // "expenses" split over 5 lines) with wildly uneven pill heights.
        // Each button is weight(1f) + fixed 48.dp, so both columns share
        // the width and every pill is the same height; the label is
        // single-line with ellipsis as a safety net. Width check at
        // 360dp: content 328dp - 8dp gap = 160dp/button, minus 24dp
        // content padding = ~136dp for text; the longest labels
        // ("Export text (OCR)", 17 chars; "Add to expenses", 15 chars;
        // Arabic "قراءة كل الصفحات")
        // fit at the default 14sp label size, ellipsis only if a font
        // scale pushes them over. A full-width stack would cost ~168dp
        // more vertical space above the page list; the grid keeps the
        // الشبكة الزاهية grid language.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch {
                    val id = docId.toLongOrNull() ?: return@launch
                    val name = viewModel.exportPdfToDownloads(id, password.ifBlank { null }, stamp = stampSignature)
                    status = if (name != null) context.getString(R.string.status_pdf_saved, name)
                    else context.getString(R.string.status_pdf_failed)
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.export_pdf), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    try {
                    pages.forEachIndexed { i, p ->
                        // A bounded decode (maxSide 3000) is used here (export quality),
                        // one page at a time from the file, recycled after
                        // writing — never a whole-document bitmap map.
                        val bmp = viewModel.loadBitmap(viewModel.pageFile(p), maxSide = 3000)
                            ?: return@forEachIndexed
                        try {
                            val values = ContentValues().apply {
                                put(MediaStore.MediaColumns.DISPLAY_NAME, "${title}_p${i + 1}.jpg")
                                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Qirtas")
                            }
                            val uri = context.contentResolver.insert(
                                MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values
                            ) ?: return@forEachIndexed
                            context.contentResolver.openOutputStream(uri)?.use {
                                bmp.compress(Bitmap.CompressFormat.JPEG, 92, it)
                            }
                        } finally {
                            bmp.recycle()
                        }
                    }
                    withContext(Dispatchers.Main) { status = context.getString(R.string.status_jpg_saved) }
                    } catch (e: Throwable) {
                        withContext(Dispatchers.Main) { status = "JPG export failed" }
                    }
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.export_jpg), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val text = pages.joinToString("\n\n--- page break ---\n\n") { it.ocrText }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "$title.txt")
                        put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Qirtas")
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Files.getContentUri("external"), values
                    )
                    uri?.let {
                        context.contentResolver.openOutputStream(it)?.use { out ->
                            out.write(text.toByteArray())
                        }
                    }
                    withContext(Dispatchers.Main) { status = context.getString(R.string.status_txt_saved) }
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.export_txt), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            Button(onClick = {
                scope.launch {
                    val id = docId.toLongOrNull() ?: return@launch
                    val n = viewModel.runOcrAll(id)
                    status = viewModel.consumeNotice()
                        ?: context.getString(R.string.status_ocr_all_done, n)
                    load()
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.ocr_all_button), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val texts = allOcrTexts()
                    if (texts.all { it.isBlank() }) {
                        withContext(Dispatchers.Main) {
                            status = context.getString(R.string.status_no_ocr_for_docx)
                        }
                        return@launch
                    }
                    val fileName = "${title.ifBlank { "document" }}.docx"
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Qirtas")
                    }
                    val uri = context.contentResolver.insert(
                        MediaStore.Files.getContentUri("external"), values
                    )
                    if (uri == null) {
                        withContext(Dispatchers.Main) {
                            status = context.getString(R.string.status_docx_failed)
                        }
                        return@launch
                    }
                    val tmp = File(context.cacheDir, "export.docx")
                    DocxExporter.exportDocx(texts, tmp)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        tmp.inputStream().use { it.copyTo(out) }
                    }
                    withContext(Dispatchers.Main) {
                        status = context.getString(R.string.status_docx_saved, fileName)
                    }
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.export_docx), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val id = docId.toLongOrNull() ?: return@launch
                    val texts = allOcrTexts()
                    val expense = viewModel.addExpenseFromReceipt(id, texts.joinToString("\n"))
                    withContext(Dispatchers.Main) {
                        status = if (expense != null) {
                            context.getString(
                                R.string.expense_saved,
                                expense.storeName.ifBlank { "—" },
                                expense.amount,
                                expense.currency
                            )
                        } else context.getString(R.string.expense_no_amount)
                    }
                }
            }, modifier = Modifier.weight(1f).height(48.dp), contentPadding = PaddingValues(horizontal = 12.dp)) { Text(stringResource(R.string.add_to_expenses), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        }
        if (hasSavedSignature) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(
                    checked = stampSignature,
                    onCheckedChange = { stampSignature = it }
                )
                Text(stringResource(R.string.stamp_signature_label))
            }
        }
        OutlinedTextField(
            value = password,
            onValueChange = { password = it },
            label = { Text(stringResource(R.string.pdf_password_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Button(onClick = {
            scope.launch {
                val id = docId.toLongOrNull() ?: return@launch
                // Drop stale export files so the share below picks the fresh one.
                val shareDir = File(context.cacheDir, "shared")
                listOf("export_${id}.pdf", "export_${id}_stamped.pdf", "export_${id}_protected.pdf")
                    .forEach { File(shareDir, it).delete() }
                val name = viewModel.exportPdfToDownloads(id, password.ifBlank { null }, stamp = stampSignature)
                if (name == null) { status = context.getString(R.string.status_share_failed); return@launch }
                val file = listOf("export_${id}_protected.pdf", "export_${id}_stamped.pdf", "export_${id}.pdf")
                    .map { File(File(context.cacheDir, "shared"), it) }
                    .firstOrNull { it.exists() } ?: File(context.cacheDir, "export_${id}.pdf")
                try {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, context.getString(R.string.share_pdf_button)))
                } catch (e: Exception) {
                    status = context.getString(R.string.status_share_failed)
                }
            }
        }, modifier = Modifier.height(48.dp)) { Text(stringResource(R.string.share_pdf_button), maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
        if (status.isNotEmpty()) Text(status)
        }
        }
        items(pages, key = { it.id }) { page ->
                // Display-size only: the row decodes its own page scaled
                // to at most ~1024 px on the longest side and recycles it
                // when the row leaves composition. Only visible rows hold
                // a bitmap; full-res decode stays in OCR/export paths.
                val pageFile = viewModel.pageFile(page)
                val fileVersion = pageFile.lastModified()
                var bmp by remember(page.id, fileVersion) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(page.id, fileVersion) {
                    val decoded = withContext(Dispatchers.IO) {
                        decodeScaled(pageFile)
                    }
                    if (decoded != null) {
                        // Never recycle a displayed bitmap (see
                        // PdfDetailScreen): dropping the reference
                        // lets the GC reclaim the pixels.
                        bmp = decoded
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    bmp?.takeIf { !it.isRecycled }?.let { pageBmp ->
                        androidx.compose.foundation.Image(
                            bitmap = pageBmp.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .size(240.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            scope.launch {
                                val result = viewModel.runOcr(page)
                                status = if (result != null) context.getString(R.string.status_ocr_done, result.text.length)
                                else context.getString(R.string.status_ocr_unavailable)
                                load()
                            }
                        }) { Text(stringResource(R.string.run_ocr_button)) }
                        // Parity gap 8 (re-edit): reopen this page in the
                        // Review screen for re-crop / re-filter.
                        Button(onClick = { onEditPage(page.id.toString()) }) {
                            Text(stringResource(R.string.docedit_edit_page))
                        }
                    }
                    if (page.ocrText.isNotEmpty()) Text(page.ocrText)
                }
            }
        item {
            Button(onClick = onBack) { Text(stringResource(R.string.back)) }
        }
    }
}

/**
 * Decodes [file] scaled so its longest side is at most [maxSide] px
 * (power-of-two inSampleSize from a bounds-only first pass). Used for
 * on-screen display only — OCR and export still decode full-res from
 * the file directly.
 */
private fun decodeScaled(file: File, maxSide: Int = 1024): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val longest = maxOf(bounds.outWidth, bounds.outHeight)
    if (longest <= 0) return null
    var sample = 1
    while (longest / sample > maxSide) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    return BitmapFactory.decodeFile(file.absolutePath, opts)
}
