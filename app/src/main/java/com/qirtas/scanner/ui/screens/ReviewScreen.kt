package com.qirtas.scanner.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.scan.BarcodeDetector
import com.qirtas.scanner.scan.DocumentProcessor
import com.qirtas.scanner.scan.FilterPipeline
import com.qirtas.scanner.scan.ScanPreset
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.ScannerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.Point
import kotlin.math.roundToInt

/** Refilter debounce: slider ticks closer than this collapse into one run (audit F7). */
private const val REFILTER_DEBOUNCE_MS = 150L

/** Barcode detection waits this long after the last filtered image (audit F7). */
private const val BARCODE_DEBOUNCE_MS = 300L

/** Longest side of the downscaled copy barcode detection runs on (audit F7). */
private const val BARCODE_MAX_SIDE = 2048

/** Longest side of the small copy live filter thumbnails render from. */
private const val THUMB_MAX_SIDE = 256

/** Thumbnail regeneration waits this long after the last warp change,
 *  so corner drags don't queue a render per tick (same pattern as the
 *  refilter / barcode debounces above). */
private const val THUMB_DEBOUNCE_MS = 250L

/**
 * Review screen: manual corner adjustment + the full filter pipeline.
 *
 * Corners: auto-detected by OpenCV (or the full frame when detection
 * fails), draggable; dragging re-warps the page. Filters: our own
 * presets (filters-deep-scan.md) with a slider for every stage —
 * brightness, contrast, sharpness, ink strength, shadow removal,
 * white balance — never a fixed hidden value. AUTO explains its choice.
 *
 * PDF mode (mvp-7): when [pdfId] is set and [pdfPage] >= 0, the screen
 * edits one rendered PDF page instead of a scan page — crop (corners +
 * warp) + the same filter pipeline + live thumbnails, all unchanged.
 * It never touches scan machinery (no pageById, no saveProcessedBitmap,
 * no review* ViewModel state): the source is a render from
 * [PdfViewModel.renderPageForEdit] (or the previous edit file, so
 * re-editing stacks on the last edit), and Done writes the result to
 * the per-page edit file and reports it via [onPdfDone]. Existing call
 * sites (camera review + scanned-page review-edit) pass no PDF params
 * and behave exactly as before.
 */
