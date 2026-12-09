# Qirtas — Forensic Engineering Audit Report
**Project:** Qirtas (com.qirtas.scanner) — repo: https://github.com/mohamdy74/qirtas
**Branch:** main | **Version:** 0.1.0-mvp | **Platform:** Native Android, Kotlin, Jetpack Compose, CameraX
**Audit phase:** Phase 1–3 complete (read-only investigation). No source modified.

---

## Executive Engineering Assessment

Qirtas is a well-intentioned, offline-first document scanner with strong fundamentals:
- Native Kotlin + Compose, no accounts, no tracking, no ads, no watermarks, Arabic-first RTL.
- Strong memory-discipline patterns (single-page rendering, bounded bitmaps, atomic file writes).
- P0 fixes already applied: thumbnail cache sized to 16 entries, 96-dpi grid renders, 3000-px editor cap, trimMemory release hooks, PickerBypass for Android 16, largeHeap, FileProvider roots for pdfs/cache.

However, the forensic investigation surfaces **confirmed defects** that contradict the "production-ready" impression:
- **F1 / Unresolved "102-page PDF" bug**: mvp-8 — page 1 renders; pages 2–4 blank; device freezes; tapping a page for edit returns "pdf not found". Root cause unknown. Investigation stopped at user direction. This is the single highest-risk finding.
- **The original "exit to home" crash (issue 1) remains unverified**: all fixes were prophylactic; root cause not proven.
- **F9 (partially confirmed)**: `editPagesWithEdits` rejects an empty page list — deleting all pages then saving can crash.
- **F10 (partially confirmed)**: cold-start viewer can show "not found"; dialog images not always recycled.
- Memory limits are enforced but the 50MP OOM scenario was never confirmed fixed on a real 50MP device — code-side only.
- Several fix "markers" exist in code with no visible guard that they remain — any disappearing marker = silent regression.

**Overall health:** functional for core flows (capture → review → PDF export), but **not yet reliable for large documents or repeated PDF editing**. P0 remediation required before any further release.

---

## Repository & Architecture Map

```
qirtas/
├── app/
│   ├── src/main/
│   │   ├── AndroidManifest.xml              (CAMERA, INTERNET, FileProvider, share/open-with filters)
│   │   ├── res/
│   │   │   ├── xml/file_paths.xml            (cache_exports, documents/, pdfs/)
│   │   │   ├── values/strings.xml, colors.xml, themes.xml
│   │   │   └── values-ar/strings.xml         (Arabic strings)
│   │   ├── java/com/qirtas/scanner/
│   │   │   ├── QirtasApp.kt                  (Application: crumbs, lifecycle, trimMemory, crash handler, PdfBox+OpenCV init)
│   │   │   ├── MainActivity.kt               (single Activity, NavigationHost, all routes, PickerBypass forwarding)
│   │   │   ├── LanguageManager.kt            (Arabic default, in-app locale switch, wrap base context)
│   │   │   ├── ThemeManager.kt, OcrEnginePref.kt, CameraSettings.kt, AppLockManager.kt, SignatureStampManager.kt
│   │   │   ├── update/UpdateChecker.kt       (GitHub Releases poll, no data upload)
│   │   │   ├── diagnostics/                  (Crumbs, ExitReasonReporter, MemoryPressure, DiagnosticFiles)
│   │   │   ├── data/ScannerDatabase.kt       (Room v7: documents, pages, folders, tags, pdf_files, expenses)
│   │   │   ├── pdf/                          (PdfTools, PdfExporter, PdfAnnotations, PdfSecurity, LargeFile/MemoryLimits, BatchOps)
│   │   │   ├── scan/                         (FilterPipeline, DocumentProcessor, ScanPreset, BarcodeDetector, FrameUtils)
│   │   │   ├── ocr/                          (OcrEngine, PaddleOcrEngine, TesseractOcrEngine)
│   │   │   ├── backup/BackupExporter.kt
│   │   │   ├── work/LargeOperationWorker.kt
│   │   │   ├── receipt/ReceiptParser.kt
│   │   │   └── ui/                           (PdfViewModel, ScannerViewModel, theme, screens/*)
│   │   ├── ui/screens/                       (HomeScreen, FilesScreen, PdfHomeScreen, PdfDetailScreen,
│   │   │   │   DocumentPreviewScreen, DocumentScreen, CameraScreen, ReviewScreen, PageViewerScreen, SettingsScreen,
│   │   │   │   LockScreen, SafeLaunch, PickerBypass, TrashScreen, SignaturePad, etc.)
│   │   └── res/mipmap-* ic_launcher_*        (icon: white serif Q on #083059 + amber seal)
│   ├── proguard-rules.pro                    (R8 keep rules for Room, PdfBox, ONNX, Tesseract, OpenCV, CameraX, Compose)
│   ├── build.gradle.kts                      (minSdk 24, targetSdk 34, R8 on release, arm64-v8a only)
│   └── src/test/                             (JVM unit tests: BatchOpsTest, PageRangeTest, SplitPlanTest, ReceiptParserTest, DocxExporterTest, UpdateCheckTest)
├── build.gradle.kts                          (AGP 8.5.2, Kotlin 2.0.21, Compose compiler 2.0.21)
├── gradle.properties                         (daemon -Xmx1024m, workers=1, caching on, preferIPv4Stack)
├── settings.gradle.kts
├── scripts/download-models.sh                (OCR models downloaded at build time — NOT committed)
├── scripts/pdf-verify/VerifyPdfTools.java
├── scripts/pdf-verify/StressTest.java
└── .github/workflows/build-apk.yml           (release build, sign, publish Release + .sha256)
```

