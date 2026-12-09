package com.qirtas.scanner.ui.screens

import android.graphics.Bitmap
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.data.PdfFile
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.bidiWrap
import com.qirtas.scanner.ui.theme.AmberAccent
import com.qirtas.scanner.ui.theme.InkBlue
import com.qirtas.scanner.ui.theme.InkText
import com.qirtas.scanner.ui.theme.PaperCard
import com.qirtas.scanner.ui.theme.PaperWhite

/**
 * Document preview ("المعاينة من برا"): a 2-column grid of full page
 * images with the page number centred below each page, a top bar
 * (back + editable title + ⋮ menu) and a fixed bottom toolbar
 * (Edit / Share / Sign).
 *
 * This screen only previews and routes: every toolbar action is a
 * callback the coordinator wires to an existing capability. It renders
 * pages with the same on-demand thumbnail rule as PdfDetailScreen —
 * each visible cell loads its own private copy of the ViewModel cache
 * bitmap (96 dpi — a grid cell is ~170 dp wide; 150 dpi only bloats
 * the shared cache) and recycles it when it leaves composition;
 * nothing is rendered eagerly.
 *
 * Deliberately NOT here: Tags (no tag mechanism exists for PdfFile —
 * tags live only on scanned Documents), the floating AI card, cloud,
 * paywall or ads. "To Word" and "Add page" are omitted until a PDF
 * capability exists behind them — no dead buttons are shown.
 */
@Composable
fun DocumentPreviewScreen(
    pdfId: String,
    viewModel: PdfViewModel = viewModel(),
    onBack: () -> Unit,
    onEdit: (String) -> Unit,
    onOpenPage: (String, Int) -> Unit,
    onShare: (String) -> Unit,
    onSign: (String) -> Unit,
    onRename: (String, String) -> Unit
) {
    val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val pdfs by viewModel.pdfs.collectAsState()
    val record = remember(pdfs, pdfId) {
        pdfId.toLongOrNull()?.let { id -> pdfs.firstOrNull { it.id == id } }
    }

    // Editable title (commits through onRename -> PdfViewModel.renamePdf).
    var editingTitle by rememberSaveable { mutableStateOf(false) }
    var titleDraft by rememberSaveable { mutableStateOf("") }
    var menuExpanded by remember { mutableStateOf(false) }

    fun commitRename(rec: PdfFile) {
        val name = titleDraft.trim()
        if (name.isNotBlank() && name != rec.name) onRename(pdfId, name)
        editingTitle = false
    }

    Scaffold(
        containerColor = PaperWhite,
        topBar = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PaperWhite)
                    .padding(start = 4.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
            ) {
                IconButton(onClick = {
                    if (editingTitle) editingTitle = false else onBack()
                }) {
                    Icon(
                        Icons.Filled.ArrowBack,
                        contentDescription = stringResource(R.string.back),
                        tint = InkText
                    )
                }
                if (record == null) {
                    Text(
                        text = stringResource(R.string.pdf_not_found),
                        style = MaterialTheme.typography.titleLarge,
                        color = InkText,
                        modifier = Modifier.weight(1f)
                    )
                } else if (editingTitle) {
                    TextField(
                        value = titleDraft,
                        onValueChange = { titleDraft = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleLarge.copy(color = InkText),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { commitRename(record) }),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = AmberAccent,
                            unfocusedIndicatorColor = AmberAccent
                        ),
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    // Dashed underline, like the reference: tap to rename.
                    Text(
                        text = bidiWrap(record.name),
                        style = MaterialTheme.typography.titleLarge,
                        color = InkText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .clickable {
                                titleDraft = record.name
                                editingTitle = true
                            }
                            .drawBehind {
                                val y = size.height - 2.dp.toPx()
                                drawLine(
                                    color = InkText.copy(alpha = 0.45f),
                                    start = Offset(0f, y),
                                    end = Offset(size.width, y),
                                    strokeWidth = 1.dp.toPx(),
                                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f), 0f)
                                )
                            }
                            .padding(vertical = 4.dp)
                    )
                }
                Box {
                    IconButton(onClick = { menuExpanded = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.preview_menu),
                            tint = InkText
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.preview_edit)) },
                            onClick = {
                                menuExpanded = false
                                onEdit(pdfId)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.share)) },
                            onClick = {
                                menuExpanded = false
                                onShare(pdfId)
                            }
                        )
                    }
                }
            }
        },
        bottomBar = {
            // Fixed bottom toolbar: three actions, icon + label each.
            Row(
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(PaperCard)
                    .padding(vertical = 8.dp)
            ) {
                PreviewToolbarAction(
                    icon = Icons.Filled.Edit,
                    label = stringResource(R.string.preview_edit),
                    onClick = { onEdit(pdfId) }
                )
                PreviewToolbarAction(
                    icon = Icons.Filled.Share,
                    label = stringResource(R.string.share),
                    onClick = { onShare(pdfId) }
                )
                PreviewToolbarAction(
                    icon = Icons.Filled.Brush,
                    label = stringResource(R.string.preview_sign),
                    onClick = { onSign(pdfId) }
                )
            }
        }
    ) { padding ->
        val rec = record
        if (rec == null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(16.dp)
            ) {
                Text(stringResource(R.string.pdf_not_found), color = InkText)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { backDispatcher?.onBackPressed() }) {
                    Text(stringResource(R.string.back))
                }
            }
            return@Scaffold
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            items((0 until rec.pageCount).toList()) { pageIndex ->
                PagePreviewCell(
                    record = rec,
                    pageIndex = pageIndex,
                    viewModel = viewModel,
                    onClick = { onOpenPage(pdfId, pageIndex) }
                )
            }
        }
    }
}

/** One toolbar action: icon above its label, Qirtas ink-blue on white. */
@Composable
private fun PreviewToolbarAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Icon(icon, contentDescription = label, tint = InkBlue, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = InkText,
            maxLines = 1
        )
    }
}

/**
 * One page in the grid: white card with the full page image, page
 * number centred below ("01", "02", …). Tap opens the page viewer.
 * Thumbnail ownership follows PdfDetailScreen: a private copy of the
 * cache bitmap, recycled when the cell leaves composition.
 */
@Composable
private fun PagePreviewCell(
    record: PdfFile,
    pageIndex: Int,
    viewModel: PdfViewModel,
    onClick: () -> Unit
) {
    var thumb by remember(pageIndex) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(pageIndex) {
        // OOM fix (2026-12-09): 96 dpi, not 150 — a grid cell is
        // ~170 dp wide, and a 150-dpi entry costs 8.7 MB in the shared
        // 16-entry thumbnail cache vs 3.6 MB at 96 dpi.
        val src = viewModel.renderThumbnail(record, pageIndex)
        val copy = src?.takeIf { !it.isRecycled }
            ?.copy(Bitmap.Config.ARGB_8888, false)
        if (copy != null) {
            // Never recycle a displayed bitmap (see PdfDetailScreen):
            // dropping the reference lets the GC reclaim the pixels.
            thumb = copy
        }
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = PaperCard),
            elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            val bmp = thumb?.takeIf { !it.isRecycled }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = stringResource(R.string.page_label, pageIndex + 1),
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(bmp.width.toFloat() / bmp.height)
                )
            } else {
                // Placeholder keeps the grid stable while the page renders.
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f / 1.414f)
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = "%02d".format(pageIndex + 1),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = InkText,
            textAlign = TextAlign.Center
        )
    }
}
