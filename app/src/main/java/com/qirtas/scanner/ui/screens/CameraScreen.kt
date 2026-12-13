package com.qirtas.scanner.ui.screens

import android.Manifest
import android.graphics.Bitmap
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.SystemClock
import android.util.Size
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.viewmodel.compose.viewModel
import com.qirtas.scanner.CameraSettings
import com.qirtas.scanner.R
import com.qirtas.scanner.scan.AutoCaptureStability
import com.qirtas.scanner.scan.DocumentProcessor
import com.qirtas.scanner.scan.FrameUtils
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.ScannerViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Camera screen: CameraX preview + capture.
 * ImageAnalysis is implemented (edge detection + auto-capture); the
 * overlay that draws the detected corners is not built yet. Capture
 * saves the photo and opens Review for warp + crop.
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
    // Rationale popup state: the in-app dialog shows before any system
    // prompt; a permanent denial switches it to the Settings variant.
    var showPermissionDialog by remember { mutableStateOf(false) }
    var permissionPermanentlyDenied by remember { mutableStateOf(false) }
    fun onCameraPermissionResult(granted: Boolean) {
        com.qirtas.scanner.diagnostics.Crumbs.mark("camera.permission=$granted")
        hasPermission = granted
        if (!granted) {
            // Denied: if the system will still show its dialog, offer a
            // retry; if not (permanent denial), switch the popup to the
            // Settings variant so the user is never stuck on a dead screen.
            val activity = context as? Activity
            val showRationale = activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(
                    it, Manifest.permission.CAMERA
                )
            } ?: true
            permissionPermanentlyDenied = !showRationale
            showPermissionDialog = true
        }
    }

    // No auto system prompt: first show the in-app rationale popup; the
    // system dialog only opens from the user's tap on "Allow camera".
    LaunchedEffect(hasPermission) {
        if (!hasPermission) showPermissionDialog = true
    }
    // Re-check on resume: the user may have granted the permission in
    // Settings (via the popup's Settings button) and come back.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasPermission = ContextCompat.checkSelfPermission(
                    context, Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // F10: prefer a moderate capture resolution (~12MP target). The sensor's full resolution
    // (50MP+ on modern phones) means a ~200MB bitmap at every later step
    // (crop, filter, OCR, export) — nothing in the pipeline needs more
    // than 12MP for an A4 page. A fixed setTargetResolution(4032×3024)
    // can fail bindToLifecycle on devices that don't offer that size, so
    // use a 4:3 aspect ratio and let the device pick a supported
    // resolution; the pipeline additionally bounds every decode with
    // inSampleSize (loadBitmap maxSide).
    val imageCapture = remember {
        ImageCapture.Builder()
            .setTargetAspectRatio(AspectRatio.RATIO_4_3)
            .build()
    }

    var status by remember { mutableStateOf("") }
    // CameraX init/bind failed (see the AndroidView factory below).
    // Holds the exception detail (class + message), not just a flag.
    var cameraError by remember { mutableStateOf<String?>(null) }

    // Shared picker guard (SafeLaunch.kt): shows a message instead of
    // killing the app when a system picker is missing/broken.
    val safeLaunch = { l: () -> Unit -> context.safeLaunch(l) { status = it } }

    // Auto-capture is optional and disabled by default. Keep its cross-thread
    // trigger atomic; Compose state is only read/written on the main thread.
    val autoCaptureEnabled = CameraSettings.isAutoCapture(context)
    var autoCaptured by remember { mutableStateOf(false) }
    val autoCaptureTriggered = remember(autoCaptureEnabled) { AtomicBoolean(false) }

    fun takePhoto() {
        status = ""
        val photoFile = File(context.cacheDir, "capture_${System.nanoTime()}.jpg")
        val output = ImageCapture.OutputFileOptions.Builder(photoFile).build()
        imageCapture.takePicture(
            output,
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    scope.launch {
                        val pageId = try {
                            withContext(Dispatchers.IO) {
                                try {
                                    viewModel.addCapturedPhoto(photoFile)
                                } finally {
                                    photoFile.delete()
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: OutOfMemoryError) {
                            com.qirtas.scanner.diagnostics.Crumbs.mark("camera.capture.persist.oom")
                            null
                        } catch (e: Exception) {
                            android.util.Log.e("CameraScreen", "capture persistence failed", e)
                            null
                        } finally {
                            photoFile.delete()
                        }
                        if (pageId != null) {
                            onCaptured(pageId)
                        } else {
                            autoCaptureTriggered.set(false)
                            autoCaptured = false
                            status = context.getString(R.string.status_save_failed)
                        }
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    photoFile.delete()
                    android.util.Log.e("CameraScreen", "capture failed", exception)
                    autoCaptureTriggered.set(false)
                    autoCaptured = false
                    status = context.getString(R.string.status_save_failed)
                }
            }
        )
    }

    // Do not allocate an analyzer thread or use case when auto-capture is off.
    // A 640x480 analysis target caps frame conversion/edge-detection cost on
    // high-resolution sensors; KEEP_ONLY_LATEST prevents a stale frame queue.
    val analysisExecutor = remember(autoCaptureEnabled) {
        if (autoCaptureEnabled) Executors.newSingleThreadExecutor() else null
    }
    val analysis = remember(autoCaptureEnabled) {
        if (!autoCaptureEnabled) {
            null
        } else {
            val stability = AutoCaptureStability()
            var lastAnalyzedAt = 0L
            ImageAnalysis.Builder()
                .setTargetResolution(Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { useCase ->
                    useCase.setAnalyzer(checkNotNull(analysisExecutor)) { proxy ->
                        var frame: Bitmap? = null
                        try {
                            val now = SystemClock.elapsedRealtime()
                            if (!autoCaptureTriggered.get() && now - lastAnalyzedAt >= 300L) {
                                lastAnalyzedAt = now
                                frame = FrameUtils.imageProxyToBitmap(proxy)
                                val corners = frame?.let { DocumentProcessor.detectCorners(it) }
                                val shouldCapture = stability.observe(
                                    corners?.map { it.x to it.y },
                                    frame?.width ?: 0,
                                    frame?.height ?: 0
                                )
                                if (shouldCapture) {
                                    ContextCompat.getMainExecutor(context).execute {
                                        if (autoCaptureTriggered.compareAndSet(false, true)) {
                                            autoCaptured = true
                                            takePhoto()
                                        }
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            stability.reset()
                            android.util.Log.w("CameraScreen", "Auto-capture frame analysis failed", e)
                        } finally {
                            frame?.recycle()
                            proxy.close()
                        }
                    }
                }
        }
    }
    fun onImagesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        // Same as the Tools tile: imported images go through Review
        // (crop + filters) before OCR and PDF export.
        scope.launch {
            val first = viewModel.importImagesForReview(uris)
            if (first == null) status = context.getString(R.string.status_import_failed)
            else onReviewFirstPage(first)
        }
    }
    fun onFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val first = uris.firstNotNullOfOrNull { pdfViewModel.importSinglePdf(it) }
            if (first != null) onPdfCreated(first.id)
            else status = context.getString(R.string.status_import_failed)
        }
    }

    // Created once per screen entry and shared by the factory + onRelease:
    // onRelease unbinds it the moment the screen leaves.
    val cameraProviderFuture = remember { ProcessCameraProvider.getInstance(context) }

    Box(modifier = Modifier.fillMaxSize()) {
        if (hasPermission) {
            if (cameraError != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.camera_unavailable),
                            color = Color.White,
                            style = MaterialTheme.typography.bodyLarge
                        )
                        Text(
                            text = cameraError ?: "",
                            color = Color.White.copy(alpha = 0.7f),
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = onClose) { Text(stringResource(R.string.ocr_close)) }
                    }
                }
            } else {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).also { previewView ->
                        cameraProviderFuture.addListener({
                            try {
                                val cameraProvider = cameraProviderFuture.get()
                                if (!cameraProvider.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) {
                                    com.qirtas.scanner.diagnostics.Crumbs.mark("camera.NO_BACK_CAMERA")
                                    cameraError = "No back camera"
                                    return@addListener
                                }
                                val preview = Preview.Builder().build().also {
                                    it.setSurfaceProvider(previewView.surfaceProvider)
                                }
                                cameraProvider.unbindAll()
                                com.qirtas.scanner.diagnostics.Crumbs.mark("camera.bind.start")
                                val analysisUseCase = analysis
                                if (analysisUseCase != null) {
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        imageCapture,
                                        analysisUseCase
                                    )
                                } else {
                                    cameraProvider.bindToLifecycle(
                                        lifecycleOwner,
                                        CameraSelector.DEFAULT_BACK_CAMERA,
                                        preview,
                                        imageCapture
                                    )
                                }
                                com.qirtas.scanner.diagnostics.Crumbs.mark("camera.bind.ok")
                            } catch (t: Exception) {
                                // CameraX init/bind failed on this device
                                // (no camera, vendor quirk, camera in use):
                                // show an error, never kill the app. VM-fatal
                                // Errors are deliberately not swallowed here.
                                android.util.Log.e("CameraScreen", "Camera init failed", t)
                                val detail = "${t::class.java.simpleName}: ${t.message}"
                                com.qirtas.scanner.diagnostics.Crumbs.mark("camera.bind.THROW $detail")
                                cameraError = detail
                            }
                        }, ContextCompat.getMainExecutor(ctx))
                    }
                },
                onRelease = {
                    // Release the camera NOW: without this the use cases
                    // stay bound to the Activity after the screen pops,
                    // and tearing the preview surface down with a live
                    // camera stalls the back transition for seconds.
                    cameraProviderFuture.addListener({
                        try {
                            cameraProviderFuture.get().unbindAll()
                        } catch (_: Exception) {
                        }
                    }, ContextCompat.getMainExecutor(context))
                    analysisExecutor?.shutdownNow()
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
                            onClick = {
                                safeLaunch {
                                    PickerBypass.launch(
                                        context as Activity,
                                        Intent(Intent.ACTION_GET_CONTENT).apply {
                                            type = "image/*"
                                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                                        },
                                        PickerCodes.CAMERA_IMAGES
                                    ) { resultCode, data ->
                                        if (resultCode == Activity.RESULT_OK) onImagesPicked(data.pickUris())
                                    }
                                }
                            },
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
                    // Shutter: a real camera button — icon only, no text.
                    // The old "التقاط" label wrapped to two lines inside
                    // the 72dp circle; an icon can never wrap.
                    Button(
                        onClick = { takePhoto() },
                        shape = CircleShape,
                        modifier = Modifier.size(76.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(
                            Icons.Filled.PhotoCamera,
                            contentDescription = stringResource(R.string.capture_button),
                            tint = Color.White,
                            modifier = Modifier.size(36.dp)
                        )
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        IconButton(
                            onClick = {
                                safeLaunch {
                                    PickerBypass.launch(
                                        context as Activity,
                                        Intent(Intent.ACTION_GET_CONTENT).apply {
                                            type = "application/pdf"
                                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                                        },
                                        PickerCodes.CAMERA_FILES
                                    ) { resultCode, data ->
                                        if (resultCode == Activity.RESULT_OK) onFilesPicked(data.pickUris())
                                    }
                                }
                            },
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
            }
        } else {
            // No permission yet: explain first in a native popup, then ask.
            // The system dialog opens only from the user's tap, and a
            // permanent denial offers Settings instead of a dead screen.
            if (showPermissionDialog) {
                AlertDialog(
                    onDismissRequest = { onClose() },
                    title = {
                        Text(
                            stringResource(
                                if (permissionPermanentlyDenied) R.string.camera_permission_denied_title
                                else R.string.camera_permission_title
                            )
                        )
                    },
                    text = {
                        Text(
                            stringResource(
                                if (permissionPermanentlyDenied) R.string.camera_permission_denied
                                else R.string.camera_permission_needed
                            )
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            showPermissionDialog = false
                            if (permissionPermanentlyDenied) {
                                safeLaunch {
                                    context.startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", context.packageName, null)
                                        )
                                    )
                                }
                            } else {
                                com.qirtas.scanner.diagnostics.Crumbs.mark("camera.permission.request")
                                safeLaunch {
                                    PickerBypass.requestPermission(
                                        context as Activity,
                                        Manifest.permission.CAMERA,
                                        PickerCodes.CAMERA_PERMISSION
                                    ) { granted -> onCameraPermissionResult(granted) }
                                }
                            }
                        }) {
                            Text(
                                stringResource(
                                    if (permissionPermanentlyDenied) R.string.camera_permission_settings
                                    else R.string.camera_permission_grant
                                )
                            )
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = onClose) { Text(stringResource(R.string.ocr_close)) }
                    }
                )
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
}
