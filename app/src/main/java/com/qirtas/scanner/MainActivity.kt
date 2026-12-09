package com.qirtas.scanner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FabPosition
import androidx.compose.material3.Icon
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.qirtas.scanner.SignatureStampManager
import com.qirtas.scanner.diagnostics.DiagnosticFiles
import com.qirtas.scanner.pdf.PdfAnnotations
import com.qirtas.scanner.ui.PdfViewModel
import com.qirtas.scanner.ui.ScannerViewModel
import com.qirtas.scanner.ui.screens.CameraScreen
import com.qirtas.scanner.ui.screens.DocumentPreviewScreen
import com.qirtas.scanner.ui.screens.DocumentScreen
import com.qirtas.scanner.ui.screens.ExpensesScreen
import com.qirtas.scanner.ui.screens.FilesScreen
import com.qirtas.scanner.ui.screens.HomeScreen
import com.qirtas.scanner.ui.screens.LockScreen
import com.qirtas.scanner.ui.screens.LongOperationDialog
import com.qirtas.scanner.ui.screens.PdfDetailScreen
import com.qirtas.scanner.ui.screens.PdfHomeScreen
import com.qirtas.scanner.ui.screens.PageViewerScreen
import com.qirtas.scanner.ui.screens.PickerBypass
import com.qirtas.scanner.ui.screens.ReviewScreen
import com.qirtas.scanner.ui.screens.SettingsScreen
import com.qirtas.scanner.ui.screens.SignatureLibraryDialog
import com.qirtas.scanner.ui.screens.TrashScreen
import com.qirtas.scanner.ui.theme.QirtasTheme
import com.qirtas.scanner.update.UpdateAvailableDialog
import com.qirtas.scanner.update.UpdateChecker
import com.qirtas.scanner.update.UpdatePrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object Routes {
    // v1 tabs (bottom navigation).
    const val TOOLS = "tools"
    const val FILES = "files"
    const val SCANS = "scans"
    const val SETTINGS = "settings"
    // Detail + Phase 2 scanner flow (no bottom bar).
    const val PDF_DETAIL = "pdf/{pdfId}"
    const val PREVIEW = "preview/{pdfId}"
    const val VIEWER = "viewer/{pdfId}/{page}"
    const val CAMERA = "camera"
    const val REVIEW = "review/{pageId}"
    const val REVIEW_EDIT = "review-edit/{pageId}"
    const val PDF_REVIEW = "pdf-review/{pdfId}/{page}"
    const val DOCUMENT = "document/{docId}"
    const val EXPENSES = "expenses"
    const val TRASH = "trash"
}

class MainActivity : FragmentActivity() {

    /** URIs shared into the app (ACTION_SEND / SEND_MULTIPLE); consumed once in composition. */
    private val pendingShare = kotlinx.coroutines.flow.MutableStateFlow<List<Uri>?>(null)

