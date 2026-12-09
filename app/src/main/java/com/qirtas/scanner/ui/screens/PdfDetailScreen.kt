package com.qirtas.scanner.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.core.content.FileProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.pdf.PdfAnnotations
import com.qirtas.scanner.pdf.PdfPrint
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// P0-8: rememberSaveable savers for the workbench state (Map/Set/List
// of custom types are not Bundle-saveable by default).
private val rotationsSaver = Saver<Map<Int, Int>, List<Int>>(
    save = { it.entries.flatMap { e -> listOf(e.key, e.value) } },
    restore = { it.chunked(2).associate { (k, v) -> k to v } }
)
private val intSetSaver = Saver<Set<Int>, List<Int>>(
    save = { it.toList() },
    restore = { it.toSet() }
)
private val bookmarksSaver = Saver<List<com.qirtas.scanner.pdf.Bookmark>, List<String>>(
    save = { list -> list.map { "${it.pageIndex}\u0001${it.title}" } },
    restore = { list ->
        list.map { s ->
            val i = s.indexOf('\u0001')
            com.qirtas.scanner.pdf.Bookmark(s.substring(i + 1), s.substring(0, i).toInt())
        }
    }
)
private val annotPositionSaver = Saver<PdfAnnotations.AnnotPosition, String>(
    save = { it.name },
    restore = { PdfAnnotations.AnnotPosition.valueOf(it) }
)

