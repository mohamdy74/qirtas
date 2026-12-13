package com.qirtas.scanner.ui.screens

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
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
import androidx.compose.foundation.lazy.items as lazyListItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sort
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.core.content.FileProvider
import com.qirtas.scanner.R
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.pdf.BatchRename
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.PdfViewModel.PdfSort
import com.qirtas.scanner.ui.bidiWrap
import com.qirtas.scanner.ui.pdfMeta
import kotlinx.coroutines.launch

/**
 * Files tab: the library as a grid of mini file cards (CamScanner-style),
 * long-press + drag to reorder (persisted via PdfViewModel.reorderPdfs),
 * checkbox multi-select + merge, per-card delete, import.
 * Layouts mirror in RTL; the grid is LazyVerticalGrid (2 columns).
 */
@Composable
fun FilesScreen(
    onPdfClick: (Long) -> Unit,
    onTrashClick: () -> Unit = {},
    viewModel: PdfViewModel = viewModel()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pdfs by viewModel.sortedPdfs.collectAsState()
    val sort by viewModel.sort.collectAsState()
    val query by viewModel.query.collectAsState()
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var status by remember { mutableStateOf("") }
    var listView by remember { mutableStateOf(false) }
    var showSortMenu by remember { mutableStateOf(false) }

    // Shared picker guard (SafeLaunch.kt): shows a message instead of
    // killing the app when a system picker is missing/broken.
    val safeLaunch = { l: () -> Unit -> context.safeLaunch(l) { status = it } }
    var showRename by remember { mutableStateOf(false) }
    var renamePattern by remember { mutableStateOf("") }
    var previewRecord by remember { mutableStateOf<PdfFile?>(null) }

    DisposableEffect(Unit) {
        onDispose { viewModel.setQuery("") }
    }

    // Local order during a drag; synced from the flow when not dragging.
    var draggingId by remember { mutableStateOf<Long?>(null) }
    var ordered by remember { mutableStateOf<List<PdfFile>>(emptyList()) }
    LaunchedEffect(pdfs) {
        if (draggingId == null) ordered = pdfs
    }
    // Item bounds in the grid's viewport coordinates (for drag hit-testing).
    val positions = remember { mutableStateMapOf<Long, Rect>() }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var dragStartRect by remember { mutableStateOf(Rect.Zero) }

    fun onPdfsPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val n = viewModel.importPdfs(uris)
            status = context.resources.getQuantityString(R.plurals.imported_count, n, n)
        }
    }

    /** Shares the selected PDFs via the system chooser (same
     *  FileProvider pattern as PdfDetailScreen's single-file share). */
    fun shareSelected(records: List<PdfFile>) {
        if (records.isEmpty()) return
        try {
            val uris = ArrayList(records.map { record ->
                FileProvider.getUriForFile(
                    context, "${context.packageName}.fileprovider",
                    viewModel.pdfFile(record)
                )
            })
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "application/pdf"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(
                Intent.createChooser(intent, context.getString(R.string.share))
            )
        } catch (e: Exception) {
            status = context.getString(R.string.status_share_failed)
        }
    }

    /** Drag-to-reorder handlers shared by the grid card and the list
     *  row — the two call sites were byte-identical copies (audit P2). */
    fun dragStart(id: Long) {
        draggingId = id
        dragOffset = Offset.Zero
        dragStartRect = positions[id] ?: Rect.Zero
    }
    fun dragBy(id: Long, amount: Offset) {
        dragOffset += amount
        val finger = dragStartRect.topLeft + dragOffset
        val target = positions.entries.firstOrNull { (entryId, rect) ->
            entryId != id && rect.contains(finger)
        }
        if (target != null) {
            val from = ordered.indexOfFirst { it.id == id }
            val to = ordered.indexOfFirst { it.id == target.key }
            if (from >= 0 && to >= 0 && from != to) {
                ordered = ordered.toMutableList().also {
                    it.add(to, it.removeAt(from))
                }
            }
        }
    }
    fun dragEnd() {
        viewModel.reorderPdfs(ordered.map { it.id })
        draggingId = null
        dragOffset = Offset.Zero
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { viewModel.setQuery(it) },
            label = { Text(stringResource(R.string.search_pdfs)) },
            leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { viewModel.setQuery("") }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = stringResource(R.string.search_clear)
                        )
                    }
                }
            },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.nav_files),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onTrashClick) {
                Text(stringResource(R.string.trash_button))
            }
            Button(onClick = {
                safeLaunch {
                    PickerBypass.launch(
                        context as Activity,
                        Intent(Intent.ACTION_GET_CONTENT).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        },
                        PickerCodes.FILES_PDFS
                    ) { resultCode, data ->
                        if (resultCode == Activity.RESULT_OK) onPdfsPicked(data.pickUris())
                    }
                }
            }) {
                Text(stringResource(R.string.import_pdf_button))
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                TextButton(onClick = { showSortMenu = true }) {
                    Icon(Icons.Filled.Sort, contentDescription = null)
                    Text(
                        text = when (sort) {
                            PdfSort.DATE -> stringResource(R.string.files_sort_by_date)
                            PdfSort.NAME -> stringResource(R.string.files_sort_by_name)
                            PdfSort.SIZE -> stringResource(R.string.files_sort_by_size)
                        },
                        modifier = Modifier.padding(start = 4.dp)
                    )
                }
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false }
                ) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_sort_by_date)) },
                        onClick = { viewModel.setSort(PdfSort.DATE); showSortMenu = false }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_sort_by_name)) },
                        onClick = { viewModel.setSort(PdfSort.NAME); showSortMenu = false }
                    )
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.files_sort_by_size)) },
                        onClick = { viewModel.setSort(PdfSort.SIZE); showSortMenu = false }
                    )
                }
            }
            IconButton(onClick = { listView = !listView }) {
                Icon(
                    if (listView) Icons.Filled.GridView else Icons.Filled.List,
                    contentDescription = stringResource(
                        if (listView) R.string.files_grid_view else R.string.files_list_view
                    )
                )
            }
        }
        if (selected.isNotEmpty()) {
            val selectedRecords = ordered.filter { it.id in selected }
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                Text(
                    text = pluralStringResource(R.plurals.files_selected_count, selectedRecords.size, selectedRecords.size),
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    TextButton(
                        onClick = { selected = ordered.map { it.id }.toSet() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.files_select_all))
                    }
                    TextButton(
                        onClick = { selected = emptySet() },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.files_deselect_all))
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = { showRename = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.rename_button))
                    }
                    if (selected.size >= 2) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val merged = viewModel.merge(selected.toList())
                                    if (merged != null) {
                                        selected = emptySet()
                                        status = context.getString(R.string.status_merged_saved)
                                        onPdfClick(merged.id)
                                    } else {
                                        viewModel.consumeNotice()?.let { status = it }
                                    }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                context.resources.getQuantityString(
                                    R.plurals.merge_count, selected.size, selected.size
                                )
                            )
                        }
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Button(
                        onClick = {
                            viewModel.trashPdfs(selectedRecords)
                            selected = emptySet()
                            status = context.getString(R.string.status_moved_to_trash)
                        },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.files_delete))
                    }
                    Button(
                        onClick = { shareSelected(selectedRecords) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.share))
                    }
                }
            }
        }
        if (ordered.isEmpty()) {
            Text(stringResource(if (query.isBlank()) R.string.empty_pdfs else R.string.files_no_search_results))
        } else if (listView) {
            LazyColumn(
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                // `items` is already imported for the grid
                // (lazy.grid); the list's `items` comes in aliased.
                lazyListItems(ordered, key = { it.id }) { record ->
                    FileRow(
                        record = record,
                        viewModel = viewModel,
                        selected = record.id in selected,
                        onSelectChange = { checked ->
                            selected = if (checked) selected + record.id
                            else selected - record.id
                        },
                        onDelete = {
                            viewModel.trashPdf(record)
                            status = context.getString(R.string.status_moved_to_trash)
                        },
                        onClick = { onPdfClick(record.id) },
                        onLongClick = { previewRecord = record },
                        isDragging = draggingId == record.id,
                        dragOffset = if (draggingId == record.id) dragOffset else Offset.Zero,
                        onPositioned = { rect -> positions[record.id] = rect },
                        onDragStart = { dragStart(record.id) },
                        onDrag = { amount -> dragBy(record.id, amount) },
                        onDragEnd = { dragEnd() }
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(ordered, key = { it.id }) { record ->
                    FileCard(
                        record = record,
                        viewModel = viewModel,
                        selected = record.id in selected,
                        onSelectChange = { checked ->
                            selected = if (checked) selected + record.id
                            else selected - record.id
                        },
                        onDelete = {
                            viewModel.trashPdf(record)
                            status = context.getString(R.string.status_moved_to_trash)
                        },
                        onClick = { onPdfClick(record.id) },
                        onLongClick = { previewRecord = record },
                        isDragging = draggingId == record.id,
                        dragOffset = if (draggingId == record.id) dragOffset else Offset.Zero,
                        onPositioned = { rect -> positions[record.id] = rect },
                        onDragStart = { dragStart(record.id) },
                        onDrag = { amount -> dragBy(record.id, amount) },
                        onDragEnd = { dragEnd() }
                    )
                }
            }
        }
        if (status.isNotEmpty()) {
            Text(
                text = status,
                modifier = Modifier
                    .padding(vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
            )
        }
        previewRecord?.let { record ->
            QuickPreviewDialog(
                record = record,
                viewModel = viewModel,
                onOpen = {
                    previewRecord = null
                    onPdfClick(record.id)
                },
                onDismiss = { previewRecord = null }
            )
        }
        if (showRename) {
            val selectedRecords = ordered.filter { it.id in selected }
            AlertDialog(
                onDismissRequest = { showRename = false },
                title = { Text(stringResource(R.string.rename_button)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = renamePattern,
                            onValueChange = { renamePattern = it },
                            label = { Text(stringResource(R.string.rename_pattern_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = stringResource(R.string.rename_pattern_help),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (renamePattern.isNotBlank()) {
                            Text(
                                text = stringResource(R.string.rename_preview),
                                style = MaterialTheme.typography.titleSmall
                            )
                            BatchRename.preview(
                                renamePattern, selectedRecords.size
                            ).forEach { name ->
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showRename = false
                            scope.launch {
                                val n = viewModel.batchRename(
                                    selectedRecords,
                                    renamePattern.ifBlank { "{n}" }
                                )
                                selected = emptySet()
                                status = context.getString(R.string.status_renamed, n)
                            }
                        },
                        enabled = selectedRecords.isNotEmpty()
                    ) { Text(stringResource(R.string.rename_apply)) }
                },
                dismissButton = {
                    TextButton(onClick = { showRename = false }) {
                        Text(stringResource(R.string.preview_close))
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileCard(
    record: PdfFile,
    viewModel: PdfViewModel,
    selected: Boolean,
    onSelectChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isDragging: Boolean,
    dragOffset: Offset,
    onPositioned: (Rect) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit
) {
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(record.id) {
        thumb = viewModel.renderThumbnail(record, 0)
    }
    val context = LocalContext.current
    val meta = pdfMeta(context, record)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .graphicsLayer {
                translationX = dragOffset.x
                translationY = dragOffset.y
                scaleX = if (isDragging) 1.05f else 1f
                scaleY = if (isDragging) 1.05f else 1f
                shadowElevation = if (isDragging) 16f else 0f
            }
            .onGloballyPositioned { coords ->
                onPositioned(
                    Rect(
                        coords.positionInParent(),
                        coords.size.toSize()
                    )
                )
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(8.dp)
                ),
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
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = onSelectChange,
                modifier = Modifier.size(48.dp)
            )
            Text(
                text = bidiWrap(record.name),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.delete_file)
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            // Drag-to-reorder starts from the handle row only, so a
            // long-press anywhere else on the card opens the quick preview.
            modifier = Modifier.pointerInput(record.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { onDragStart() },
                    onDragEnd = { onDragEnd() },
                    onDragCancel = { onDragEnd() },
                    onDrag = { _, amount -> onDrag(amount) }
                )
            }
        ) {
            Icon(
                Icons.Filled.DragHandle,
                contentDescription = stringResource(R.string.drag_to_reorder),
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}

/**
 * List-view row: one file per row — larger thumbnail + name + meta
 * (same pdfMeta line as the grid card), checkbox, delete, and the
 * same long-press drag handle for reorder as [FileCard].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileRow(
    record: PdfFile,
    viewModel: PdfViewModel,
    selected: Boolean,
    onSelectChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    isDragging: Boolean,
    dragOffset: Offset,
    onPositioned: (Rect) -> Unit,
    onDragStart: () -> Unit,
    onDrag: (Offset) -> Unit,
    onDragEnd: () -> Unit
) {
    var thumb by remember { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(record.id) {
        thumb = viewModel.renderThumbnail(record, 0)
    }
    val context = LocalContext.current
    val meta = pdfMeta(context, record)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .graphicsLayer {
                translationX = dragOffset.x
                translationY = dragOffset.y
                scaleX = if (isDragging) 1.02f else 1f
                scaleY = if (isDragging) 1.02f else 1f
                shadowElevation = if (isDragging) 16f else 0f
            }
            .onGloballyPositioned { coords ->
                onPositioned(
                    Rect(
                        coords.positionInParent(),
                        coords.size.toSize()
                    )
                )
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(8.dp)
    ) {
        Box(
            modifier = Modifier
                .size(72.dp, 96.dp)
                .background(
                    MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(8.dp)
                ),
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
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 12.dp)
        ) {
            Text(
                text = bidiWrap(record.name),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1
            )
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
        // Drag-to-reorder starts from the handle only, so a long-press
        // anywhere else on the row opens the quick preview.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(36.dp)
                .pointerInput(record.id) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { onDragStart() },
                        onDragEnd = { onDragEnd() },
                        onDragCancel = { onDragEnd() },
                        onDrag = { _, amount -> onDrag(amount) }
                    )
                }
        ) {
            Icon(
                Icons.Filled.DragHandle,
                contentDescription = stringResource(R.string.drag_to_reorder),
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Checkbox(
            checked = selected,
            onCheckedChange = onSelectChange,
            modifier = Modifier.size(36.dp)
        )
        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
            Icon(
                Icons.Filled.Delete,
                contentDescription = stringResource(R.string.delete_file)
            )
        }
    }
}