    /** Single URI opened with the app (ACTION_VIEW from a file manager / browser); consumed once in composition. */
    private val pendingView = kotlinx.coroutines.flow.MutableStateFlow<Uri?>(null)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        applyOverrideConfiguration(LanguageManager.overrideConfig(newBase))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingShare.value = extractSharedUris(intent)
        pendingView.value = extractViewUri(intent)
    }

    /**
     * Picker bypass (v0.1.0-mvp-6): forwards results to PickerBypass —
     * see that file for why the Activity Result API is not used.
     */
    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        PickerBypass.onActivityResult(requestCode, resultCode, data)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        PickerBypass.onRequestPermissionsResult(requestCode, grantResults)
    }

    /**
     * Open-with-Qirtas (v1): the URI from an ACTION_VIEW intent
     * (tapping a PDF/image in a file manager), or null for anything
     * else (normal launch, shortcut, share).
     */
    private fun extractViewUri(intent: Intent): Uri? =
        if (intent.action == Intent.ACTION_VIEW) intent.data else null

    /**
     * Share-to-Qirtas (v1): pulls the shared stream URI(s) out of a
     * SEND / SEND_MULTIPLE intent. Returns an empty list for anything
     * else (normal launch, shortcut).
     */
    private fun extractSharedUris(intent: Intent): List<Uri> {
        return when (intent.action) {
            Intent.ACTION_SEND -> {
                @Suppress("DEPRECATION")
                val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
                listOfNotNull(uri)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
            }
            else -> emptyList()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Splash (core-splashscreen): install before super.onCreate() so
        // the ink + Q mark show during cold start instead of a white flash.
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Draw behind the status/navigation bars so the top is paper, not a
        // black band (the Scaffold still insets content below the bars).
        enableEdgeToEdge()
        pendingShare.value = extractSharedUris(intent).takeIf { it.isNotEmpty() }
        pendingView.value = extractViewUri(intent)
        ThemeManager.init(applicationContext)
        // Home-screen scan shortcut (v1): the launcher shortcut passes
        // qirtas_action=scan so the camera opens directly.
        val startDestination =
            if (intent?.getStringExtra("qirtas_action") == "scan") Routes.CAMERA
            else Routes.TOOLS
        setContent {
            val isDark by ThemeManager.isDark.collectAsState()
            val layoutDir = if (LanguageManager.currentTag(this) == LanguageManager.ARABIC) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
            QirtasTheme(darkTheme = isDark) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // App lock (v1): gate on cold start only; unlocking
                    // once keeps the session open (see AppLockManager).
                    // P0-8: rememberSaveable — plain remember{} re-locks
                    // the app on rotation (unlocked resets to false).
                    var unlocked by rememberSaveable {
                        mutableStateOf(
                            !AppLockManager.isLockEnabled(applicationContext)
                        )
                    }
                    if (!unlocked) {
                        LockScreen(onUnlocked = { unlocked = true })
                        return@Surface
                    }
                    // Crash report (v0.1.0-mvp-4): if the last run crashed,
                    // QirtasApp wrote crash.txt — offer it for sharing so
                    // the exact stack trace reaches the developer. A silent
                    // death (no crash.txt) is covered by exit_reason.txt,
                    // Android's own exit reason, recorded at startup, and
                    // by crumbs.log (pid-stamped breadcrumb trail) showing
                    // whether the process died and where it stopped.
                    var crashReport by rememberSaveable { mutableStateOf<String?>(null) }
                    LaunchedEffect(Unit) {
                        crashReport = DiagnosticFiles.readCombined(applicationContext)
                    }
                    if (crashReport != null) {
                        CrashReportDialog(
                            report = crashReport!!,
                            onShare = {
                                val share = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_SUBJECT, "Qirtas crash report")
                                    putExtra(Intent.EXTRA_TEXT, crashReport)
                                }
                                startActivity(Intent.createChooser(share, null))
                            },
                            onDelete = {
                                DiagnosticFiles.deleteAll(applicationContext)
                                crashReport = null
                            }
                        )
                    }
                    val navController = rememberNavController()
                    // Shared with the Review flow: the import pickers queue
                    // pages here; each Review Done pops the next one.
                    val scannerViewModel: ScannerViewModel = viewModel()
                    val pdfViewModel: PdfViewModel = viewModel()
                    // Share-to-Qirtas: consume shared URIs once — PDFs go
                    // to the library, images go through Review (crop +
                    // filters) exactly like a gallery import.
                    val shareUris by pendingShare.collectAsState()
                    LaunchedEffect(shareUris) {
                        val uris = shareUris ?: return@LaunchedEffect
                        pendingShare.value = null
                        if (uris.isEmpty()) return@LaunchedEffect
                        val (images, pdfs) = uris.partition { uri ->
                            (contentResolver.getType(uri) ?: intent?.type ?: "")
                                .startsWith("image/")
                        }
                        if (pdfs.isNotEmpty()) {
                            pdfViewModel.importPdfs(pdfs)
                            navController.navigate(Routes.FILES) {
                                launchSingleTop = true
                            }
                        }
                        if (images.isNotEmpty()) {
                            val ids = scannerViewModel.importImageUris(images)
                            val first = ids.firstOrNull()
                            if (first != null) {
                                navController.navigate("review/$first")
                            } else {
                                navController.navigate(Routes.SCANS) {
                                    popUpTo(Routes.TOOLS)
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                    // Open-with-Qirtas (v1): consume a VIEW URI once.
                    // The original file is never touched — importSinglePdf
                    // / importImageUris copy it into the app library first
                    // (a corrupt or unreadable file just lands the user in
                    // the library instead of a dead end). A PDF opens in
                    // its document view; an image opens in Review, exactly
                    // like a gallery import.
                    val viewUri by pendingView.collectAsState()
                    LaunchedEffect(viewUri) {
                        val uri = viewUri ?: return@LaunchedEffect
                        pendingView.value = null
                        val type = contentResolver.getType(uri) ?: intent?.type ?: ""
                        if (type.startsWith("image/")) {
                            val ids = scannerViewModel.importImageUris(listOf(uri))
                            val first = ids.firstOrNull()
                            if (first != null) {
                                navController.navigate("review/$first")
                            } else {
                                navController.navigate(Routes.SCANS) {
                                    popUpTo(Routes.TOOLS)
                                    launchSingleTop = true
                                }
                            }
                        } else {
                            val record = pdfViewModel.importSinglePdf(uri)
                            if (record != null) {
                                navController.navigate("pdf/${record.id}") {
                                    launchSingleTop = true
                                }
                            } else {
                                navController.navigate(Routes.FILES) {
                                    launchSingleTop = true
                                }
                            }
                        }
                    }
                    val backStackEntry by navController.currentBackStackEntryAsState()
                    val currentRoute = backStackEntry?.destination?.route
                    // Update auto-check (v1, OFF by default): one check per
                    // cold start, only when the user enabled it in
                    // Settings. No background work, no push, no data
                    // leaves the device — just the public Releases list.
                    var updateInfo by remember {
                        mutableStateOf<UpdateChecker.UpdateInfo?>(null)
                    }
                    LaunchedEffect(Unit) {
                        if (!UpdatePrefs.isAutoCheckEnabled(applicationContext)) return@LaunchedEffect
                        val result = withContext(Dispatchers.IO) {
                            UpdateChecker.check(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                        }
                        if (result is UpdateChecker.Result.Available) {
                            updateInfo = result.info
                        }
                    }
                    if (updateInfo != null) {
                        UpdateAvailableDialog(
                            info = updateInfo!!,
                            onDismiss = { updateInfo = null }
                        )
                    }
                    // Long operations (study rec 8 / audit F8): one
                    // progress + cancel dialog for both ViewModels.
                    // The dialog cancels the owning ViewModel.
                    val pdfOperation by pdfViewModel.operation.collectAsState()
                    val scanOperation by scannerViewModel.operation.collectAsState()
                    val activeOperation = pdfOperation ?: scanOperation
                    if (activeOperation != null) {
                        LongOperationDialog(
                            operation = activeOperation,
                            onCancel = {
                                when (activeOperation.source) {
                                    com.qirtas.scanner.pdf.LongOperation.Source.PDF ->
                                        pdfViewModel.cancelOperation()
                                    com.qirtas.scanner.pdf.LongOperation.Source.SCAN ->
                                        scannerViewModel.cancelOperation()
                                }
                            }
                        )
                    }
                    val showBottomBar = currentRoute in
                        setOf(Routes.TOOLS, Routes.FILES, Routes.SCANS, Routes.SETTINGS)
                    Scaffold(
                        floatingActionButton = {
                            if (currentRoute == Routes.TOOLS) {
                                LargeFloatingActionButton(
                                    onClick = { navController.navigate(Routes.CAMERA) },
                                    containerColor = MaterialTheme.colorScheme.primary,
                                    contentColor = MaterialTheme.colorScheme.onPrimary
                                ) {
                                    Icon(
                                        Icons.Filled.PhotoCamera,
                                        contentDescription = stringResource(R.string.tool_scan)
                                    )
                                }
                            }
                        },
                        floatingActionButtonPosition = FabPosition.End,
                        bottomBar = {
                            if (showBottomBar) {
                                NavigationBar {
                                    bottomTab(
                                        navController = navController,
                                        currentRoute = currentRoute,
                                        route = Routes.TOOLS,
                                        icon = { Icon(Icons.Filled.GridView, contentDescription = null) },
                                        label = stringResource(R.string.nav_tools)
                                    )
                                    bottomTab(
                                        navController = navController,
                                        currentRoute = currentRoute,
                                        route = Routes.FILES,
                                        icon = { Icon(Icons.Filled.Folder, contentDescription = null) },
                                        label = stringResource(R.string.nav_files)
                                    )
                                    bottomTab(
                                        navController = navController,
                                        currentRoute = currentRoute,
                                        route = Routes.SCANS,
                                        icon = { Icon(Icons.Filled.DocumentScanner, contentDescription = null) },
                                        label = stringResource(R.string.nav_scans)
                                    )
                                    bottomTab(
                                        navController = navController,
                                        currentRoute = currentRoute,
                                        route = Routes.SETTINGS,
                                        icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                                        label = stringResource(R.string.nav_settings)
                                    )
                                }
                            }
                        }
                    ) { padding ->
                        // Fast 250ms fades on every transition (the default
                        // is 700ms fade + scale, which feels sluggish on
                        // every tab switch and push). Tabs already keep
                        // state (popUpTo + saveState/restoreState), so a
                        // switch is instant apart from this fade.
                        NavHost(
                            navController = navController,
                            startDestination = startDestination,
                            modifier = Modifier.padding(padding),
                            enterTransition = { fadeIn(animationSpec = tween(250)) },
                            exitTransition = { fadeOut(animationSpec = tween(250)) },
                            popEnterTransition = { fadeIn(animationSpec = tween(250)) },
                            popExitTransition = { fadeOut(animationSpec = tween(250)) }
                        ) {
                            composable(Routes.TOOLS) {
                                PdfHomeScreen(
                                    onPdfClick = { pdfId ->
                                        navController.navigate("preview/$pdfId")
                                    },
                                    onScanClick = { navController.navigate(Routes.CAMERA) },
                                    onViewAllFiles = { navController.navigate(Routes.FILES) },
                                    onReviewFirstPage = { pageId ->
                                        navController.navigate("review/$pageId")
                                    },
                                    onOpenPdfDetail = { pdfId ->
                                        navController.navigate("pdf/$pdfId")
                                    },
                                    pdfViewModel = pdfViewModel,
                                    scannerViewModel = scannerViewModel
                                )
                            }
                            composable(Routes.FILES) {
                                FilesScreen(
                                    onPdfClick = { pdfId ->
                                        navController.navigate("preview/$pdfId")
                                    },
                                    onTrashClick = { navController.navigate(Routes.TRASH) },
                                    viewModel = pdfViewModel
                                )
                            }
                            composable(Routes.SCANS) {
                                HomeScreen(
                                    onScanClick = { navController.navigate(Routes.CAMERA) },
                                    onDocumentClick = { docId ->
                                        navController.navigate("document/$docId")
                                    },
                                    onExpensesClick = { navController.navigate(Routes.EXPENSES) },
                                    viewModel = scannerViewModel
                                )
                            }
                            composable(Routes.SETTINGS) {
                                SettingsScreen(
                                    scannerViewModel = scannerViewModel,
                                    pdfViewModel = pdfViewModel
                                )
                            }
                            composable(Routes.PDF_DETAIL) { backStackEntry ->
                                val pdfId = backStackEntry.arguments?.getString("pdfId") ?: ""
                                PdfDetailScreen(
                                    pdfId = pdfId,
                                    viewModel = pdfViewModel,
                                    onPageClick = { currentPdfId, page, order, rotations, deleted, edited ->
                                        // Working state lives in PdfDetailScreen only;
                                        // hand it to the viewer via savedStateHandle.
                                        navController.currentBackStackEntry?.savedStateHandle?.apply {
                                            set("viewer_order", ArrayList(order))
                                            set("viewer_rotations", ArrayList(rotations.entries.flatMap { listOf(it.key, it.value) }))
                                            set("viewer_deleted", ArrayList(deleted))
                                            set("viewer_edited", ArrayList(edited.entries.map { "${it.key}\u0001${it.value}" }))
                                        }
                                        navController.navigate("viewer/$currentPdfId/$page")
                                    },
                                    onEditPdfPage = { id, page -> navController.navigate("pdf-review/$id/$page") },
                                    editResultHandle = backStackEntry.savedStateHandle
                                )
                            }
                            composable(Routes.PREVIEW) { backStackEntry ->
                                val pdfId = backStackEntry.arguments?.getString("pdfId") ?: ""
                                val context = LocalContext.current
                                val scope = rememberCoroutineScope()
                                var showSignatureDialog by remember { mutableStateOf(false) }
                                DocumentPreviewScreen(
                                    pdfId = pdfId,
                                    viewModel = pdfViewModel,
                                    onBack = { navController.popBackStack() },
                                    onEdit = { id -> navController.navigate("pdf/$id") },
                                    onOpenPage = { id, page ->
                                        navController.navigate("viewer/$id/$page")
                                    },
                                    onShare = { id ->
                                        val record = pdfViewModel.pdfs.value.firstOrNull { it.id.toString() == id }
                                        if (record != null) {
                                            try {
                                                val uri = FileProvider.getUriForFile(
                                                    context,
                                                    "${context.packageName}.fileprovider",
                                                    pdfViewModel.pdfFile(record)
                                                )
                                                val intent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "application/pdf"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(
                                                    Intent.createChooser(intent, context.getString(R.string.share))
                                                )
                                            } catch (e: Exception) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    R.string.status_share_failed,
                                                    android.widget.Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    },
                                    onSign = { showSignatureDialog = true },
                                    onRename = { id, name ->
                                        val record = pdfViewModel.pdfs.value.firstOrNull { it.id.toString() == id }
                                        if (record != null) {
                                            scope.launch { pdfViewModel.renamePdf(record, name) }
                                        }
                                    }
                                )
                                if (showSignatureDialog) {
                                    SignatureLibraryDialog(
                                        onApply = { signature ->
                                            showSignatureDialog = false
                                            scope.launch {
                                                val record = pdfViewModel.pdfs.value.firstOrNull { it.id.toString() == pdfId }
                                                    ?: return@launch
                                                pdfViewModel.stampSavedSignature(
                                                    record,
                                                    signature,
                                                    PdfAnnotations.AnnotPosition.BOTTOM_RIGHT,
                                                    SignatureStampManager.getWidthPt(context)
                                                )
                                            }
                                        },
                                        onDismiss = { showSignatureDialog = false }
                                    )
                                }
                            }
                            composable(Routes.VIEWER) { backStackEntry ->
                                val saved = navController.previousBackStackEntry?.savedStateHandle
                                val order = saved?.get<List<Int>>("viewer_order") ?: emptyList()
                                val rotFlat = saved?.get<List<Int>>("viewer_rotations") ?: emptyList()
                                val rotations = rotFlat.chunked(2).associate { (k, v) -> k to v }
                                val deleted = saved?.get<List<Int>>("viewer_deleted")?.toSet() ?: emptySet()
                                val editedFlat = saved?.get<List<String>>("viewer_edited") ?: emptyList()
                                val edited = editedFlat.mapNotNull { s ->
                                    val i = s.indexOf('\u0001')
                                    if (i < 0) null else s.substring(0, i).toIntOrNull()?.to(s.substring(i + 1))
                                }.toMap()
                                PageViewerScreen(
                                    pdfId = backStackEntry.arguments?.getString("pdfId") ?: "",
                                    initialPage = backStackEntry.arguments?.getString("page")?.toIntOrNull() ?: 0,
                                    onBack = { navController.popBackStack() },
                                    viewModel = pdfViewModel,
                                    order = order,
                                    rotations = rotations,
                                    deleted = deleted,
                                    edited = edited,
                                    onEditPage = { id, page -> navController.navigate("pdf-review/$id/$page") }
                                )
                            }
                            composable(Routes.REVIEW_EDIT) { backStackEntry ->
                                ReviewScreen(
                                    pageId = backStackEntry.arguments?.getString("pageId") ?: "",
                                    onDone = { navController.popBackStack() },
                                    viewModel = scannerViewModel,
                                    pdfViewModel = pdfViewModel
                                )
                            }
                            composable(Routes.PDF_REVIEW) { backStackEntry ->
                                val pdfId = backStackEntry.arguments?.getString("pdfId") ?: ""
                                val page = backStackEntry.arguments?.getString("page")?.toIntOrNull() ?: 0
                                ReviewScreen(
                                    pdfId = pdfId,
                                    pdfPage = page,
                                    onDone = { navController.popBackStack() },
                                    viewModel = scannerViewModel,
                                    pdfViewModel = pdfViewModel,
                                    onPdfDone = { id, pg, path ->
                                        navController.previousBackStackEntry?.savedStateHandle?.apply {
                                            set("pdfedit_pdfid", id)
                                            set("pdfedit_page", pg)
                                            set("pdfedit_path", path)
                                        }
                                        navController.popBackStack()
                                    }
                                )
                            }
                            composable(Routes.CAMERA) {
                                CameraScreen(
                                    onCaptured = { pageId ->
                                        navController.navigate("review/$pageId")
                                    },
                                    onClose = { navController.popBackStack() },
                                    onPdfCreated = { pdfId ->
                                        navController.navigate("pdf/$pdfId")
                                    },
                                    onReviewFirstPage = { pageId ->
                                        navController.navigate("review/$pageId")
                                    },
                                    viewModel = scannerViewModel,
                                    pdfViewModel = pdfViewModel
                                )
                            }
                            composable(Routes.REVIEW) { backStackEntry ->
                                ReviewScreen(
                                    pageId = backStackEntry.arguments?.getString("pageId") ?: "",
                                    onDone = {
                                        // Imported batch: review the next queued
                                        // page; when the queue is empty, Scans.
                                        val next = scannerViewModel.popNextReview()
                                        if (next != null) {
                                            navController.navigate("review/$next") {
                                                launchSingleTop = true
                                            }
                                        } else {
                                            navController.navigate(Routes.SCANS) {
                                                popUpTo(Routes.TOOLS)
                                                launchSingleTop = true
                                            }
                                        }
                                    },
                                    viewModel = scannerViewModel,
                                    pdfViewModel = pdfViewModel
                                )
                            }
                            composable(Routes.DOCUMENT) { backStackEntry ->
                                DocumentScreen(
                                    docId = backStackEntry.arguments?.getString("docId") ?: "",
                                    onBack = { navController.popBackStack() },
                                    onEditPage = { pageId ->
                                        navController.navigate("review-edit/$pageId")
                                    },
                                    viewModel = scannerViewModel
                                )
                            }
                            composable(Routes.EXPENSES) {
                                ExpensesScreen(
                                    onBack = { navController.popBackStack() },
                                    viewModel = scannerViewModel
                                )
                            }
                            composable(Routes.TRASH) {
                                TrashScreen(viewModel = pdfViewModel)
                            }
                        }
                    }
                }
            }
            }
        }
    }

    @Composable
    private fun androidx.compose.foundation.layout.RowScope.bottomTab(
        navController: androidx.navigation.NavController,
        currentRoute: String?,
        route: String,
        icon: @Composable () -> Unit,
        label: String
    ) {
        NavigationBarItem(
            selected = currentRoute == route,
            onClick = {
                navController.navigate(route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            },
            icon = icon,
            label = { Text(label) }
        )
    }
}

/** Crash report dialog: shows the saved stack trace with Share / Delete. */
@Composable
private fun CrashReportDialog(
    report: String,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDelete,
        title = { Text(stringResource(R.string.crash_title)) },
        text = {
            Column {
                Text(stringResource(R.string.crash_message))
                Text(
                    text = report,
                    modifier = Modifier
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(top = 12.dp),
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            Button(onClick = onShare) { Text(stringResource(R.string.crash_share)) }
        },
        dismissButton = {
            TextButton(onClick = onDelete) { Text(stringResource(R.string.crash_delete)) }
        }
    )
}