/**
 * Detail screen: every tool for one PDF, in plain sections, as ONE
 * LazyColumn (no nested scrolling). Pages reorder by long-press + drag
 * (like CamScanner) AND by the move buttons — both mutate the same
 * working state, saved as ONE new file ("… - edited"). The original
 * file is never overwritten. Arabic default, full RTL.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PdfDetailScreen(
    pdfId: String,
    viewModel: PdfViewModel = viewModel()
) {
    val context = LocalContext.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val scope = rememberCoroutineScope()
    var record by remember { mutableStateOf<PdfFile?>(null) }
    var status by remember { mutableStateOf("") }

    // Working page state (edits apply on "Save edited copy").
    // P0-8: rememberSaveable — rotation recreates the composition and
    // plain remember{} would wipe an in-progress reorder/rotate/delete.
    var order by rememberSaveable { mutableStateOf<List<Int>>(emptyList()) }
    var rotations by rememberSaveable(stateSaver = rotationsSaver) {
        mutableStateOf<Map<Int, Int>>(emptyMap())
    }
    var deleted by rememberSaveable(stateSaver = intSetSaver) {
        mutableStateOf<Set<Int>>(emptySet())
    }

    var splitRange by rememberSaveable { mutableStateOf("") }
    var quality by rememberSaveable { mutableStateOf(92f) }
    var targetBytes by rememberSaveable { mutableStateOf<Long?>(null) }
    var password by rememberSaveable { mutableStateOf("") }

    // Annotate (v1): sticky note + freehand drawing stay; the one-time
    // manual signing was removed 2026-12-08 — signatures come from the
    // saved-signatures library instead.
    var annotPage by rememberSaveable { mutableStateOf("1") }
    var annotPosition by rememberSaveable(stateSaver = annotPositionSaver) {
        mutableStateOf(PdfAnnotations.AnnotPosition.BOTTOM_RIGHT)
    }
    var showNoteDialog by rememberSaveable { mutableStateOf(false) }
    var noteText by rememberSaveable { mutableStateOf("") }
    var showDrawDialog by rememberSaveable { mutableStateOf(false) }
    var showSignatureDialog by rememberSaveable { mutableStateOf(false) }

    // Bookmarks (v1 batch 4): working list, saved as one new file.
    var bookmarks by rememberSaveable(stateSaver = bookmarksSaver) {
        mutableStateOf<List<com.qirtas.scanner.pdf.Bookmark>>(emptyList())
    }
    var showBookmarkDialog by rememberSaveable { mutableStateOf(false) }
    var bmTitle by rememberSaveable { mutableStateOf("") }
    var bmPage by rememberSaveable { mutableStateOf("1") }

    // Drag-to-reorder state (rect-containment hit-testing, same pattern
    // as the Files grid; positions are in the LazyColumn's coordinates).
    var draggingPage by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragStartRect by remember { mutableStateOf(Rect.Zero) }
    val rowPositions = remember { mutableStateMapOf<Int, Rect>() }

    fun swap(list: List<Int>, a: Int, b: Int): List<Int> {
        val m = list.toMutableList()
        val t = m[a]; m[a] = m[b]; m[b] = t
        return m
    }

    fun movePage(pageIndex: Int, direction: Int) {
        val pos = order.indexOf(pageIndex)
        val to = pos + direction
        if (pos < 0 || to !in order.indices) return
        order = swap(order, pos, to)
    }

    // P0-8: LaunchedEffect re-runs after rotation (the composition is
    // recreated); without this guard it would re-initialise the
    // restored workbench state back to the untouched file.
    var loadedPdfId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(pdfId) {
        val id = pdfId.toLongOrNull() ?: return@LaunchedEffect
        val rec = viewModel.pdfs.value.firstOrNull { it.id == id }
        record = rec
        if (rec != null && loadedPdfId != pdfId) {
            loadedPdfId = pdfId
            order = (0 until rec.pageCount).toList()
            bookmarks = viewModel.bookmarks(rec)
            // Thumbnails are NOT loaded here: each visible page row loads
            // its own copy on demand (see the LazyColumn rows below).
            // Eagerly rendering every page OOMs on large PDFs; rows keep
            // a private copy of the cache bitmap (the cache never recycles
            // entries since P0-2, but a row still owns its own copy).
        }
    }

    val rec = record
    val listState = rememberLazyListState()
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (rec == null) {
            item {
                Text(stringResource(R.string.pdf_not_found))
                Button(onClick = { backDispatcher?.onBackPressed() }) { Text(stringResource(R.string.back)) }
            }
            return@LazyColumn
        }
        item {
            Text(
                text = bidiWrap(rec.name),
                style = MaterialTheme.typography.titleLarge
            )
        }
        item {
            Text(
                text = context.resources.getQuantityString(
                    R.plurals.pages_count, rec.pageCount, rec.pageCount
                )
            )
        }
        if (status.isNotEmpty()) {
            item {
                Text(
                    text = status,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        // Primary actions — one tap each.
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    try {
                        val file = viewModel.pdfFile(rec)
                        val uri = FileProvider.getUriForFile(
                            context, "${context.packageName}.fileprovider", file
                        )
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, context.getString(R.string.share)))
                    } catch (e: Exception) {
                        status = context.getString(R.string.status_share_failed)
                    }
                }) { Text(stringResource(R.string.share)) }
                Button(onClick = {
                    PdfPrint.printPdf(context, viewModel.pdfFile(rec))
                    status = context.getString(R.string.status_sent_printer)
                }) { Text(stringResource(R.string.print)) }
                Button(onClick = {
                    scope.launch {
                        val n = viewModel.exportPagesAsImages(rec)
                        status = viewModel.consumeNotice()
                            ?: context.getString(R.string.status_exported_images, n)
                    }
                }) { Text(stringResource(R.string.export_images)) }
            }
        }

        // Page editing (working state → one saved copy).
        item { Text(stringResource(R.string.pages_section), style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(order, key = { _, pageIndex -> pageIndex }) { pos, pageIndex ->
            val isDeleted = pageIndex in deleted
            val rotation = rotations[pageIndex] ?: 0
            val isDragging = draggingPage == pageIndex
            // On-demand thumbnail, owned by this row only: the bitmap
            // returned by renderThumbnail belongs to the ViewModel's
            // 32-entry cache (which never recycles entries since P0-2),
            // so the row keeps a private copy and recycles it when it leaves
            // composition. Only visible rows hold a bitmap.
            var thumb by remember(pageIndex) { mutableStateOf<Bitmap?>(null) }
            LaunchedEffect(pageIndex) {
                val src = viewModel.renderThumbnail(rec, pageIndex)
                val copy = src?.takeIf { !it.isRecycled }
                    ?.copy(Bitmap.Config.ARGB_8888, false)
                if (copy != null) {
                    val old = thumb
                    thumb = copy
                    old?.recycle()
                }
            }
            DisposableEffect(pageIndex) {
                onDispose { thumb?.recycle() }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        translationX = if (isDragging) dragOffset.x else 0f
                        translationY = if (isDragging) dragOffset.y else 0f
                        scaleX = if (isDragging) 1.03f else 1f
                        scaleY = if (isDragging) 1.03f else 1f
                        shadowElevation = if (isDragging) 12f else 0f
                    }
                    .onGloballyPositioned { coords ->
                        rowPositions[pageIndex] = Rect(
                            coords.positionInParent(),
                            coords.size.toSize()
                        )
                    }
                    .pointerInput(pageIndex) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = {
                                draggingPage = pageIndex
                                dragOffset = Offset.Zero
                                dragStartRect = rowPositions[pageIndex] ?: Rect.Zero
                            },
                            onDragEnd = { draggingPage = null; dragOffset = Offset.Zero },
                            onDragCancel = { draggingPage = null; dragOffset = Offset.Zero },
                            onDrag = { _, amount ->
                                dragOffset += amount
                                val finger = dragStartRect.topLeft + dragOffset
                                val target = rowPositions.entries.firstOrNull { (idx, rect) ->
                                    idx != pageIndex && rect.contains(finger)
                                }
                                if (target != null) {
                                    val from = order.indexOf(pageIndex)
                                    val to = order.indexOf(target.key)
                                    if (from >= 0 && to >= 0 && from != to) {
                                        order = swap(order, from, to)
                                    }
                                }
                            }
                        )
                    }
            ) {
                Icon(
                    Icons.Filled.DragHandle,
                    contentDescription = stringResource(R.string.drag_to_reorder),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
                thumb?.takeIf { !it.isRecycled }?.let { bmp ->
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = stringResource(R.string.page_label, pageIndex + 1),
                        modifier = Modifier.size(72.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.page_label, pageIndex + 1) +
                            if (rotation != 0) " · " + stringResource(R.string.page_rotated, rotation) else "" +
                            if (isDeleted) " · " + stringResource(R.string.page_deleted) else ""
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton(
                            onClick = { movePage(pageIndex, -1) },
                            enabled = pos > 0,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.ArrowUpward,
                                contentDescription = stringResource(R.string.move_page_up)
                            )
                        }
                        IconButton(
                            onClick = { movePage(pageIndex, 1) },
                            enabled = pos < order.size - 1,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.ArrowDownward,
                                contentDescription = stringResource(R.string.move_page_down)
                            )
                        }
                        IconButton(
                            onClick = {
                                rotations = rotations + (pageIndex to ((rotation + 90) % 360))
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.RotateRight,
                                contentDescription = stringResource(R.string.rotate_page)
                            )
                        }
                        IconButton(
                            onClick = {
                                deleted = if (isDeleted) deleted - pageIndex else deleted + pageIndex
                            },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                if (isDeleted) Icons.Filled.Undo else Icons.Filled.Delete,
                                contentDescription = stringResource(
                                    if (isDeleted) R.string.undo_delete else R.string.delete_page
                                )
                            )
                        }
                    }
                }
            }
        }
        item {
            Button(onClick = {
                scope.launch {
                    val edited = viewModel.editPages(rec, order, rotations, deleted)
                    status = if (edited != null) context.getString(R.string.status_saved_as, edited.name)
                    else context.getString(R.string.status_nothing_to_save)
                }
            }) { Text(stringResource(R.string.save_edited_copy)) }
        }

        // Split.
        item { Text(stringResource(R.string.split_section), style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(
                value = splitRange,
                onValueChange = { splitRange = it },
                label = { Text(stringResource(R.string.split_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    scope.launch {
                        try {
                            val part = viewModel.split(rec, splitRange)
                            status = if (part != null) context.getString(R.string.status_split_saved, part.name)
                            else context.getString(R.string.status_split_failed)
                        } catch (e: IllegalArgumentException) {
                            status = e.message ?: context.getString(R.string.status_bad_range)
                        }
                    }
                }) { Text(stringResource(R.string.split_button)) }
                Button(onClick = {
                    scope.launch {
                        val parts = viewModel.splitAll(rec)
                        status = viewModel.consumeNotice()
                            ?: context.getString(R.string.status_split_all, parts.size)
                    }
                }) { Text(stringResource(R.string.split_all_button)) }
                // Split for sharing (large-files study, rec 15): parts
                // of at most 25 MB each, for email-sized sharing without
                // any cloud upload.
                Button(onClick = {
                    scope.launch {
                        val parts = viewModel.splitForSharing(rec)
                        status = viewModel.consumeNotice()
                            ?: context.getString(R.string.status_split_parts, parts.size)
                    }
                }) { Text(stringResource(R.string.split_share_button)) }
            }
        }

        // Compress — quality first: default quality 92 (max of the
        // 85–92 high-quality band), B&W pages lossless, never upscale,
        // never recompress an already-small file (PdfTools.compress).
        item { Text(stringResource(R.string.compress_section), style = MaterialTheme.typography.titleMedium) }
        item {
            Text(stringResource(R.string.quality_label, quality.toInt()))
            Slider(value = quality, onValueChange = { quality = it }, valueRange = 50f..95f)
        }
        item {
            // Export to a target size (v1 batch 3): e.g. under 5 MB for email.
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = targetBytes == null,
                    onClick = { targetBytes = null },
                    label = { Text(stringResource(R.string.target_no_limit)) }
                )
                for ((labelRes, bytes) in listOf(
                    R.string.target_10mb to 10L * 1024 * 1024,
                    R.string.target_5mb to 5L * 1024 * 1024,
                    R.string.target_2mb to 2L * 1024 * 1024
                )) {
                    FilterChip(
                        selected = targetBytes == bytes,
                        onClick = { targetBytes = bytes },
                        label = { Text(stringResource(labelRes)) }
                    )
                }
            }
        }
        item {
            Button(onClick = {
                scope.launch {
                    val out = viewModel.compress(
                        rec, dpi = 150f, quality = quality.toInt(),
                        targetBytes = targetBytes
                    )
                    status = if (out != null) {
                        val sizeMb = out.sizeBytes / (1024f * 1024f)
                        context.getString(R.string.status_compressed_saved_size, out.name, sizeMb)
                    } else viewModel.consumeNotice()
                        ?: context.getString(R.string.status_compress_failed)
                }
            }) { Text(stringResource(R.string.compress_button)) }
        }

        // Protect.
        item { Text(stringResource(R.string.protect_section), style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.password_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Button(
                onClick = {
                    scope.launch {
                        val out = viewModel.protect(rec, password)
                        status = if (out != null) context.getString(R.string.status_protected_saved, out.name)
                        else context.getString(R.string.status_protect_failed)
                    }
                },
                enabled = password.isNotBlank()
            ) { Text(stringResource(R.string.protect_button)) }
        }

        // Extract images (v1 batch 4): pull embedded images to Downloads.
        item {
            Button(onClick = {
                scope.launch {
                    val n = viewModel.extractImages(rec)
                    status = viewModel.consumeNotice()
                        ?: context.getString(R.string.status_images_extracted, n)
                }
            }) { Text(stringResource(R.string.extract_images_button)) }
        }

        // Bookmarks (v1 batch 4): working list, saved as one new file.
        // Tapping a bookmark jumps to its page in the list above.
        item { Text(stringResource(R.string.bookmarks_section), style = MaterialTheme.typography.titleMedium) }
        if (bookmarks.isEmpty()) {
            item { Text(stringResource(R.string.bookmarks_empty)) }
        } else {
            items(bookmarks) { bm ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(
                        onClick = {
                            val pos = order.indexOf(bm.pageIndex)
                            if (pos >= 0) {
                                // Page rows start after: title, page count,
                                // optional status, actions row, section header.
                                val base = 4 + if (status.isNotEmpty()) 1 else 0
                                scope.launch { listState.animateScrollToItem(base + pos) }
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = bm.title + " — " + context.getString(
                                R.string.bookmark_go_to_page, bm.pageIndex + 1
                            ),
                            maxLines = 1
                        )
                    }
                    IconButton(onClick = {
                        bookmarks = bookmarks.filter { it != bm }
                    }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = stringResource(R.string.delete_file)
                        )
                    }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showBookmarkDialog = true }) {
                    Text(stringResource(R.string.bookmark_add))
                }
                Button(onClick = {
                    scope.launch {
                        val out = viewModel.setBookmarks(rec, bookmarks)
                        if (out != null) {
                            record = out
                            status = context.getString(R.string.status_bookmarks_saved)
                        }
                    }
                }) { Text(stringResource(R.string.bookmark_save)) }
            }
        }

        // Annotate (v1): sticky note + freehand drawing + saved-signature
        // stamp from the library. Every action writes a NEW file.
        item { Text(stringResource(R.string.annotate_section), style = MaterialTheme.typography.titleMedium) }
        item {
            OutlinedTextField(
                value = annotPage,
                onValueChange = { annotPage = it.filter { c -> c.isDigit() } },
                label = { Text(stringResource(R.string.annotate_page_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            // Position chips wrap (FlowRow): a plain Row squeezed the
            // last chip ("Bottom right") into a vertical sliver.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (pos in PdfAnnotations.AnnotPosition.values()) {
                    FilterChip(
                        selected = annotPosition == pos,
                        onClick = { annotPosition = pos },
                        label = { Text(stringResource(positionLabel(pos))) }
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showNoteDialog = true }) { Text(stringResource(R.string.annotate_note)) }
                Button(onClick = { showDrawDialog = true }) { Text(stringResource(R.string.annotate_draw)) }
                Button(onClick = { showSignatureDialog = true }) { Text(stringResource(R.string.annotate_signature)) }
            }
        }

        // No bottom "Back" button (DESIGN.md): system Back owns navigation.
    }

    val annotPageIndex = ((annotPage.toIntOrNull() ?: 1).coerceIn(1, order.size.coerceAtLeast(1))) - 1

    if (showBookmarkDialog) {
        AlertDialog(
            onDismissRequest = { showBookmarkDialog = false },
            title = { Text(stringResource(R.string.bookmark_add)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = bmTitle,
                        onValueChange = { bmTitle = it },
                        label = { Text(stringResource(R.string.bookmark_title_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = bmPage,
                        onValueChange = { bmPage = it },
                        label = { Text(stringResource(R.string.bookmark_page_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val page = (bmPage.toIntOrNull() ?: 1).coerceIn(1, order.size.coerceAtLeast(1)) - 1
                        if (bmTitle.isNotBlank()) {
                            bookmarks = bookmarks + com.qirtas.scanner.pdf.Bookmark(bmTitle.trim(), page)
                            bmTitle = ""
                            bmPage = "1"
                        }
                        showBookmarkDialog = false
                    },
                    enabled = bmTitle.isNotBlank()
                ) { Text(stringResource(R.string.annotate_apply)) }
            },
            dismissButton = {
                TextButton(onClick = { showBookmarkDialog = false }) {
                    Text(stringResource(R.string.ocr_close))
                }
            }
        )
    }
    if (showNoteDialog) {
        NoteDialog(
            text = noteText,
            onTextChange = { noteText = it },
            onApply = {
                showNoteDialog = false
                scope.launch {
                    val record = rec ?: return@launch
                    val out = viewModel.addNote(record, annotPageIndex, noteText, annotPosition)
                    status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                    else context.getString(R.string.status_annot_failed)
                    noteText = ""
                }
            },
            onDismiss = { showNoteDialog = false }
        )
    }
    // Draw dialog bitmap: loaded on demand as a private copy (same
    // ownership rule as the page-row thumbnails — never hold the
    // cache-owned bitmap), recycled when the dialog closes or the
    // screen leaves composition. While it loads, no dialog is shown;
    // a failed render closes the dialog, as before.
    var drawBmp by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(showDrawDialog, annotPageIndex) {
        if (!showDrawDialog) {
            drawBmp?.recycle()
            drawBmp = null
            return@LaunchedEffect
        }
        val record = rec ?: return@LaunchedEffect
        val src = viewModel.renderThumbnail(record, annotPageIndex)
        val copy = src?.takeIf { !it.isRecycled }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        if (copy == null) {
            showDrawDialog = false
            return@LaunchedEffect
        }
        val old = drawBmp
        drawBmp = copy
        old?.recycle()
    }
    DisposableEffect(Unit) {
        onDispose { drawBmp?.recycle() }
    }
    if (showDrawDialog) {
        drawBmp?.takeIf { !it.isRecycled }?.let { bmp ->
            DrawDialog(
                bitmap = bmp,
                onApply = { strokes, imageW, imageH ->
                    showDrawDialog = false
                    scope.launch {
                        val record = rec ?: return@launch
                        val out = viewModel.addDrawing(record, annotPageIndex, strokes, imageW, imageH)
                        status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                        else context.getString(R.string.status_annot_failed)
                    }
                },
                onDismiss = { showDrawDialog = false }
            )
        }
    }
    if (showSignatureDialog) {
        SignatureLibraryDialog(
            onApply = { signature ->
                showSignatureDialog = false
                scope.launch {
                    val record = rec ?: return@launch
                    val out = viewModel.stampSavedSignature(
                        record, signature, annotPosition,
                        SignatureStampManager.getWidthPt(context)
                    )
                    status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                    else context.getString(R.string.status_annot_failed)
                }
            },
            onDismiss = { showSignatureDialog = false }
        )
    }
}

private fun positionLabel(pos: PdfAnnotations.AnnotPosition): Int = when (pos) {
    PdfAnnotations.AnnotPosition.TOP_LEFT -> R.string.position_top_left
    PdfAnnotations.AnnotPosition.TOP_RIGHT -> R.string.position_top_right
    PdfAnnotations.AnnotPosition.BOTTOM_LEFT -> R.string.position_bottom_left
    PdfAnnotations.AnnotPosition.BOTTOM_RIGHT -> R.string.position_bottom_right
    PdfAnnotations.AnnotPosition.CENTER -> R.string.position_center
}

@Composable
private fun NoteDialog(
    text: String,
    onTextChange: (String) -> Unit,
    onApply: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.annotate_note)) },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = onTextChange,
                label = { Text(stringResource(R.string.annotate_note_hint)) },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(onClick = onApply, enabled = text.isNotBlank()) {
                Text(stringResource(R.string.annotate_apply))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ocr_close)) }
        }
    )
}

/** Draws freehand over the page thumbnail; strokes are scaled to image pixels on apply. */
@Composable
private fun DrawDialog(
    bitmap: Bitmap,
    onApply: (List<List<Pair<Float, Float>>>, Float, Float) -> Unit,
    onDismiss: () -> Unit
) {
    var strokes by remember { mutableStateOf<List<List<Offset>>>(emptyList()) }
    var current by remember { mutableStateOf<List<Offset>>(emptyList()) }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    fun drawPath(path: Path, points: List<Offset>) {
        if (points.isEmpty()) return
        path.moveTo(points[0].x, points[0].y)
        for (i in 1 until points.size) path.lineTo(points[i].x, points[i].y)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.annotate_draw)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .aspectRatio(bitmap.width.toFloat() / bitmap.height)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                        .onSizeChanged { boxSize = it }
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { current = listOf(it) },
                                onDragEnd = {
                                    if (current.isNotEmpty()) strokes = strokes + listOf(current)
                                    current = emptyList()
                                },
                                onDragCancel = { current = emptyList() },
                                onDrag = { change, _ -> current = current + change.position }
                            )
                        }
                ) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize()
                    )
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val all = strokes + if (current.isNotEmpty()) listOf(current) else emptyList()
                        for (stroke in all) {
                            if (stroke.size < 2) continue
                            val path = Path()
                            drawPath(path, stroke)
                            drawPath(
                                path = path,
                                color = androidx.compose.ui.graphics.Color.Black,
                                style = Stroke(width = 4f, cap = StrokeCap.Round)
                            )
                        }
                    }
                }
                TextButton(onClick = { strokes = emptyList(); current = emptyList() }) {
                    Text(stringResource(R.string.annotate_clear))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (boxSize.width > 0 && boxSize.height > 0) {
                        val scaled = strokes.map { stroke ->
                            stroke.map { o ->
                                (o.x * bitmap.width / boxSize.width) to
                                    (o.y * bitmap.height / boxSize.height)
                            }
                        }
                        onApply(scaled, bitmap.width.toFloat(), bitmap.height.toFloat())
                    }
                },
                enabled = strokes.isNotEmpty()
            ) { Text(stringResource(R.string.annotate_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ocr_close)) }
        }
    )
}

