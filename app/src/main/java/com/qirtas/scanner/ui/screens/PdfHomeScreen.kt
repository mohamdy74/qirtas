package com.qirtas.scanner.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CallMerge
import androidx.compose.material.icons.filled.CallSplit
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Reorder
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.LanguageManager
import com.qirtas.scanner.R
import com.qirtas.scanner.ThemeManager
import com.qirtas.scanner.pdf.PdfTools
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import com.qirtas.scanner.ui.pdfMeta
import com.qirtas.scanner.ui.ScannerViewModel
import com.qirtas.scanner.ui.theme.TileAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Direction 3, final variant (الشبكة الزاهية): a vibrant grid of the ten
 * v1 tools on the first screen — Scan + the eight PDF tools + OCR —
 * drawn vector icons on vibrant tints, mini file cards for recent files,
 * bottom navigation (in MainActivity). Arabic default, full RTL.
 * Layouts use start/end only; the grid mirrors automatically in RTL.
 */
private enum class SinglePdfTool { EXPORT_IMAGES, SPLIT, COMPRESS, PROTECT, REORDER, ROTATE }

private sealed interface OcrUiState {
    data object Idle : OcrUiState
    data object Running : OcrUiState
    data class Done(val text: String) : OcrUiState
    data object NoText : OcrUiState
    data object Failed : OcrUiState
}

private data class ToolTileData(
    val accent: TileAccent,
    val icon: ImageVector,
    val titleRes: Int,
    val descRes: Int,
    val onClick: () -> Unit
)

