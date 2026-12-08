package com.qirtas.scanner.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.R
import com.qirtas.scanner.scan.BarcodeDetector
import com.qirtas.scanner.scan.DocumentProcessor
import com.qirtas.scanner.scan.FilterPipeline
import com.qirtas.scanner.scan.ScanPreset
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

/**
 * Review screen: manual corner adjustment + the full filter pipeline.
 *
 * Corners: auto-detected by OpenCV (or the full frame when detection
 * fails), draggable; dragging re-warps the page. Filters: our own
 * presets (filters-deep-scan.md) with a slider for every stage —
 * brightness, contrast, sharpness, ink strength, shadow removal,
 * white balance — never a fixed hidden value. AUTO explains its choice.
 */
@Composable
fun ReviewScreen(
    pageId: String,
    onDone: () -> Unit,
    viewModel: ScannerViewModel = viewModel()
) {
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
    // Audit F7: the running refilter / rewarp jobs, so a new slider tick
    // or corner drag cancels the previous full-res run instead of
    // stacking concurrent pipelines.
    var refilterJob by remember { mutableStateOf<Job?>(null) }
    var rewarpJob by remember { mutableStateOf<Job?>(null) }
    // Audit F7: the AUTO explanation decision, computed once per warped
    // base image and cached keyed on that bitmap instance.
    var classificationBase by remember { mutableStateOf<Bitmap?>(null) }
    var cachedDecision by remember { mutableStateOf<FilterPipeline.AutoDecision?>(null) }
    val context = LocalContext.current

    LaunchedEffect(pageId) {
        val id = pageId.toLongOrNull() ?: return@LaunchedEffect
        val page = viewModel.pageById(id) ?: return@LaunchedEffect
        docId = page.docId
        val bmp = withContext(Dispatchers.IO) { viewModel.loadBitmap(viewModel.pageFile(page)) }
            ?: return@LaunchedEffect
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
            viewModel.reviewScanPreset = scanPreset
            viewModel.reviewPreset = preset
            viewModel.reviewControls = controls
        }
    }

    // P0-8: keep the ViewModel's copy in sync with every local edit
    // (corner drag, preset tap, slider tick) so the next recreation
    // restores it. Plain vars — no recomposition loop.
    LaunchedEffect(corners, scanPreset, preset, controls) {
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
        Text(stringResource(R.string.review_title))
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
                corners!!.forEachIndexed { index, point ->
                    val dx = (point.x / bmp.width * displaySize.width).toFloat()
                    val dy = (point.y / bmp.height * displaySize.height).toFloat()
                    Box(
                        modifier = Modifier
                            .offset { IntOffset((dx - 20).roundToInt(), (dy - 20).roundToInt()) }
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
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(code.text))
                                )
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                // One tap: the AUTO pipeline with the measured defaults —
                // shadow removal + white balance + ink strength together.
                preset = FilterPipeline.FilterPreset.AUTO
                controls = FilterPipeline.FilterControls()
            }) { Text(stringResource(R.string.enhance_button)) }
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val id = pageId.toLongOrNull() ?: return@launch
                    val page = viewModel.pageById(id) ?: return@launch
                    val degrees = viewModel.autoRotatePage(page)
                    val rotated = viewModel.loadBitmap(viewModel.pageFile(page))
                    withContext(Dispatchers.Main) {
                        rotateStatus = if (degrees == 0) {
                            context.getString(R.string.rotate_already_upright)
                        } else {
                            context.getString(R.string.rotate_applied, degrees)
                        }
                        if (degrees != 0 && rotated != null) {
                            original = rotated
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
        // Filter presets (own names).
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in FilterPipeline.FilterPreset.values()) {
                FilterChip(
                    selected = preset == p,
                    onClick = { preset = p },
                    label = { Text(stringResource(p.nameRes)) }
                )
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
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                scope.launch(Dispatchers.IO) {
                    val id = pageId.toLongOrNull() ?: return@launch
                    val page = viewModel.pageById(id) ?: return@launch
                    filtered?.let { viewModel.saveProcessedBitmap(page, it, preset.name) }
                    withContext(Dispatchers.Main) { onDone() }
                }
            }) { Text(stringResource(R.string.review_done)) }
            Button(onClick = onDone) { Text(stringResource(R.string.retake)) }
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
