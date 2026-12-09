package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import com.qirtas.scanner.ui.theme.AmberAccent
import kotlinx.coroutines.launch
import java.io.File

/**
 * Full-screen page viewer (parity gaps Preview 2 + 3): swipe left/right
 * between pages, pinch-to-zoom, tap to hide the bars, and a bottom
 * thumbnail strip (tap jumps to the page, current page highlighted).
 *
 * The viewer shows the CURRENT working state, not the original file:
 * [order] is the page order (moved pages appear moved), [rotations]
 * rotates each page's render, and [deleted] pages are excluded from the
 * pager and the strip. The working state lives only in PdfDetailScreen
 * (PdfViewModel holds none of it), so the detail screen passes it in
 * through its onPageClick — see the coordinator handoff below. An empty
 * [order] means "untouched file" (natural 0..n-1 order).
 *
 * Rendering reuses the existing mechanism: [PdfViewModel.renderThumbnail]
 * (same cache + private-copy pattern as the PdfDetailScreen page rows).
 * The main page renders at 150 dpi, strip thumbnails at the default 96 dpi.
 * Rotation is applied to the private copy AFTER the render, so the
 * ViewModel's cache stays unrotated and can never go stale: every open
 * re-reads the current params and re-renders. PDF edits (mvp-7): pages in
 * [edited] prefer their edit file over the render, with the same rotation
 * applied on top; an Edit button in the top bar opens ReviewScreen for
 * the current page via [onEditPage]. Out of scope by design: share /
 * rotate / delete inside the viewer (that is parity gap 7, a separate batch).
 *
 * Wiring (coordinator): in MainActivity, the PDF_DETAIL route's
 * onPageClick already receives (pdfId, page, order, rotations, deleted)
 * — stash them in the detail entry's savedStateHandle and navigate to
 * "viewer/{pdfId}/{page}"; the VIEWER route reads them back and passes
 * them here. Exact code is in the mvp-7 handoff report.
 * Arabic default, full RTL.
 */
@Composable
fun PageViewerScreen(
    pdfId: String,
    initialPage: Int = 0,
    onBack: () -> Unit,
    viewModel: PdfViewModel = viewModel(),
    // Working state from the detail screen (defaults = untouched file).
    order: List<Int> = emptyList(),
    rotations: Map<Int, Int> = emptyMap(),
    deleted: Set<Int> = emptySet(),
    // PDF-page edits (mvp-7): page index → edit-file path, from the detail screen.
    edited: Map<Int, String> = emptyMap(),
    // Opens ReviewScreen for one PDF page. Null until the coordinator wires it.
    onEditPage: ((pdfId: String, page: Int) -> Unit)? = null
) {
    var record by remember { mutableStateOf<PdfFile?>(null) }

    // Same lookup as PdfDetailScreen: pdfId is the Room id as a string.
    LaunchedEffect(pdfId) {
        val id = pdfId.toLongOrNull() ?: return@LaunchedEffect
        record = viewModel.findPdfFile(id)
    }

    val rec = record
    if (rec == null || rec.pageCount <= 0) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.pdf_not_found))
                Button(
                    onClick = onBack,
                    modifier = Modifier.padding(top = 16.dp)
                ) { Text(stringResource(R.string.back)) }
            }
        }
        return
    }
    PageViewerContent(
        record = rec,
        initialPage = initialPage,
        onBack = onBack,
        viewModel = viewModel,
        order = order,
        rotations = rotations,
        deleted = deleted,
        edited = edited,
        onEditPage = onEditPage
    )
}