@Composable
fun PdfHomeScreen(
    onPdfClick: (Long) -> Unit,
    onScanClick: () -> Unit,
    onViewAllFiles: () -> Unit,
    onReviewFirstPage: (Long) -> Unit = {},
    onOpenPdfDetail: (Long) -> Unit = onPdfClick,
    pdfViewModel: PdfViewModel = viewModel(),
    scannerViewModel: ScannerViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdfs by pdfViewModel.pdfs.collectAsState()
    val isDark by ThemeManager.isDark.collectAsState()
    var status by remember { mutableStateOf("") }
    var previewRecord by remember { mutableStateOf<com.qirtas.scanner.data.PdfFile?>(null) }
    var pendingTool by remember { mutableStateOf<SinglePdfTool?>(null) }
    var pickForMerge by remember { mutableStateOf(false) }
    var ocrState by remember { mutableStateOf<OcrUiState>(OcrUiState.Idle) }

    fun runOcrOnUri(uri: Uri) {
        ocrState = OcrUiState.Running
        scope.launch(Dispatchers.IO) {
            // OOM fix (2026-12-09): the image branch decoded the
            // full-resolution photo and never recycled it — a 50MP
            // gallery photo is a ~200 MB bitmap, and OCR downscales
            // to 960 px internally, so the full-res decode was pure
            // waste. Bounded to 2048 px and recycled in `finally` on
            // every path. OutOfMemoryError is caught too (it is an
            // Error, not an Exception — the old catch missed it).
            val bitmap: Bitmap? = try {
                val type = context.contentResolver.getType(uri) ?: ""
                if (type.startsWith("image/")) {
                    decodeUriBounded(context, uri, maxSide = 2048)
                } else {
                    // PDF: render the first page, then OCR it.
                    val tmp = File(context.cacheDir, "ocr-source.pdf")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        }
                        PdfTools.renderPage(tmp, 0, 150f)
                    } finally {
                        tmp.delete()
                    }
                }
            } catch (e: OutOfMemoryError) {
                null
            } catch (e: Exception) {
                null
            }
            val result = try {
                bitmap?.let { scannerViewModel.runOcrOnBitmap(it) }
            } finally {
                bitmap?.let { if (!it.isRecycled) it.recycle() }
            }
            withContext(Dispatchers.Main) {
                ocrState = when {
                    bitmap == null || result == null -> OcrUiState.Failed
                    result.text.isBlank() -> OcrUiState.NoText
                    else -> OcrUiState.Done(result.text)
                }
            }
        }
    }

    // Picker bypass (v0.1.0-mvp-6): the Activity Result registry is broken
    // on this device — pickers open via PickerBypass (startActivityForResult
    // with small explicit codes) instead of launcher.launch().
    fun onImagesPicked(uris: List<Uri>) {        if (uris.isEmpty()) return
        // Imported images go through Review (crop + filters) first, like
        // captured photos — filters apply before OCR and PDF export.
        scope.launch {
            val first = scannerViewModel.importImagesForReview(uris)
            if (first == null) status = context.getString(R.string.status_import_failed)
            else onReviewFirstPage(first)
        }
    }
    fun onPdfsPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            if (pickForMerge) {
                pickForMerge = false
                val ids = uris.mapNotNull { pdfViewModel.importSinglePdf(it)?.id }
                if (ids.size < 2) {
                    status = context.getString(R.string.status_choose_pdf_first)
                    return@launch
                }
                val merged = pdfViewModel.merge(ids)
                if (merged != null) {
                    status = context.getString(R.string.status_merged_saved)
                    onPdfClick(merged.id)
                } else status = pdfViewModel.consumeNotice()
                    ?: context.getString(R.string.status_import_failed)
            } else {
                val n = pdfViewModel.importPdfs(uris)
                status = context.resources.getQuantityString(
                    R.plurals.imported_count, n, n
                )
            }
        }
    }
    fun onSinglePdfPicked(uri: Uri?) {
        val tool = pendingTool ?: return
        pendingTool = null
        if (uri == null) return
        scope.launch {
            val record = pdfViewModel.importSinglePdf(uri)
            if (record != null) onOpenPdfDetail(record.id)
            else status = context.getString(R.string.status_import_failed)
        }
    }
    fun onOcrPicked(uri: Uri?) {
        if (uri != null) runOcrOnUri(uri)
    }

    // Shared picker guard (SafeLaunch.kt): shows a message instead of
    // killing the app when a system picker is missing/broken.
    val safeLaunch = { l: () -> Unit -> context.safeLaunch(l) { status = it } }

    fun pickSinglePdf(tool: SinglePdfTool) {
        pendingTool = tool
        val activity = context as Activity
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/pdf"
        }
        if (!safeLaunch {
            PickerBypass.launch(activity, intent, PickerCodes.HOME_SINGLE_PDF) { _, data ->
                onSinglePdfPicked(data?.data)
            }
        }) {
            pendingTool = null
        }
    }

    val tools = listOf(
        ToolTileData(TileAccent.BLUE, Icons.Filled.PhotoCamera, R.string.tool_scan, R.string.tool_scan_desc, onScanClick),
        ToolTileData(TileAccent.GREEN, Icons.Filled.Image, R.string.import_images, R.string.tool_images_pdf_desc) {
            safeLaunch {
                PickerBypass.launch(
                    context as Activity,
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "image/*"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    },
                    PickerCodes.HOME_IMAGES
                ) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) onImagesPicked(data.pickUris())
                }
            }
        },
        ToolTileData(TileAccent.VIOLET, Icons.Filled.Collections, R.string.export_images, R.string.tool_pdf_images_desc) {
            pickSinglePdf(SinglePdfTool.EXPORT_IMAGES)
        },
        ToolTileData(TileAccent.AMBER, Icons.Filled.CallMerge, R.string.tool_merge, R.string.tool_merge_desc) {
            pickForMerge = true
            safeLaunch {
                PickerBypass.launch(
                    context as Activity,
                    Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = "application/pdf"
                        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                    },
                    PickerCodes.HOME_PDFS
                ) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) onPdfsPicked(data.pickUris())
                    else pickForMerge = false
                }
            }
        },
        ToolTileData(TileAccent.CORAL, Icons.Filled.CallSplit, R.string.split_button, R.string.tool_split_desc) {
            pickSinglePdf(SinglePdfTool.SPLIT)
        },
        ToolTileData(TileAccent.BLUE, Icons.Filled.Compress, R.string.compress_button, R.string.tool_compress_desc) {
            pickSinglePdf(SinglePdfTool.COMPRESS)
        },
        ToolTileData(TileAccent.GREEN, Icons.Filled.Reorder, R.string.pages_section, R.string.tool_reorder_desc) {
            pickSinglePdf(SinglePdfTool.REORDER)
        },
        ToolTileData(TileAccent.VIOLET, Icons.Filled.RotateRight, R.string.rotate_page, R.string.tool_rotate_desc) {
            pickSinglePdf(SinglePdfTool.ROTATE)
        },
        ToolTileData(TileAccent.AMBER, Icons.Filled.Lock, R.string.protect_button, R.string.tool_protect_desc) {
            pickSinglePdf(SinglePdfTool.PROTECT)
        },
        ToolTileData(TileAccent.CORAL, Icons.Filled.TextFields, R.string.tool_ocr, R.string.tool_ocr_desc) {
            safeLaunch {
                PickerBypass.launch(
                    context as Activity,
                    Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = "*/*"
                        putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "application/pdf"))
                    },
                    PickerCodes.HOME_OCR
                ) { resultCode, data ->
                    if (resultCode == Activity.RESULT_OK) onOcrPicked(data?.data)
                }
            }
        }
    )

    val recent = remember(pdfs) { pdfs.take(5) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            // One name, in the current UI language: قرطاس in Arabic,
            // QIRTAS in English — never both at once.
            Text(
                text = if (LanguageManager.currentTag(context) == LanguageManager.ARABIC) "قرطاس" else "QIRTAS",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Black,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
        items(tools.chunked(2)) { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                row.forEach { tool ->
                    ToolTile(
                        tool = tool,
                        isDark = isDark,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (row.size == 1) Box(modifier = Modifier.weight(1f))
            }
        }
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.recent_files),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                TextButton(onClick = onViewAllFiles) {
                    Text(stringResource(R.string.view_all))
                }
            }
        }
        if (recent.isEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.empty_pdfs))
                    Button(onClick = {
                        safeLaunch {
                            PickerBypass.launch(
                                context as Activity,
                                Intent(Intent.ACTION_GET_CONTENT).apply {
                                    type = "application/pdf"
                                    putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                                },
                                PickerCodes.HOME_PDFS
                            ) { resultCode, data ->
                                if (resultCode == Activity.RESULT_OK) onPdfsPicked(data.pickUris())
                            }
                        }
                    }) {
                        Text(stringResource(R.string.import_pdf_button))
                    }
                }
            }
        } else {
            items(recent) { record ->
                MiniFileCard(
                    record = record,
                    pdfViewModel = pdfViewModel,
                    onClick = { onPdfClick(record.id) },
                    onLongClick = { previewRecord = record }
                )
            }
        }
        if (status.isNotEmpty()) {
            item {
                Text(
                    text = status,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
        item { Box(modifier = Modifier.height(8.dp)) }
    }

    // OCR result dialog.
    when (val state = ocrState) {
        is OcrUiState.Idle -> Unit
        is OcrUiState.Running -> {
            AlertDialog(
                onDismissRequest = { ocrState = OcrUiState.Idle },
                title = { Text(stringResource(R.string.ocr_title)) },
                text = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                        Text(stringResource(R.string.ocr_running))
                    }
                },
                confirmButton = {
                    TextButton(onClick = { ocrState = OcrUiState.Idle }) {
                        Text(stringResource(R.string.ocr_close))
                    }
                }
            )
        }
        is OcrUiState.Done -> {
            AlertDialog(
                onDismissRequest = { ocrState = OcrUiState.Idle },
                title = { Text(stringResource(R.string.ocr_title)) },
                text = {
                    SelectionContainer {
                        Text(
                            text = state.text,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(320.dp)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { ocrState = OcrUiState.Idle }) {
                        Text(stringResource(R.string.ocr_close))
                    }
                },
                dismissButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                as ClipboardManager
                            clipboard.setPrimaryClip(
                                ClipData.newPlainText("ocr", state.text)
                            )
                            status = context.getString(R.string.ocr_copied)
                        }) { Text(stringResource(R.string.ocr_copy)) }
                        TextButton(onClick = {
                            scope.launch(Dispatchers.IO) {
                                val values = ContentValues().apply {
                                    put(MediaStore.MediaColumns.DISPLAY_NAME, "Qirtas-ocr.txt")
                                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Qirtas")
                                }
                                val uri = context.contentResolver.insert(
                                    MediaStore.Files.getContentUri("external"), values
                                )
                                uri?.let {
                                    context.contentResolver.openOutputStream(it)?.use { out ->
                                        out.write(state.text.toByteArray())
                                    }
                                }
                                withContext(Dispatchers.Main) {
                                    status = context.getString(R.string.ocr_saved_txt)
                                    ocrState = OcrUiState.Idle
                                }
                            }
                        }) { Text(stringResource(R.string.ocr_save_txt)) }
                    }
                }
            )
        }
        is OcrUiState.NoText, is OcrUiState.Failed -> {
            AlertDialog(
                onDismissRequest = { ocrState = OcrUiState.Idle },
                title = { Text(stringResource(R.string.ocr_title)) },
                text = {
                    Text(
                        stringResource(
                            if (state is OcrUiState.NoText) R.string.ocr_no_text
                            else R.string.ocr_failed
                        )
                    )
                },
                confirmButton = {
                    TextButton(onClick = { ocrState = OcrUiState.Idle }) {
                        Text(stringResource(R.string.ocr_close))
                    }
                }
            )
        }
    }

    // Batch 4: long-press quick preview on a recent file.
    previewRecord?.let { record ->
        QuickPreviewDialog(
            record = record,
            viewModel = pdfViewModel,
            onOpen = {
                previewRecord = null
                onPdfClick(record.id)
            },
            onDismiss = { previewRecord = null }
        )
    }
}