### Critical components & shared state
| Component | Responsibility | Shared state touched |
|---|---|---|
| QirtasApp | Process init, diagnostics, memory-pressure release | Crumbs, MemoryPressure releasers |
| MainActivity | Navigation host, pending share/view URIs, lock gate | ScannerViewModel, PdfViewModel (VMs hoisted at activity level) |
| PdfViewModel | PDF library: CRUD, edit, compress, merge, split, protect, annotations, thumbnails | `_pdfs`, `_trash`, thumbCache (16 entries), pendingPdfEdits |
| ScannerViewModel | Scan documents: OCR, export PDF/JPG/TXT/DOCX, folders/tags | documents, folders, OCR engines (paddle/tesseract lazy), review* workbench vars |
| MemoryPressure | trimMemory/lowMemory release hook registry | thumbCache, any registered releaser |
| PickerBypass | Direct startActivityForResult (bypasses broken ActivityResultLauncher on Android 16) | process-wide callback maps |

### Resource ownership
- **PDF files:** app-private `filesDir/pdfs/`, registered in Room `pdf_files`. Never overwritten — new file per edit.
- **Scan pages:** app-private `filesDir/documents/`, one JPEG per page, Room `pages`.
- **Thumbnails:** PdfViewModel LRU (16 entries, 96 dpi), cache owns bitmap; callers keep private copies and recycle them.
- **Edit JPEGs:** `cacheDir/pdf-edits/<pdfId>/page_<n>.jpg` — survive rotation, never bitmap in VM state.
- **OCR models:** assets/ocr + assets/tessdata downloaded by `scripts/download-models.sh` at build time (not in repo).

### Navigation dependencies (MainActivity routes)
TOOLS → PdfHomeScreen → (pdf click) PREVIEW/{pdfId} → DocumentPreviewScreen → (page click) VIEWER/{pdfId}/{page} → PageViewerScreen; (edit) PDF_DETAIL/{pdfId} → PdfDetailScreen → (edit page) PDF_REVIEW/{pdfId}/{page} → ReviewScreen (pdf mode); CAMERA → CameraScreen → REVIEW/{pageId} → ReviewScreen (scan mode); DOCUMENT/{docId} → DocumentScreen → (edit page) REVIEW_EDIT/{pageId} → ReviewScreen.

### High-risk coupling
- **PdfDetailScreen ↔ PdfViewModel:** working state (order/rotations/deleted/editedPages) lives only in the screen's `rememberSaveable`; PdfViewModel has no memory of it. If the process dies mid-edit, the working state is lost (only the last saved copy persists).
- **ScannerViewModel.review* vars** hold rotation/preset/controls across recreation but are plain vars — process death loses them.
- **PickerBypass callbacks** are process-wide and survive config change but not process death — a picker result after process death is silently dropped.
- **Thumbnail cache shared** across FilesScreen, PdfDetailScreen, DocumentPreviewScreen, PageViewerScreen — 16-entry global cap; a heavy PDF detail view can evict files-grid thumbnails and vice versa.

### Architectural notes (violations & risks)
- No DI; ViewModels obtained via `viewModel()` at Activity scope and passed down — acceptable for v1 but screens reach into each other's VMs (ReviewScreen takes both ScannerViewModel and PdfViewModel).
- Room DB version 7 with a real migration (6→7 adds `index_pages_docId`) — good; `fallbackToDestructiveMigration` removed.
- `largeHeap="true"` in manifest — symptomatic of memory pressure; does not fix root causes.
- No Compose UI tests, no instrumentation tests, no Macrobenchmarks exist in the repo.
- CI builds release only; no local compile verification is done before push ("لا كومبايل محلي").

### Release configuration
- AGP 8.5.2, Kotlin 2.0.21, Compose BOM 2024.09.00, CameraX 1.3.4, Room 2.6.1, OpenCV 4.10.0, PdfBox-Android 2.0.3.0, ONNX Runtime 1.20.0, Tesseract4Android 4.9.0, WorkManager 2.9.0.
- R8 minify + shrink resources ON for release; ProGuard keep rules in `app/proguard-rules.pro`.
- Signing only from CI env vars; keystore never committed. Version name fixed `0.1.0-mvp`, versionCode = GitHub run number. Tag `v0.1.0-mvp-<run>`.
- arm64-v8a only (native libs: OpenCV, ONNX, Tesseract) — x86_64 emulator builds need `-Pabi=x86_64` override.