@Composable
private fun PageViewerContent(
    record: PdfFile,
    initialPage: Int,
    onBack: () -> Unit,
    viewModel: PdfViewModel,
    order: List<Int> = emptyList(),
    rotations: Map<Int, Int> = emptyMap(),
    deleted: Set<Int> = emptySet(),
    edited: Map<Int, String> = emptyMap(),
    onEditPage: ((pdfId: String, page: Int) -> Unit)? = null
) {
    val pageCount = record.pageCount
    // Working-state pager: the working order, minus deleted pages.
    // An empty order means the untouched file (natural order).
    val visiblePages = remember(order, deleted, pageCount) {
        val base = if (order.isEmpty()) (0 until pageCount).toList() else order
        base.filter { it in 0 until pageCount && it !in deleted }
    }
    if (visiblePages.isEmpty()) {
        // Every page is deleted in this edit: nothing to view.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(stringResource(R.string.live_no_visible_pages))
                Button(
                    onClick = onBack,
                    modifier = Modifier.padding(top = 16.dp)
                ) { Text(stringResource(R.string.back)) }
            }
        }
        return
    }
    // The tapped page's position in the visible list; a deleted tap
    // falls back to the nearest visible page after it (else the last).
    val startPos = visiblePages.indexOf(initialPage).takeIf { it >= 0 }
        ?: visiblePages.indexOfFirst { it > initialPage }.takeIf { it >= 0 }
        ?: visiblePages.lastIndex
    val pagerState = rememberPagerState(
        initialPage = startPos,
        pageCount = { visiblePages.size }
    )
    val scope = rememberCoroutineScope()
    val currentPage = pagerState.currentPage
    // Pager positions are positions in visiblePages; the counter shows
    // the ORIGINAL page number over the viewable count.
    val actualPage = visiblePages.getOrNull(currentPage) ?: visiblePages[0]

    // Live edits (mvp-7): an edit made from THIS viewer returns here
    // first — the detail screen drains the pending list on return, but
    // until then the viewer merges pending results for its own record
    // so the edited page shows immediately. Peek only, never consume.
    val pendingEdits by viewModel.pendingPdfEdits.collectAsState()
    val liveEdited = remember(edited, pendingEdits, record.id) {
        edited + pendingEdits.filter { it.pdfId == record.id.toString() }
            .associate { it.page to it.path }
    }

    // Tap-to-hide: one flag for the top bar + thumbnail strip.
    var uiVisible by rememberSaveable { mutableStateOf(true) }

    // One zoom state for the visible page; reset on every page change
    // (a fresh page starts at 1x). While zoomed the pager stops swiping
    // so a one-finger drag pans the zoomed page instead of flipping it.
    var scale by remember { mutableStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    LaunchedEffect(currentPage) {
        scale = 1f
        offset = Offset.Zero
    }
    val transformState = rememberTransformableState { zoomChange, panChange, _ ->
        scale = (scale * zoomChange).coerceIn(1f, 4f)
        offset = if (scale > 1f) offset + panChange else Offset.Zero
    }
    fun resetZoom() {
        scale = 1f
        offset = Offset.Zero
    }

    // Keep the current thumbnail visible in the strip.
    val stripState = rememberLazyListState()
    LaunchedEffect(currentPage) {
        val firstVisible = stripState.firstVisibleItemIndex
            if (currentPage - firstVisible > 8 || firstVisible - currentPage > 8) {
                stripState.scrollToItem(currentPage)
            } else {
                stripState.animateScrollToItem(currentPage)
            }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
    ) {
        if (uiVisible) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(end = 16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back)
                    )
                }
                Text(
                    text = bidiWrap(record.name),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${actualPage + 1} / ${visiblePages.size}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                // PDF-page edit (mvp-7): crop + filters for the current page.
                if (onEditPage != null) {
                    IconButton(onClick = { onEditPage.invoke(record.id.toString(), actualPage) }) {
                        Icon(
                            Icons.Filled.Edit,
                            contentDescription = stringResource(R.string.pdfedit_edit_page)
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.weight(1f)) {
            HorizontalPager(
                state = pagerState,
                userScrollEnabled = scale <= 1f,
                modifier = Modifier.fillMaxSize()
            ) { pos ->
                // Pager positions are positions in visiblePages; the
                // page itself is the ORIGINAL page index (rotation
                // lookup is by original index).
                val actual = visiblePages[pos]
                ViewerPage(
                    page = actual,
                    rotation = rotations[actual] ?: 0,
                    record = record,
                    viewModel = viewModel,
                    transformState = transformState,
                    scale = scale,
                    offset = offset,
                    onTap = { uiVisible = !uiVisible },
                    onDoubleTap = { resetZoom() },
                    editedPath = liveEdited[actual]
                )
            }
        }

        if (uiVisible) {
            LazyRow(
                state = stripState,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(vertical = 8.dp)
            ) {
                items(visiblePages.size, key = { visiblePages[it] }) { pos ->
                    val actual = visiblePages[pos]
                    ViewerThumb(
                        page = actual,
                        rotation = rotations[actual] ?: 0,
                        record = record,
                        viewModel = viewModel,
                        selected = pos == currentPage,
                        onClick = {
                            scope.launch { pagerState.animateScrollToPage(pos) }
                        },
                        editedPath = liveEdited[actual]
                    )
                }
            }
        }
    }
}

/**
 * One full-screen page: renders on demand via [PdfViewModel.renderThumbnail]
 * at 150 dpi and keeps a private copy of the cache bitmap (same pattern
 * as the PdfDetailScreen rows — the cache owns its bitmap, the copy is
 * recycled when the page leaves composition). An edited page (mvp-7)
 * prefers its edit file (bounded full decode) over the render, with the
 * same rotation applied on top; a missing edit file falls back to the
 * render, never blank.
 */
@Composable
private fun ViewerPage(
    page: Int,
    rotation: Int = 0,
    record: PdfFile,
    viewModel: PdfViewModel,
    transformState: androidx.compose.foundation.gestures.TransformableState,
    scale: Float,
    offset: Offset,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    editedPath: String? = null
) {
    var bmp by remember(page, rotation, editedPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page, rotation, editedPath) {
        val editedCopy = if (editedPath != null) {
            val f = File(editedPath)
            if (f.isFile) viewModel.decodeBounded(f)
            else null
        } else null
        val bitmap = editedCopy ?: run {
            val src = viewModel.renderThumbnail(record, page, dpi = 150f)
            // The cache bitmap is used unrotated; rotation is applied via graphicsLayer below.
            src?.takeIf { !it.isRecycled }
        }
        if (bitmap != null) {
            // Never recycle a displayed bitmap (see PdfDetailScreen):
            // dropping the reference lets the GC reclaim the pixels.
            bmp = bitmap
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .transformable(transformState)
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { onDoubleTap() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        val b = bmp
        if (b != null && !b.isRecycled) {
            Image(
                bitmap = b.asImageBitmap(),
                contentDescription = stringResource(R.string.page_label, page + 1),
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        rotationZ = rotation.toFloat()
                        translationX = offset.x
                        translationY = offset.y
                    }
            )
        } else {
            CircularProgressIndicator(color = AmberAccent)
        }
    }
}

/** One strip thumbnail: 96 dpi render, amber border when it is the current page.
 *  An edited page (mvp-7) prefers its edit file (bounded 512 px decode),
 *  rotation applied on top; a missing edit file falls back to the render. */
@Composable
private fun ViewerThumb(
    page: Int,
    rotation: Int = 0,
    record: PdfFile,
    viewModel: PdfViewModel,
    selected: Boolean,
    onClick: () -> Unit,
    editedPath: String? = null
) {
    var bmp by remember(page, rotation, editedPath) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(page, rotation, editedPath) {
        val editedCopy = if (editedPath != null) {
            val f = File(editedPath)
            if (f.isFile) viewModel.decodeBounded(f, maxSide = 512)
            else null
        } else null
        val bitmap = editedCopy ?: run {
            val src = viewModel.renderThumbnail(record, page)
            src?.takeIf { !it.isRecycled }
        }
        if (bitmap != null) {
            // Never recycle a displayed bitmap (see PdfDetailScreen):
            // dropping the reference lets the GC reclaim the pixels.
            bmp = bitmap
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(width = 48.dp, height = 64.dp)
                .border(
                    width = if (selected) 2.dp else 1.dp,
                    color = if (selected) AmberAccent
                    else MaterialTheme.colorScheme.outlineVariant,
                    shape = RoundedCornerShape(4.dp)
                )
                .background(Color.White, RoundedCornerShape(4.dp)),
            contentAlignment = Alignment.Center
        ) {
            val b = bmp
            if (b != null && !b.isRecycled) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = stringResource(R.string.page_label, page + 1),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotation.toFloat() }
                )
            }
        }
        Text(
            text = "${page + 1}",
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) AmberAccent
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}

/**
 * Returns this bitmap unchanged for 0°, else a NEW bitmap rotated by
 * [degrees] (the input is recycled). Used by the viewer, the strip and
 * the detail grid so every preview shows the working-state rotation;
 * the ViewModel's thumbnail cache is never rotated, so it can never
 * serve a stale rotation. Defined here because the viewer owns the
 * rotation rendering; PdfDetailScreen (same package) reuses it.
 */
internal fun Bitmap.rotatedBy(degrees: Int): Bitmap {
    val d = ((degrees % 360) + 360) % 360
    if (d == 0) return this
    val matrix = Matrix().apply { postRotate(d.toFloat()) }
    val out = Bitmap.createBitmap(this, 0, 0, width, height, matrix, true)
    recycle()
    return out
}