/**
 * OOM fix (2026-12-09): decodes a content URI bounded to [maxSide] px
 * (power-of-two inSampleSize from a bounds-only first pass). Same
 * pattern as ScannerViewModel.loadBitmap, but over a content URI
 * instead of a File. Null on any failure, including OutOfMemoryError.
 */
private fun decodeUriBounded(
    context: Context,
    uri: Uri,
    maxSide: Int = 2048
): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        if (longest <= 0) return null
        var sample = 1
        while (longest / sample > maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        }
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: Exception) {
        null
    }
}

@Composable
private fun ToolTile(
    tool: ToolTileData,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    val bg = if (isDark) TileAccent.DarkTileSurface else tool.accent.lightTint
    val iconColor = if (isDark) tool.accent.darkIcon else tool.accent.lightIcon
    Surface(
        onClick = tool.onClick,
        color = bg,
        shape = RoundedCornerShape(16.dp),
        modifier = modifier.height(128.dp)
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = tool.icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(32.dp)
            )
            Text(
                text = stringResource(tool.titleRes),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1
            )
            Text(
                text = stringResource(tool.descRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MiniFileCard(
    record: com.qirtas.scanner.data.PdfFile,
    pdfViewModel: PdfViewModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit = {}
) {
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(record.id) {
        thumb = pdfViewModel.renderThumbnail(record, 0)
    }
    val context = LocalContext.current
    val meta = pdfMeta(context, record)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val bg = MaterialTheme.colorScheme.surfaceVariant
        Box(
            modifier = Modifier
                .size(56.dp)
                .background(bg, RoundedCornerShape(8.dp)),
            contentAlignment = Alignment.Center
        ) {
            thumb?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = bidiWrap(record.name),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