/**
 * Signatures library picker: pick a saved signature (or create a new
 * one inline) and stamp it on every page. Picking also sets the default
 * signature for future exports.
 */
@Composable
private fun SignatureLibraryDialog(
    onApply: (Bitmap) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var entries by remember {
        mutableStateOf(SignatureStampManager.listSignatures(context))
    }
    var bitmaps by remember { mutableStateOf<Map<Long, Bitmap>>(emptyMap()) }
    var selectedId by rememberSaveable {
        mutableStateOf(SignatureStampManager.getDefaultId(context))
    }
    var confirmDeleteId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameId by rememberSaveable { mutableStateOf<Long?>(null) }
    var renameText by rememberSaveable { mutableStateOf("") }
    var showCreate by rememberSaveable { mutableStateOf(false) }
    var createMode by rememberSaveable { mutableStateOf(0) } // 0 = draw, 1 = type
    var createName by rememberSaveable { mutableStateOf("") }
    var typedText by rememberSaveable { mutableStateOf("") }
    // P0-8 note: padState (in-progress drawn strokes) is intentionally
    // NOT saveable — strokes are not Bundle-safe; a rotation during
    // drawing loses the in-progress strokes only, never a saved signature.
    val padState = rememberSignaturePadState()

    fun reload() {
        entries = SignatureStampManager.listSignatures(context)
        scope.launch(Dispatchers.IO) {
            val map = entries.mapNotNull { e ->
                SignatureStampManager.loadSignature(context, e.id)?.let { e.id to it }
            }.toMap()
            withContext(Dispatchers.Main) { bitmaps = map }
        }
    }

    LaunchedEffect(Unit) { reload() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.annotate_signature)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entries.isEmpty()) {
                    Text(stringResource(R.string.signature_library_empty))
                }
                entries.forEach { entry ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedId = entry.id }
                    ) {
                        if (renameId == entry.id) {
                            OutlinedTextField(
                                value = renameText,
                                onValueChange = { renameText = it },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = {
                                SignatureStampManager.renameSignature(context, entry.id, renameText)
                                renameId = null
                                reload()
                            }) { Text(stringResource(R.string.signature_save)) }
                        } else {
                            bitmaps[entry.id]?.let { bmp ->
                                Image(
                                    bitmap = bmp.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(64.dp, 32.dp)
                                )
                            }
                            Text(entry.name, modifier = Modifier.weight(1f))
                            IconButton(onClick = {
                                renameId = entry.id
                                renameText = entry.name
                            }) {
                                Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.signature_rename))
                            }
                            TextButton(onClick = {
                                if (confirmDeleteId == entry.id) {
                                    SignatureStampManager.deleteSignature(context, entry.id)
                                    if (selectedId == entry.id) selectedId = null
                                    confirmDeleteId = null
                                    reload()
                                } else confirmDeleteId = entry.id
                            }) {
                                Text(
                                    stringResource(
                                        if (confirmDeleteId == entry.id) R.string.signature_delete_confirm
                                        else R.string.signature_delete
                                    )
                                )
                            }
                        }
                    }
                }
                TextButton(onClick = { showCreate = !showCreate }) {
                    Text(stringResource(R.string.signature_new))
                }
                if (showCreate) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = createMode == 0,
                            onClick = { createMode = 0 },
                            label = { Text(stringResource(R.string.signature_draw)) }
                        )
                        FilterChip(
                            selected = createMode == 1,
                            onClick = { createMode = 1 },
                            label = { Text(stringResource(R.string.signature_type)) }
                        )
                    }
                    if (createMode == 0) {
                        SignaturePad(state = padState)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { padState.undo() },
                                enabled = padState.canUndo
                            ) { Text(stringResource(R.string.signature_undo)) }
                        }
                    } else {
                        OutlinedTextField(
                            value = typedText,
                            onValueChange = { typedText = it },
                            label = { Text(stringResource(R.string.signature_type_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    OutlinedTextField(
                        value = createName,
                        onValueChange = { createName = it },
                        label = { Text(stringResource(R.string.signature_name_hint)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(onClick = {
                        val bitmap = if (createMode == 0) padState.toBitmap()
                        else renderTypedSignature(typedText)
                        if (bitmap != null) {
                            val saved = SignatureStampManager.saveSignature(
                                context, bitmap,
                                createName.ifBlank { context.getString(R.string.signature_default_name) }
                            )
                            selectedId = saved.id
                            padState.clear()
                            createName = ""
                            typedText = ""
                            showCreate = false
                            reload()
                        }
                    }) { Text(stringResource(R.string.signature_save)) }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val id = selectedId ?: return@TextButton
                    val bitmap = SignatureStampManager.loadSignature(context, id) ?: return@TextButton
                    SignatureStampManager.setDefaultId(context, id)
                    onApply(bitmap)
                },
                enabled = selectedId != null
            ) { Text(stringResource(R.string.annotate_apply)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.ocr_close)) }
        }
    )
}