@Composable
fun ReviewScreen(
    pageId: String = "",
    onDone: () -> Unit,
    viewModel: ScannerViewModel = viewModel(),
    // PDF-page edit mode (mvp-7). Defaults keep every existing call site working.
    pdfId: String? = null,
    pdfPage: Int = -1,
    pdfViewModel: PdfViewModel = viewModel(),
    onPdfDone: ((pdfId: String, page: Int, editPath: String) -> Unit)? = null
) {
    val isPdfMode = pdfId != null && pdfPage >= 0
    val scope = rememberCoroutineScope()
    var original by remember { mutableStateOf<Bitmap?>(null) }
    var warpedBase by remember { mutableStateOf<Bitmap?>(null) }
    var corners by remember { mutableStateOf<Array<Point>?>(null) }
    var filtered by remember { mutableStateOf<Bitmap?>(null) }
    // Ready preset first (Document default), filter follows it; the user
    // can still fine-tune the filter chips + sliders below.
    var scanPreset by remember { mutableStateOf(ScanPreset.DOCUMENT) }
    var preset by remember { mutableStateOf(ScanPreset.DOCUMENT.filter) }
    var docId by remember { mutableStateOf<Long?>(null) }
    var controls by remember { mutableStateOf(FilterPipeline.FilterControls()) }
    var autoReason by remember { mutableStateOf<String?>(null) }
    var displaySize by remember { mutableStateOf(androidx.compose.ui.geometry.Size.Zero) }
    // Batch 3: before/after compare + QR/barcode + auto-rotate.
    var compareFraction by remember { mutableStateOf(0.5f) }
    var barcodes by remember { mutableStateOf<List<BarcodeDetector.Code>>(emptyList()) }
    var barcodeStatus by remember { mutableStateOf("") }
    var rotateStatus by remember { mutableStateOf("") }
    var saveError by remember { mutableStateOf<String?>(null) }
    // Audit F7: the running refilter / rewarp jobs, so a new slider tick
    // or corner drag cancels the previous full-res run instead of
    // stacking concurrent pipelines.
    var refilterJob by remember { mutableStateOf<Job?>(null) }
    var rewarpJob by remember { mutableStateOf<Job?>(null) }
    // Audit F7: the AUTO explanation decision, computed once per warped
    // base image and cached keyed on that bitmap instance.
    var classificationBase by remember { mutableStateOf<Bitmap?>(null) }
    var cachedDecision by remember { mutableStateOf<FilterPipeline.AutoDecision?>(null) }
    // Live filter thumbnails (parity gap 9): one small downscaled copy
    // of the warped page, plus one rendered thumbnail per preset.
    // The cache is a snapshot map so a fresh set recomposes the row;
    // bitmaps are recycled on swap and on dispose, never while shown.
    var thumbBase by remember { mutableStateOf<Bitmap?>(null) }
    var staleThumbBase by remember { mutableStateOf<Bitmap?>(null) }
    val thumbCache = remember { mutableStateMapOf<FilterPipeline.FilterPreset, Bitmap>() }
    DisposableEffect(Unit) {
        onDispose {
            thumbCache.values.forEach { if (!it.isRecycled) it.recycle() }
            thumbCache.clear()
            listOfNotNull(thumbBase, staleThumbBase).forEach {
                if (!it.isRecycled) it.recycle()
            }
            // OOM fix: the three working bitmaps were never recycled —
            // they were left for the GC while the next screen allocated.
            listOfNotNull(original, warpedBase, filtered).forEach {
                if (!it.isRecycled) it.recycle()
            }
        }
    }
    val context = LocalContext.current

    // PDF mode: source bitmap + load failure. Full-frame corners (see below).
    var pdfLoadFailed by remember { mutableStateOf(false) }

    LaunchedEffect(pageId) {
        if (isPdfMode) return@LaunchedEffect
        val id = pageId.toLongOrNull() ?: return@LaunchedEffect
        val page = viewModel.pageById(id) ?: return@LaunchedEffect
        docId = page.docId
        // OOM fix: bound the working copy (3000 px longest side). The
        // old full-res load is ~200 MB on a 50 MP capture, and this
        // screen holds THREE full-res bitmaps at once (original +
        // warpedBase + filtered) — 600 MB against a 512 MB heap.
        // Export still reads the full-res file from disk, so quality
        // at export is unchanged.
        val bmp = withContext(Dispatchers.IO) {
            viewModel.loadBitmap(viewModel.pageFile(page), maxSide = 3000)
        } ?: return@LaunchedEffect
        original = bmp
        val stored = viewModel.reviewCorners?.takeIf { viewModel.reviewPageId == id }
        if (stored != null && stored.size == 8) {
            // P0-8: rotation restore — re-warp from the stored corners
            // (manual drags included) instead of re-detecting them.
            corners = stored.chunked(2).map { (x, y) ->
                Point(x.toDouble(), y.toDouble())
            }.toTypedArray()
            scanPreset = viewModel.reviewScanPreset
            preset = viewModel.reviewPreset
            controls = viewModel.reviewControls
        } else {
            val detected = withContext(Dispatchers.Default) { DocumentProcessor.detectCorners(bmp) }
            corners = detected ?: arrayOf(
                Point(0.0, 0.0),
                Point(bmp.width.toDouble(), 0.0),
                Point(bmp.width.toDouble(), bmp.height.toDouble()),
                Point(0.0, bmp.height.toDouble())
            )
            viewModel.reviewPageId = id
            viewModel.reviewCorners = corners!!.flatMap { listOf(it.x.toFloat(), it.y.toFloat()) }
            // Re-edit: the page file already carries the filter from a
            // previous save (Room page.filter) — reopen on that preset
            // instead of the Document default, so the editor shows what
            // was applied. Fresh imports carry their scan preset's filter
            // here too, so this is consistent for both paths.
            runCatching { FilterPipeline.FilterPreset.valueOf(page.filter) }.getOrNull()?.let { saved ->
                preset = saved
                scanPreset = ScanPreset.values().firstOrNull { it.filter == saved } ?: scanPreset
            }
            viewModel.reviewScanPreset = scanPreset
            viewModel.reviewPreset = preset
            viewModel.reviewControls = controls
        }
    }

    // PDF mode (mvp-7): the source is a render of the PDF page — or the
    // previous edit file when one exists, so re-editing stacks on the
    // last edit instead of discarding it. Full-frame corners: the render
    // IS the page, so there is nothing to auto-detect; the user drags in
    // to crop. No scan machinery is touched (no pageById, no review*
    // ViewModel state, no page.filter). The render is bounded at
    // PDF_EDIT_MAX_SIDE by renderPageForEdit (same OOM rule as scans);
    // the three working bitmaps are recycled in onDispose above.
    LaunchedEffect(pdfId, pdfPage) {
        if (!isPdfMode) return@LaunchedEffect
        val id = pdfId!!.toLongOrNull() ?: run { pdfLoadFailed = true; return@LaunchedEffect }
        val rec = pdfViewModel.findPdfFile(id)
            ?: run { pdfLoadFailed = true; return@LaunchedEffect }
        val editFile = pdfViewModel.pdfEditFile(pdfId, pdfPage)
        val bmp = withContext(Dispatchers.IO) {
            if (editFile.isFile) pdfViewModel.decodeBounded(editFile)
            else pdfViewModel.renderPageForEdit(rec, pdfPage)
        } ?: run { pdfLoadFailed = true; return@LaunchedEffect }
        original = bmp
        corners = arrayOf(
            Point(0.0, 0.0),
            Point(bmp.width.toDouble(), 0.0),
            Point(bmp.width.toDouble(), bmp.height.toDouble()),
            Point(0.0, bmp.height.toDouble())
        )
    }

    // P0-8: keep the ViewModel's copy in sync with every local edit
    // (corner drag, preset tap, slider tick) so the next recreation
    // restores it. Plain vars — no recomposition loop.
    // Scan mode only: PDF mode keeps no review* state (see above).
    LaunchedEffect(corners, scanPreset, preset, controls) {
        if (isPdfMode) return@LaunchedEffect
        val c = corners ?: return@LaunchedEffect
        viewModel.reviewCorners = c.flatMap { listOf(it.x.toFloat(), it.y.toFloat()) }
        viewModel.reviewScanPreset = scanPreset
        viewModel.reviewPreset = preset
        viewModel.reviewControls = controls
    }

    fun rewarp() {
        val bmp = original ?: return
        val c = corners ?: return
        rewarpJob?.cancel()
        rewarpJob = scope.launch(Dispatchers.Default) {
            val w = try {
                DocumentProcessor.warp(bmp, c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                return@launch
            } catch (e: Exception) {
                return@launch
            }
            try {
                withContext(Dispatchers.Main) {
                    val old = warpedBase
                    warpedBase = w
                    // New base image: the cached AUTO decision is stale.
                    classificationBase = null
                    cachedDecision = null
                    if (old != null && old !== w && !old.isRecycled) old.recycle()
                }
            } catch (e: CancellationException) {
                // Superseded while committing: drop the unused warp.
                if (!w.isRecycled) w.recycle()
                throw e
            }
        }
    }

    fun refilter() {
        val base = warpedBase ?: return
        refilterJob?.cancel()
        refilterJob = scope.launch(Dispatchers.Default) {
            // Debounce: slider ticks closer than 150ms collapse into one run.
            delay(REFILTER_DEBOUNCE_MS)
            if (base.isRecycled) return@launch
            val out = try {
                FilterPipeline.apply(base, preset, controls)
            } catch (e: CancellationException) {
                throw e
            } catch (e: OutOfMemoryError) {
                // OOM inside the filter pipeline is an Error, not an
                // Exception — without this it escapes and crashes.
                return@launch
            } catch (e: Exception) {
                // Stale job: the base was recycled by a newer warp while
                // this run was in flight. A newer job will redo it.
                return@launch
            }
            try {
                // AUTO explanation: the content classification is computed
                // ONCE per base image (cached keyed on the warped base),
                // not on every refilter.
                var decision: FilterPipeline.AutoDecision? = null
                if (preset == FilterPipeline.FilterPreset.AUTO) {
                    decision = if (classificationBase === base) cachedDecision else null
                    if (decision == null) {
                        val mat = Mat()
                        try {
                            Utils.bitmapToMat(base, mat)
                            decision = FilterPipeline.classifyContent(mat)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            decision = null
                        } finally {
                            mat.release()
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (decision != null) {
                        classificationBase = base
                        cachedDecision = decision
                    }
                    val old = filtered
                    filtered = out
                    if (old != null && old !== out && !old.isRecycled) old.recycle()
                    autoReason = decision?.reason
                }
            } catch (e: CancellationException) {
                // Superseded while committing: drop the unused result.
                if (!out.isRecycled) out.recycle()
                throw e
            }
        }
    }

    LaunchedEffect(corners) { rewarp() }
    LaunchedEffect(warpedBase, preset, controls) { refilter() }

    // Live filter thumbnails (parity gap 9): one small copy of the
    // warped page, regenerated when the warp changes, debounced so
    // corner drags don't queue a render per tick. The old base is kept
    // until the new thumbnails commit — the in-flight render below may
    // still be reading it, so it is only recycled after the swap.
    LaunchedEffect(warpedBase) {
        val base = warpedBase ?: return@LaunchedEffect
        delay(THUMB_DEBOUNCE_MS)
        try {
            if (base.isRecycled) return@LaunchedEffect
            val small = withContext(Dispatchers.Default) {
                val scale = minOf(1f, THUMB_MAX_SIDE.toFloat() / maxOf(base.width, base.height))
                Bitmap.createScaledBitmap(
                    base,
                    (base.width * scale).toInt().coerceAtLeast(1),
                    (base.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }
            staleThumbBase = thumbBase
            thumbBase = small
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stale run: the base was recycled by a newer warp while
            // this copy was in flight. A newer run will redo it.
        }
    }

    // Render every preset from the small copy — never a full-res run
    // per preset. Thumbnails preview the preset with default controls
    // (sliders fine-tune after the tap); the whole set swaps in on Main
    // and the previous set is recycled only after the swap, so a
    // thumbnail is never recycled while on screen.
    LaunchedEffect(thumbBase) {
        val small = thumbBase ?: return@LaunchedEffect
        val rendered = mutableMapOf<FilterPipeline.FilterPreset, Bitmap>()
        var committed = false
        try {
            for (p in FilterPipeline.FilterPreset.values()) {
                val out = withContext(Dispatchers.Default) {
                    if (small.isRecycled) null
                    else FilterPipeline.apply(small, p, FilterPipeline.FilterControls())
                } ?: continue
                rendered[p] = out
            }
            withContext(Dispatchers.Main) {
                thumbCache.values.forEach { if (!it.isRecycled) it.recycle() }
                thumbCache.clear()
                thumbCache.putAll(rendered)
                committed = true
                staleThumbBase?.let { old ->
                    if (!old.isRecycled) old.recycle()
                    staleThumbBase = null
                }
            }
        } catch (e: CancellationException) {
            if (!committed) rendered.values.forEach { if (!it.isRecycled) it.recycle() }
            throw e
        } catch (e: Exception) {
            if (!committed) rendered.values.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    // QR/barcode detection on the filtered page (ZXing, offline).
    // Debounced: the LaunchedEffect restarts on every filtered change,
    // so the delay only elapses after the filter settles — not on every
    // slider tick. Detection runs on a downscaled copy (longest side
    // <= 2048px): a QR spanning 1/4 of the page is still ~500px wide,
    // ~9px per module for a dense code, which ZXing reads, while the
    // transient IntArray(w*h) + getPixels drops ~4x vs 12MP.
    // Note: the returned code boxes are in downscaled coordinates, but
    // the UI only shows format + text, so no rescaling is needed.
    LaunchedEffect(filtered) {
        val bmp = filtered ?: return@LaunchedEffect
        delay(BARCODE_DEBOUNCE_MS)
        try {
            val small = withContext(Dispatchers.Default) {
                val scale = minOf(1f, BARCODE_MAX_SIDE.toFloat() / maxOf(bmp.width, bmp.height))
                Bitmap.createScaledBitmap(
                    bmp,
                    (bmp.width * scale).toInt().coerceAtLeast(1),
                    (bmp.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            }
            try {
                barcodes = withContext(Dispatchers.Default) { BarcodeDetector.detect(small) }
            } finally {
                if (!small.isRecycled) small.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Stale run: the filtered bitmap was replaced/recycled by a
            // newer refilter before this copy finished. Ignore it.
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            if (isPdfMode) stringResource(R.string.pdfedit_title)
            else stringResource(R.string.review_title)
        )
        if (isPdfMode && pdfLoadFailed) {
            Text(stringResource(R.string.pdf_not_found))
            Button(onClick = onDone) { Text(stringResource(R.string.back)) }
        }
        val bmp = original
        if (bmp != null && corners != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(bmp.width.toFloat() / bmp.height)
                    .onSizeChanged { displaySize = androidx.compose.ui.geometry.Size(it.width.toFloat(), it.height.toFloat()) }
            ) {
                androidx.compose.foundation.Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                )
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val pts = corners!!.map { p ->
                        Offset(
                            (p.x / bmp.width * size.width).toFloat(),
                            (p.y / bmp.height * size.height).toFloat()
                        )
                    }
                    for (i in pts.indices) {
                        drawLine(Color(0xFFE9A319), pts[i], pts[(i + 1) % pts.size], strokeWidth = 4f)
                    }
                }
                val halfHandlePx = with(LocalDensity.current) { 20.dp.toPx() }
                corners!!.forEachIndexed { index, point ->
                    val dx = (point.x / bmp.width * displaySize.width).toFloat()
                    val dy = (point.y / bmp.height * displaySize.height).toFloat()
                    Box(
                        modifier = Modifier
                            .offset { IntOffset((dx - halfHandlePx).roundToInt(), (dy - halfHandlePx).roundToInt()) }
                            .size(40.dp)
                            .background(Color(0xFFE9A319), CircleShape)
                            .pointerInput(index) {
                                detectDragGestures { change, dragAmount ->
                                    change.consume()
                                    val newCorners = corners!!.copyOf()
                                    val nx = ((dx + dragAmount.x) / displaySize.width * bmp.width)
                                        .toDouble().coerceIn(0.0, bmp.width.toDouble())
                                    val ny = ((dy + dragAmount.y) / displaySize.height * bmp.height)
                                        .toDouble().coerceIn(0.0, bmp.height.toDouble())
                                    newCorners[index] = Point(nx, ny)
                                    corners = newCorners
                                }
                            }
                    )
                }
            }
        }
        // Before/after compare (v1 batch 3): drag the slider to wipe
        // between the warped original (left) and the filtered result.
        val base = warpedBase
        val result = filtered
        if (base != null && result != null) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(result.width.toFloat() / result.height)
            ) {
                val full = size
                drawImage(
                    image = result.asImageBitmap(),
                    dstSize = IntSize(full.width.toInt(), full.height.toInt())
                )
                val splitX = full.width * compareFraction
                if (splitX > 0f) {
                    drawImage(
                        image = base.asImageBitmap(),
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(
                            (base.width * compareFraction).toInt().coerceAtLeast(1),
                            base.height
                        ),
                        dstOffset = IntOffset.Zero,
                        dstSize = IntSize(splitX.toInt().coerceAtLeast(1), full.height.toInt())
                    )
                }
                drawLine(
                    Color(0xFFE9A319),
                    Offset(splitX, 0f),
                    Offset(splitX, full.height),
                    strokeWidth = 6f
                )
            }
            Column {
                Slider(
                    value = compareFraction,
                    onValueChange = { compareFraction = it },
                    valueRange = 0f..1f
                )
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.compare_original))
                    Text(stringResource(R.string.compare_filtered))
                }
            }
        }
        // QR/barcode codes found in this page — tap to open / copy.
        if (barcodes.isNotEmpty()) {
            Text(stringResource(R.string.barcode_title))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                barcodes.forEach { code ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            if (code.text.startsWith("http://") || code.text.startsWith("https://")) {
                                val opened = runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(code.text))
                                    )
                                }.isSuccess
                                if (!opened) {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                        as ClipboardManager
                                    clipboard.setPrimaryClip(
                                        ClipData.newPlainText("qirtas-code", code.text)
                                    )
                                    barcodeStatus = context.getString(R.string.barcode_copied)
                                }
                            } else {
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE)
                                    as ClipboardManager
                                clipboard.setPrimaryClip(
                                    ClipData.newPlainText("qirtas-code", code.text)
                                )
                                barcodeStatus = context.getString(R.string.barcode_copied)
                            }
                        },
                        label = { Text("${code.format}: ${code.text.take(32)}") }
                    )
                }
            }
            if (barcodeStatus.isNotEmpty()) Text(barcodeStatus)
        }
        // One-tap enhance (v1 batch 3) + auto-rotate (v1 batch 3).
        // PDF mode: enhance only — a rendered PDF page is already
        // upright, and page rotation lives in the detail working state.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                // One tap: the AUTO pipeline with the measured defaults —
                // shadow removal + white balance + ink strength together.
                preset = FilterPipeline.FilterPreset.AUTO
                controls = FilterPipeline.FilterControls()
            }) { Text(stringResource(R.string.enhance_button)) }
            if (!isPdfMode) {
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val id = pageId.toLongOrNull() ?: return@launch
                    val page = viewModel.pageById(id) ?: return@launch
                    val degrees = viewModel.autoRotatePage(page)
                    val rotated = viewModel.loadBitmap(viewModel.pageFile(page), maxSide = 3000)
                    withContext(Dispatchers.Main) {
                        rotateStatus = if (degrees == 0) {
                            context.getString(R.string.rotate_already_upright)
                        } else {
                            context.getString(R.string.rotate_applied, degrees)
                        }
                        if (degrees != 0 && rotated != null) {
                            val old = original
                            original = rotated
                            if (old != null && old !== rotated && !old.isRecycled) old.recycle()
                            corners = withContext(Dispatchers.Default) {
                                DocumentProcessor.detectCorners(rotated)
                            } ?: arrayOf(
                                Point(0.0, 0.0),
                                Point(rotated.width.toDouble(), 0.0),
                                Point(rotated.width.toDouble(), rotated.height.toDouble()),
                                Point(0.0, rotated.height.toDouble())
                            )
                        }
                    }
                }
            }) { Text(stringResource(R.string.auto_rotate_button)) }
            }
        }
        if (rotateStatus.isNotEmpty()) Text(rotateStatus)
        // Ready presets (v1): filter + export DPI in one tap.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in ScanPreset.values()) {
                FilterChip(
                    selected = scanPreset == p,
                    onClick = {
                        scanPreset = p
                        preset = p.filter
                        docId?.let { viewModel.setScanPreset(it, p) }
                    },
                    label = { Text(stringResource(p.nameRes)) }
                )
            }
        }
        Text(stringResource(scanPreset.descRes))
        // Filter presets (own names) — live thumbnails (parity gap 9):
        // each card shows the current page with that filter applied,
        // rendered from the small copy above. Amber border = selected.
        if (thumbBase != null) {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (p in FilterPipeline.FilterPreset.values()) {
                    val thumb = thumbCache[p]
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .width(76.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(
                                width = if (preset == p) 2.dp else 1.dp,
                                color = if (preset == p) Color(0xFFE9A319) else Color.LightGray,
                                shape = RoundedCornerShape(8.dp)
                            )
                            .clickable { preset = p }
                            .padding(4.dp)
                    ) {
                        if (thumb != null && !thumb.isRecycled) {
                            androidx.compose.foundation.Image(
                                bitmap = thumb.asImageBitmap(),
                                contentDescription = stringResource(p.nameRes),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(width = 64.dp, height = 88.dp)
                            )
                        } else {
                            // Thumbnail still rendering — hold the card's
                            // size so the row doesn't jump when it lands.
                            Box(
                                modifier = Modifier
                                    .size(width = 64.dp, height = 88.dp)
                                    .background(Color.LightGray)
                            )
                        }
                        Text(
                            stringResource(p.nameRes),
                            textAlign = TextAlign.Center,
                            fontSize = 11.sp,
                            maxLines = 2
                        )
                    }
                }
            }
        }
        if (preset == FilterPipeline.FilterPreset.AUTO && autoReason != null) {
            Text("${stringResource(R.string.auto_reason_title)} $autoReason")
        }
        // Sliders for every stage.
        SliderRow(stringResource(R.string.slider_brightness), controls.brightness.toFloat(), -100f, 100f) {
            controls = controls.copy(brightness = it.roundToInt())
        }
        SliderRow(stringResource(R.string.slider_contrast), controls.contrast, 0.5f, 2.0f) {
            controls = controls.copy(contrast = it)
        }
        SliderRow(stringResource(R.string.slider_sharpness), controls.sharpnessAmount, 0.3f, 1.2f) {
            controls = controls.copy(sharpnessAmount = it)
        }
        SliderRow(stringResource(R.string.slider_shadow), controls.shadowStrength.toFloat(), 0f, 100f) {
            controls = controls.copy(shadowStrength = it.roundToInt())
        }
        SliderRow(stringResource(R.string.slider_white_balance), controls.whiteBalanceStrength.toFloat(), 0f, 100f) {
            controls = controls.copy(whiteBalanceStrength = it.roundToInt())
        }
        if (preset == FilterPipeline.FilterPreset.LIGHTEN) {
            SliderRow(stringResource(R.string.slider_lighten), controls.lightenStrength.toFloat(), 0f, 100f) {
                controls = controls.copy(lightenStrength = it.roundToInt())
            }
        }
        if (preset == FilterPipeline.FilterPreset.GRAYSCALE || preset == FilterPipeline.FilterPreset.VIVID) {
            SliderRow(stringResource(R.string.slider_clahe), controls.claheClip.toFloat(), 1f, 4f) {
                controls = controls.copy(claheClip = it.toDouble())
            }
        }
        if (preset == FilterPipeline.FilterPreset.INK) {
            SliderRow(
                stringResource(R.string.slider_ink_strength),
                (controls.inkC ?: 30).toFloat(), 10f, 60f
            ) { controls = controls.copy(inkC = it.roundToInt()) }
            Row {
                Checkbox(
                    checked = controls.preserveFaint,
                    onCheckedChange = { controls = controls.copy(preserveFaint = it) }
                )
                Text(stringResource(R.string.preserve_faint))
            }
            Row {
                Checkbox(
                    checked = controls.cleanBinary,
                    onCheckedChange = { controls = controls.copy(cleanBinary = it) }
                )
                Text(stringResource(R.string.clean_binary))
            }
        }
        if (saveError != null) {
            Text(saveError!!, color = Color.Red)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                if (isPdfMode) {
                    // PDF mode: write the edited bitmap (filtered, else
                    // warped, else the render — Done before the first
                    // refilter still saves something) to the per-page
                    // edit file, report it, and leave. No scan page is
                    // touched and no review* state is cleared (none was set).
                    scope.launch(Dispatchers.IO) {
                        val result = filtered ?: warpedBase ?: original ?: return@launch
                        val file = pdfViewModel.savePdfEditBitmap(pdfId!!, pdfPage, result)
                        withContext(Dispatchers.Main) {
                            if (file != null) {
                                // Backup channel for viewer-origin edits:
                                // the savedStateHandle result lands on the
                                // viewer entry when editing from the viewer;
                                // the detail screen drains this list on
                                // return, so no edit is ever lost.
                                pdfViewModel.postPdfEditResult(pdfId, pdfPage, file.absolutePath)
                                saveError = null
                                onPdfDone?.invoke(pdfId, pdfPage, file.absolutePath) ?: onDone()
                            } else {
                                saveError = context.getString(R.string.status_save_failed)
                            }
                        }
                    }
                    return@Button
                }
                scope.launch(Dispatchers.IO) {
                    val id = pageId.toLongOrNull() ?: return@launch
                    val page = viewModel.pageById(id) ?: return@launch
                    val displayedFiltered = filtered
                    val outBmp = displayedFiltered ?: run {
                        val src = original
                        val c = corners
                        if (src != null && c != null) {
                            val warped = runCatching { DocumentProcessor.warp(src, c) }.getOrNull() ?: src
                            val applied = runCatching { FilterPipeline.apply(warped, preset, controls) }.getOrNull()
                            if (warped !== src && warped !== applied) warped.recycle()
                            applied
                        } else null
                    }
                    val saved = outBmp != null && viewModel.saveProcessedBitmap(page, outBmp, preset.name)
                    if (displayedFiltered == null && outBmp != null && outBmp !== original && !outBmp.isRecycled) {
                        outBmp.recycle()
                    }
                    withContext(Dispatchers.Main) {
                        if (saved) {
                            // The saved file is now the warped + filtered
                            // image, so the hoisted corners / preset belong
                            // to the pre-save image — drop them only after
                            // the atomic file + Room update both succeed.
                            viewModel.reviewPageId = null
                            viewModel.reviewCorners = null
                            viewModel.reviewScanPreset = ScanPreset.DOCUMENT
                            viewModel.reviewPreset = ScanPreset.DOCUMENT.filter
                            viewModel.reviewControls = FilterPipeline.FilterControls()
                            saveError = null
                            onDone()
                        } else {
                            saveError = context.getString(R.string.status_save_failed)
                        }
                    }
                }
            }) { Text(stringResource(R.string.review_done)) }
            // PDF mode: "Close" (discards the edit) — there is nothing to retake.
            Button(onClick = onDone) {
                Text(
                    if (isPdfMode) stringResource(R.string.ocr_close)
                    else stringResource(R.string.retake)
                )
            }
        }
    }
}

@Composable
private fun SliderRow(
    label: String,
    value: Float,
    min: Float,
    max: Float,
    onChange: (Float) -> Unit
) {
    Column {
        Text("$label: ${"%.2f".format(value)}")
        Slider(value = value, onValueChange = onChange, valueRange = min..max)
    }
}
