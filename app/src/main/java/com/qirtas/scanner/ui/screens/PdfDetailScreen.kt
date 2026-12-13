package com.qirtas.scanner.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.RotateRight
import androidx.compose.material.icons.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.SavedStateHandle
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
import androidx.compose.ui.layout.ContentScale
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
import com.qirtas.scanner.pdf.PdfThumbnailPrefetchPlan
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

// rememberSaveable saver for the annotation position: the enum is
// saved by name (a custom type, not Bundle-saveable by default).
private val annotPositionSaver = Saver<PdfAnnotations.AnnotPosition, String>(
    save = { it.name },
    restore = { PdfAnnotations.AnnotPosition.valueOf(it) }
)

/**
 * Detail screen: every tool for one PDF, in plain sections, as ONE
 * LazyColumn (no nested scrolling). Pages show as a two-column grid;
 * they reorder by long-press + drag (like CamScanner) AND by the move
 * buttons in the fixed bottom edit toolbar — both mutate the same
 * working state, saved as ONE new file ("… - edited"). The original
 * file is never overwritten. A single tap on a grid page OPENS it in
 * the full-screen viewer via [onPageClick] (a deleted page: tap only
 * selects it — deleted pages are excluded from the viewer); long-press
 * selects a page for the toolbar, long-press + drag reorders. The
 * viewer reads the working state (order / rotations / deleted) from
 * the PdfViewModel by pdfId and renders the working-state page, not
 * original. Arabic default, full RTL.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PdfDetailScreen(
    pdfId: String,
    viewModel: PdfViewModel = viewModel(),
    // Viewer launch: the current record id (annotations write a NEW file,
    // so the id can differ from the route's pdfId). The viewer reads the
    // working state from the PdfViewModel by pdfId and renders the edited
    // page, not the original.
    // [edited] is the page-edit map (mvp-7) — the viewer prefers the
    // edit file over the PDF render for those pages.
    onPageClick: (
        pdfId: String,
        page: Int,
    ) -> Unit = { _, _ -> },
    // PDF-page edit (mvp-7): opens ReviewScreen for one PDF page.
    // Receives the CURRENT record id (as onPageClick does); disabled
    // by the toolbar for deleted pages. Null until the coordinator wires it.
    onEditPdfPage: ((pdfId: String, page: Int) -> Unit)? = null,
    // PDF-edit return channel 1 (mvp-7): this entry's savedStateHandle
    // (passed by the coordinator); the pdf-review route writes the
    // pdfedit_* keys here. Null until the coordinator wires it.
    editResultHandle: SavedStateHandle? = null
) {
    val context = LocalContext.current
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val scope = rememberCoroutineScope()
    var record by remember { mutableStateOf<PdfFile?>(null) }
    var status by remember { mutableStateOf("") }

    // Working page state (edits apply on "Save edited copy").
    // It lives in the PdfViewModel (keyed by pdfId): it survives rotation
    // and the viewer reads the same state, and it never enters a Bundle,
// so a 500-page reorder/rotate/delete cannot hit the Binder limit.
    val editState = viewModel.pdfEditState(pdfId)
    var order by editState.order
    var rotations by editState.rotations
    var deleted by editState.deleted
    // PDF-page edits (mvp-7): page index → edit JPEG path (never a
    // bitmap). Deleting an edited page hides it but keeps the entry,
    // so un-deleting restores the edited version; save substitutes an
    // image page for each entry (see the Save button below).
    var editedPages by editState.editedPages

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
    var bookmarks by editState.bookmarks
    var showBookmarkDialog by rememberSaveable { mutableStateOf(false) }
    var bmTitle by rememberSaveable { mutableStateOf("") }
    var bmPage by rememberSaveable { mutableStateOf("1") }

    // Drag-to-reorder state (rect-containment hit-testing, same pattern
    // as the Files grid; positions are in the page grid's coordinates).
    var draggingPage by remember { mutableStateOf<Int?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragStartRect by remember { mutableStateOf(Rect.Zero) }
    val cellPositions = remember { HashMap<Int, Rect>() }

    // Selected page (tap a grid cell): the fixed bottom edit toolbar
    // acts on it; a second tap opens the full-screen viewer.
    var selectedPage by rememberSaveable { mutableStateOf<Int?>(null) }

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
    // The record an annotation just wrote (a NEW file): the viewer and
    // the grid must keep showing it, even after a device rotation
    // re-runs the LaunchedEffect below (which would otherwise look the
    // original route pdfId back up and lose the annotated file).
    var currentRecordId by rememberSaveable { mutableStateOf<Long?>(null) }

    LaunchedEffect(pdfId) {
        val id = currentRecordId ?: pdfId.toLongOrNull() ?: return@LaunchedEffect
        val rec = viewModel.findPdfFile(id)
        record = rec
        if (rec != null && loadedPdfId != pdfId) {
            loadedPdfId = pdfId
            order = (0 until rec.pageCount).toList()
            bookmarks = viewModel.bookmarks(rec)
            // Thumbnails are NOT loaded here: each visible grid cell loads
            // its own copy on demand (see the page grid below).
            // Eagerly rendering every page OOMs on large PDFs; rows keep
            // a private copy of the cache bitmap (the cache never recycles
            // entries since P0-2, but a row still owns its own copy).
        }
    }

    // PDF-edit return (mvp-7), channel 1: savedStateHandle keys written
    // by the pdf-review route's onPdfDone (same pattern as the viewer
    // handoff). Consumed after applying, so a rotation never re-applies.
    val editResultPdfId by remember(editResultHandle) {
        editResultHandle?.getStateFlow("pdfedit_pdfid", null as String?)
            ?: MutableStateFlow<String?>(null)
    }.collectAsState()
    val editResultPage by remember(editResultHandle) {
        editResultHandle?.getStateFlow("pdfedit_page", -1)
            ?: MutableStateFlow(-1)
    }.collectAsState()
    val editResultPath by remember(editResultHandle) {
        editResultHandle?.getStateFlow("pdfedit_path", null as String?)
            ?: MutableStateFlow<String?>(null)
    }.collectAsState()
    LaunchedEffect(editResultPdfId, editResultPage, editResultPath) {
        val id = editResultPdfId ?: return@LaunchedEffect
        val page = editResultPage
        val path = editResultPath ?: return@LaunchedEffect
        if (id != pdfId && id != currentRecordId?.toString()) return@LaunchedEffect
        val count = record?.pageCount ?: return@LaunchedEffect
        if (page !in 0 until count) return@LaunchedEffect
        if (!File(path).isFile) return@LaunchedEffect
        editedPages = editedPages + (page to path)
        editResultHandle?.remove<String>("pdfedit_pdfid")
        editResultHandle?.remove<Int>("pdfedit_page")
        editResultHandle?.remove<String>("pdfedit_path")
    }
    // Channel 2: the ViewModel pending list — also covers edits made
    // from the viewer, where the handle result lands on the viewer
    // entry instead of this one. Both channels apply the same map entry,
    // so a result arriving on both applies once.
    val pendingEdits by viewModel.pendingPdfEdits.collectAsState()
    LaunchedEffect(pendingEdits) {
        val mine = pendingEdits.filter {
            (it.pdfId == pdfId || it.pdfId == currentRecordId?.toString()) &&
                it.page in 0 until (record?.pageCount ?: 0) && File(it.path).isFile
        }
        if (mine.isEmpty()) return@LaunchedEffect
        editedPages = editedPages + mine.associate { it.page to it.path }
        viewModel.consumePdfEdits(mine)
    }

    val rec = record
    val gridState = rememberLazyGridState()
    // Keep prefetch deliberately small and lower priority than visible cells.
    // collectLatest cancels stale work as the viewport moves; the short debounce
    // prevents a burst of 32-page renders for every pixel of a fling.
    LaunchedEffect(gridState, rec) {
        val pdf = rec ?: return@LaunchedEffect
        var previousFirst: Int? = null
        snapshotFlow {
            val pages = gridState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? Int }
                .sorted()
            if (pages.isEmpty()) null else pages.first() to pages.last()
        }
            .distinctUntilChanged()
            .collectLatest { range ->
                if (range == null) return@collectLatest
                delay(120L)
                val movingForward = previousFirst?.let { range.first >= it } ?: true
                previousFirst = range.first
                val prefetchPages = PdfThumbnailPrefetchPlan.around(
                    firstVisible = range.first,
                    lastVisible = range.second,
                    pageCount = pdf.pageCount,
                    movingForward = movingForward
                )
                for (page in prefetchPages) {
                    currentCoroutineContext().ensureActive()
                    if (viewModel.peekThumbnail(pdf, page) == null) {
                        viewModel.renderThumbnail(pdf, page)
                    }
                }
            }
    }
    // Column: the grid takes the remaining space and the fixed bottom
    // edit toolbar sits below it when a grid page is selected.
    Column(modifier = Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        state = gridState,
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth()
            .padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (rec == null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.pdf_not_found))
                Button(onClick = { backDispatcher?.onBackPressed() }) { Text(stringResource(R.string.back)) }
            }
            return@LazyVerticalGrid
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                text = bidiWrap(rec.name),
                style = MaterialTheme.typography.titleLarge
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                text = context.resources.getQuantityString(
                    R.plurals.pages_count, rec.pageCount, rec.pageCount
                )
            )
        }
        if (status.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    text = status,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }

        // Primary actions — one tap each.
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.pages_section), style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(order, key = { _, pageIndex -> pageIndex }) { _, pageIndex ->
                        val isDeleted = pageIndex in deleted
                        val rotation = rotations[pageIndex] ?: 0
                        val isDragging = draggingPage == pageIndex
                        val isSelected = selectedPage == pageIndex
            // On-demand thumbnail: the bitmap returned by renderThumbnail
            // belongs to the ViewModel's byte-bounded LruCache (which never
            // recycles entries). The cell displays that bitmap directly and,
            // never recycles it; dropping the reference is enough for the
            // GC. Only visible cells hold a bitmap.
            // Live preview: the thumbnail shows the working-state
            // rotation via graphicsLayer (the cache bitmap stays unrotated
            // so it can never go stale).
            // PDF edit (mvp-7): an edited page prefers its edit file
            // (bounded decode, 1024 px — a grid cell never needs more)
            // over the PDF render (rotation is applied at display);
            // a missing edit file falls back to the render, never blank.
            // The effect keys include the edit path, so returning from
            // an edit re-renders immediately — no stale render anywhere.
            val editedPath = editedPages[pageIndex]
            DisposableEffect(pageIndex) {
                onDispose { cellPositions.remove(pageIndex) }
            }
            var thumb by remember(pageIndex, rotation, editedPath) { mutableStateOf(if (editedPath == null) viewModel.peekThumbnail(rec, pageIndex) else null) }
            LaunchedEffect(pageIndex, rotation, editedPath) {
                val editedCopy = if (editedPath != null) {
                    val f = File(editedPath)
                    if (f.isFile) viewModel.decodeBounded(f, maxSide = 1024)
                    else null
                } else null
                val bmp = editedCopy ?: run {
                    val src = if (thumb == null) viewModel.renderThumbnail(rec, pageIndex) else null
                    src?.takeIf { !it.isRecycled }
                }
                if (bmp != null) {
                    // Never recycle a bitmap Compose may still be
                    // drawing: recycling while a display list holds
                    // it crashes ("Canvas: trying to use a recycled
                    // bitmap"). Dropping the reference is enough;
                    // the GC reclaims the pixels.
                    thumb = bmp
                }
            }
                        Column(
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .graphicsLayer {
                                    translationX = if (isDragging) dragOffset.x else 0f
                                    translationY = if (isDragging) dragOffset.y else 0f
                                    scaleX = if (isDragging) 1.03f else 1f
                                    scaleY = if (isDragging) 1.03f else 1f
                                    shadowElevation = if (isDragging) 12f else 0f
                                }
                                .onGloballyPositioned { coords ->
                                    cellPositions[pageIndex] = Rect(
                                        coords.positionInParent(),
                                        coords.size.toSize()
                                    )
                                }
                                .pointerInput(pageIndex) {
                                    detectDragGesturesAfterLongPress(
                                        onDragStart = {
                                            // Long-press selects immediately
                                            // (the toolbar appears on hold):
                                            // a hold without a drag is a
                                            // select, a hold + drag reorders.
                                            // Selecting here, not in onDragEnd,
                                            // so it never depends on how the
                                            // release is delivered.
                                            selectedPage = pageIndex
                                            draggingPage = pageIndex
                                            dragOffset = Offset.Zero
                                            dragStartRect = cellPositions[pageIndex] ?: Rect.Zero
                                        },
                                        onDragEnd = { draggingPage = null; dragOffset = Offset.Zero },
                                        onDragCancel = { draggingPage = null; dragOffset = Offset.Zero },
                                        onDrag = { _, amount ->
                                            dragOffset += amount
                                            val finger = dragStartRect.topLeft + dragOffset
                                            val target = cellPositions.entries.firstOrNull { (idx, rect) ->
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
                                // Single tap OPENS the page in the
                                // full-screen viewer (and leaves it
                                // selected, so the toolbar is there on
                                // return). A deleted page is excluded
                                // from the viewer, so tapping it only
                                // selects it — the toolbar offers Undo.
                                .clickable {
                                    selectedPage = pageIndex
                                    if (pageIndex !in deleted) {
                                        onPageClick(
                                            rec.id.toString(), pageIndex,
                                        )
                                    }
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(0.707f)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .border(
                                        width = if (isSelected) 2.dp else 0.dp,
                                        color = if (isSelected) MaterialTheme.colorScheme.primary
                                            else androidx.compose.ui.graphics.Color.Transparent,
                                        shape = RoundedCornerShape(4.dp)
                                    )
                                    .graphicsLayer { alpha = if (isDeleted) 0.45f else 1f }
                            ) {
                                thumb?.takeIf { !it.isRecycled }?.let { bmp ->
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = stringResource(R.string.page_label, pageIndex + 1),
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotation.toFloat() }
                                    )
                                } ?: Text(
                                    // Render still pending or failed: never leave a
                                    // silently blank cell — name the page instead.
                                    text = stringResource(R.string.page_label, pageIndex + 1),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                                // Page-number badge (01/02, like the reference).
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopStart)
                                        .padding(6.dp)
                                        .background(
                                            MaterialTheme.colorScheme.primary,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "%02d".format(pageIndex + 1),
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                // Drag affordance, top-end.
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .background(
                                            MaterialTheme.colorScheme.surface,
                                            RoundedCornerShape(4.dp)
                                        )
                                        .padding(2.dp)
                                ) {
                                    Icon(
                                        Icons.Filled.DragHandle,
                                        contentDescription = stringResource(R.string.drag_to_reorder),
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                            Text(
                                text = stringResource(R.string.page_label, pageIndex + 1) +
                                    if (rotation != 0) " · " + stringResource(R.string.page_rotated, rotation) else "" +
                                    if (isDeleted) " · " + stringResource(R.string.page_deleted) else "" +
                                    if (editedPath != null) " · " + stringResource(R.string.pdfedit_edited_badge) else "",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1
                            )
                        }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(
                text = stringResource(R.string.live_tap_hint),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            val hasRemainingPages = order.any { it !in deleted }
            Button(
                onClick = {
                    scope.launch {
                        try {
                            val editedFiles = editedPages.mapNotNull { (page, path) ->
                                val f = File(path)
                                if (f.isFile) page to f else null
                            }.toMap()
                            val edited = if (editedFiles.isEmpty()) {
                                viewModel.editPages(rec, order, rotations, deleted)
                            } else {
                                viewModel.editPagesWithEdits(rec, order, rotations, deleted, editedFiles)
                            }
                            status = if (edited != null) context.getString(R.string.status_saved_as, edited.name)
                            else context.getString(R.string.status_nothing_to_save)
                        } catch (e: IllegalArgumentException) {
                            status = context.getString(R.string.status_nothing_to_save)
                        }
                    }
                },
                enabled = hasRemainingPages
            ) { Text(stringResource(R.string.save_edited_copy)) }
            if (!hasRemainingPages) {
                Text(
                    text = stringResource(R.string.pdf_delete_all_pages),
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }

        // Split.
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.split_section), style = MaterialTheme.typography.titleMedium) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedTextField(
                value = splitRange,
                onValueChange = { splitRange = it },
                label = { Text(stringResource(R.string.split_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.compress_section), style = MaterialTheme.typography.titleMedium) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(stringResource(R.string.quality_label, quality.toInt()))
            Slider(value = quality, onValueChange = { quality = it }, valueRange = 50f..95f)
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.protect_section), style = MaterialTheme.typography.titleMedium) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.password_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) {
            Button(onClick = {
                scope.launch {
                    val n = viewModel.extractImages(rec)
                    status = viewModel.consumeNotice()
                        ?: context.getString(R.string.status_images_extracted, n)
                }
            }) { Text(stringResource(R.string.extract_images_button)) }
        }

        // Bookmarks (v1 batch 4): working list, saved as one new file.
        // Tapping a bookmark scrolls to the page grid above.
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.bookmarks_section), style = MaterialTheme.typography.titleMedium) }
        if (bookmarks.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.bookmarks_empty)) }
        } else {
            items(bookmarks, span = { GridItemSpan(maxLineSpan) }) { bm ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(
                        onClick = {
                            val pos = order.indexOf(bm.pageIndex)
                            if (pos >= 0) {
                                val base = 4 + if (status.isNotEmpty()) 1 else 0
                                scope.launch { gridState.animateScrollToItem(base + pos) }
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
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) { Text(stringResource(R.string.annotate_section), style = MaterialTheme.typography.titleMedium) }
        item(span = { GridItemSpan(maxLineSpan) }) {
            OutlinedTextField(
                value = annotPage,
                onValueChange = { annotPage = it.filter { c -> c.isDigit() } },
                label = { Text(stringResource(R.string.annotate_page_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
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
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { showNoteDialog = true }) { Text(stringResource(R.string.annotate_note)) }
                Button(onClick = { showDrawDialog = true }) { Text(stringResource(R.string.annotate_draw)) }
                Button(onClick = { showSignatureDialog = true }) { Text(stringResource(R.string.annotate_signature)) }
            }
        }

        // No bottom "Back" button (DESIGN.md): system Back owns navigation.
    }

    // Fixed bottom edit toolbar (CamScanner parity, Edit gap 1):
    // acts on the selected grid page; hidden with no selection.
    val sel = selectedPage
    if (sel != null) {
        val selPos = order.indexOf(sel)
        val selRotation = rotations[sel] ?: 0
        val selDeleted = sel in deleted
        Surface(
            modifier = Modifier.fillMaxWidth(),
            tonalElevation = 3.dp,
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.page_label, sel + 1),
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
                IconButton(onClick = {
                    onPageClick(
                        rec?.id?.toString() ?: pdfId, sel,
                    )
                }) {
                    Icon(
                        Icons.Filled.OpenInFull,
                        contentDescription = stringResource(R.string.detail_open_page)
                    )
                }
                // PDF-page edit (mvp-7): crop + filters in ReviewScreen.
                // Disabled for deleted pages (un-delete first) and until
                // the coordinator wires onEditPdfPage.
                IconButton(
                    onClick = { onEditPdfPage?.invoke(rec?.id?.toString() ?: pdfId, sel) },
                    enabled = onEditPdfPage != null && !selDeleted
                ) {
                    Icon(
                        Icons.Filled.Edit,
                        contentDescription = stringResource(R.string.pdfedit_edit_page)
                    )
                }
                IconButton(
                    onClick = { movePage(sel, -1) },
                    enabled = selPos > 0
                ) {
                    Icon(
                        Icons.Filled.ArrowUpward,
                        contentDescription = stringResource(R.string.move_page_up)
                    )
                }
                IconButton(
                    onClick = { movePage(sel, 1) },
                    enabled = selPos >= 0 && selPos < order.size - 1
                ) {
                    Icon(
                        Icons.Filled.ArrowDownward,
                        contentDescription = stringResource(R.string.move_page_down)
                    )
                }
                IconButton(
                    onClick = {
                        rotations = rotations + (sel to ((selRotation + 90) % 360))
                    }
                ) {
                    Icon(
                        Icons.Filled.RotateRight,
                        contentDescription = stringResource(R.string.rotate_page)
                    )
                }
                IconButton(
                    onClick = {
                        deleted = if (selDeleted) deleted - sel else deleted + sel
                    }
                ) {
                    Icon(
                        if (selDeleted) Icons.Filled.Undo else Icons.Filled.Delete,
                        contentDescription = stringResource(
                            if (selDeleted) R.string.undo_delete else R.string.delete_page
                        )
                    )
                }
            }
        }
    }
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
                    val src = rec ?: return@launch
                    val out = viewModel.addNote(src, annotPageIndex, noteText, annotPosition)
                    status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                    else context.getString(R.string.status_annot_failed)
                    if (out != null) {
                        // The annotated file becomes the current
                        // document: grid + viewer now show the
                        // annotation. Order/rotations/deleted stay valid
                        // (annotating preserves every page).
                        record = out
                        currentRecordId = out.id
                        bookmarks = viewModel.bookmarks(out)
                    }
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
        drawBmp = copy
    }
    if (showDrawDialog) {
        drawBmp?.takeIf { !it.isRecycled }?.let { bmp ->
            DrawDialog(
                bitmap = bmp,
                onApply = { strokes, imageW, imageH ->
                    showDrawDialog = false
                    scope.launch {
                        val src = rec ?: return@launch
                        val out = viewModel.addDrawing(src, annotPageIndex, strokes, imageW, imageH)
                        status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                        else context.getString(R.string.status_annot_failed)
                        if (out != null) {
                            record = out
                            currentRecordId = out.id
                            bookmarks = viewModel.bookmarks(out)
                        }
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
                    val src = rec ?: return@launch
                    val out = viewModel.stampSavedSignature(
                        src, signature, annotPosition,
                        SignatureStampManager.getWidthPt(context)
                    )
                    status = if (out != null) context.getString(R.string.status_saved_as, out.name)
                    else context.getString(R.string.status_annot_failed)
                    if (out != null) {
                        record = out
                        currentRecordId = out.id
                        bookmarks = viewModel.bookmarks(out)
                    }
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
