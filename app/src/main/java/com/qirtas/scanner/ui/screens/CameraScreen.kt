package com.qirtas.scanner.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.CameraSettings
import com.qirtas.scanner.R
import com.qirtas.scanner.scan.DocumentProcessor
import com.qirtas.scanner.scan.FrameUtils
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.ScannerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.opencv.core.Point
import java.io.File
import java.util.concurrent.Executors

/**
 * Camera screen: CameraX preview + capture.
 * Live edge-detection overlay is added in milestone M2 (ImageAnalysis);
 * capture already saves the photo and opens Review for warp + crop.
 *
 * Import buttons beside the shutter (like CamScanner, user request
 * 2026-12-08): Import image → gallery picker → images→PDF flow;
 * Import files → file picker → import flow. Both land on the created
 * PDF's detail screen. Row order mirrors in RTL (start/end).
 */
@Composable
fun CameraScreen(
    onCaptured: (Long) -> Unit,
    onClose: () -> Unit,
    onPdfCreated: (Long) -> Unit = {},
    onReviewFirstPage: (Long) -> Unit = {},
    viewModel: ScannerViewModel = viewModel(),
    pdfViewModel: PdfViewModel = viewModel()
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    var hasPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> hasPermission = granted }

    LaunchedEffect(Unit) {
        if (!hasPermission) permissionLauncher.launch(Manifest.permission.CAMERA)
    }

    // F10: cap capture resolution at ~12MP (4032×3024). The sensor's
    // full resolution (50MP+ on modern phones) means a ~200MB bitmap
    // at every later step (crop, filter, OCR, export) — nothing in the
    // pipeline needs more than 12MP for an A4 page, and 12MP is also
    // the study's stress-test image size. setTargetResolution is a
    // hint CameraX negotiates with the device; the pipeline additionally
    // bounds every decode with inSampleSize (loadBitmap maxSide).
    val imageCapture = remember {
        ImageCapture.Builder()
            .setTargetResolution(Size(4032, 3024))
            .build()
    }

    var status by remember { mutableStateOf("") }

    // Auto-capture (v1, optional, OFF by default): when enabled, an
    // ImageAnalysis stream watches for a full document quad that is
    // large enough and stable across frames, then captures once.
    val autoCaptureEnabled = CameraSettings.isAutoCapture(context)
    var autoCaptured by remember { mutableStateOf(false) }
    var stableFrames by remember { mutableStateOf(0) }
    var lastCorners by remember { mutableStateOf<Array<Point>?>(null) }
    var lastAnalyzedAt by remember { mutableStateOf(0L) }

    fun takePhoto() {
        val photoFile = File(context.cacheDir, "capture_${System.currentTimeMillis()}.jpg")
        val output = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        imageCapture.takePicture(
            output,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    scope.launch {
                        val pageId = withContext(Dispatchers.IO) {
                            viewModel.addCapturedPhoto(photoFile)
                        }
                        onCaptured(pageId)
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    // Keep the camera open; the user can retry.
                    android.util.Log.e("CameraScreen", "capture failed", exception)
                }
            }
        )
    }

    fun quadArea(corners: Array<Point>): Double {
        // Shoelace on the ordered quad (TL/TR/BR/BL).
        var sum = 0.0
        for (i in corners.indices) {
            val a = corners[i]
            val b = corners[(i + 1) % corners.size]
            sum += a.x * b.y - b.x * a.y
        }
        return kotlin.math.abs(sum) / 2.0
    }

    val analysisExecutor = remember { Executors.newSingleThreadExecutor() }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build().also { useCase ->
                useCase.setAnalyzer(analysisExecutor) { proxy ->
                    try {
                        if (autoCaptureEnabled && !autoCaptured) {
                            val now = System.currentTimeMillis()
                            if (now - lastAnalyzedAt >= 300) {
                                lastAnalyzedAt = now
                                val bmp = FrameUtils.imageProxyToBitmap(proxy)
                                val corners = bmp?.let { DocumentProcessor.detectCorners(it) }
                                if (corners != null && bmp != null &&
                                    quadArea(corners) / (bmp.width * bmp.height) > 0.25
                                ) {
                                    val prev = lastCorners
                                    val stable = prev != null && corners.zip(prev).all { (a, b) ->
                                        kotlin.math.hypot(a.x - b.x, a.y - b.y) < 20.0
                                    }
                                    stableFrames = if (stable) stableFrames + 1 else 0
                                    if (stableFrames >= 4) {
                                        autoCaptured = true
                                        takePhoto()
                                    }
                                } else {
                                    stableFrames = 0
                                }
                                lastCorners = corners
                                bmp?.recycle()
                            }
                        }
                    } finally {
                        proxy.close()
                    }
                }
            }
    }
    val imagesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        // Same as the Tools tile: imported images go through Review
        // (crop + filters) before OCR and PDF export.
        scope.launch {
            val ids = viewModel.importImageUris(uris)
            if (ids.isEmpty()) {
                status = context.getString(R.string.status_import_failed)
                return@launch
            }
            viewModel.queueReviews(ids)
            onReviewFirstPage(viewModel.popNextReview() ?: return@launch)
        }
    }
    val filesPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        scope.launch {
            val first = uris.firstNotNullOfOrNull { pdfViewModel.importSinglePdf(it) }
            if (first != null) onPdfCreated(first.id)
            else status = context.getString(R.string.status_import_failed)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (hasPermission) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).also { previewView ->
                        val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
                        cameraProviderFuture.addListener({
                            val cameraProvider = cameraProviderFuture.get()
                            val preview = Preview.Builder().build().also {
                                it.setSurfaceProvider(previewView.surfaceProvider)
                            }
                            cameraProvider.unbindAll()
                            cameraProvider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                imageCapture,
                                analysis
                            )
                        }, ContextCompat.getMainExecutor(ctx))
                    }
                },
                modifier = Modifier.fillMaxSize()
            )
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(16.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = null, tint = Color.White)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (status.isNotEmpty()) {
                    Text(
                        text = status,
                        color = Color.White,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                if (autoCaptureEnabled && !autoCaptured) {
                    Text(
                        text = stringResource(R.string.camera_auto_on),
                        color = Color(0xFFE9A319),
                        style = MaterialTheme.typography.labelLarge
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = { imagesPicker.launch("image/*") },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.Image,
                                contentDescription = stringResource(R.string.import_image_button),
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.import_image_button),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    Button(
                        onClick = { takePhoto() },
                        shape = CircleShape,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Text(stringResource(R.string.capture_button))
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = { filesPicker.launch("application/pdf") },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                Icons.Filled.Folder,
                                contentDescription = stringResource(R.string.import_files_button),
                                tint = Color.White,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Text(
                            text = stringResource(R.string.import_files_button),
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        } else {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.camera_permission_needed))
            }
        }
    }
}
