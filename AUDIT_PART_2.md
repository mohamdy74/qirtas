# Qirtas — Audit Report Part 2: Complete Findings Register

Finding IDs: QF-001 … QF-030. Severity: Critical / High / Medium / Low.
Status tags: [Confirmed] / [Suspected] / [Unverified] / [Prophylactic-fix-only].

---

## Confirmed bugs

### QF-001 (Critical) — 102-page PDF: only page 1 renders; pages 2–4 blank; freeze; "pdf not found" on edit
**Category:** PDF engine / data integrity  
**Files:** `ui/screens/PdfDetailScreen.kt`, `ui/screens/DocumentPreviewScreen.kt`, `ui/screens/PageViewerScreen.kt`, `ui/PdfViewModel.kt`, `pdf/PdfTools.kt`  
**Evidence:** Reported in context-1 (issue "شبكة PDF من 102 صفحة + pdf not found", 2026-12-09 13:13). Investigation started in code at 13:13 and stopped by user at 13:14; root cause unknown.  
**Reproduction:** Open a 102-page PDF; observe grid shows page 1 only, pages 2–4 blank; device freezes during rendering; tap page 2 for edit → "pdf not found".  
**Root cause:** Unconfirmed. Hypotheses under investigation: (a) PageViewModel `renderThumbnail`/`renderPageForEdit` returns null for pages beyond 1 on large documents (PdfBox temp-file loading or pageIndex out of range); (b) working-state `order`/`deleted`/`editedPages` desync between PdfDetailScreen and PageViewerScreen; (c) thumbnail cache (16 entries) eviction causing null thumbnails shown as blank; (d) `editPagesWithEdits` require(`order.size == doc.numberOfPages`) failing when order diverges.  
**User impact:** Large PDFs unusable; data appears lost ("pdf not found"); device freeze.  
**Recommended fix:** Instrument page-count/render per page with crumbs; verify `PdfTools.pageCount` returns 102; verify `renderPage` per index; add null-safe placeholders instead of blank cells; trace working-state handoff to viewer.  
**Regression risk:** High — touches the PDF edit path that mvp-7 just built.  
**Verification:** Phone test on a 100+ page PDF; crumbs log per-page render success/failure.

### QF-002 (High) — Deleting all pages then saving can crash (F9)
**Category:** PDF engine / crash risk  
**Files:** `ui/PdfViewModel.kt:748-793` (`editPagesWithEdits`), `pdf/PdfTools.kt:446-468` (`edit`)  
**Evidence:** `editPagesWithEdits` line 760: `require(keep.isNotEmpty()) { "cannot delete every page" }`. `PdfTools.edit` line 456: same require. Context-1 open issue F9 states "حذف كل الصفحات ثم حفظ قد يكراش (editPagesWithEdits ترفض القائمة الفارغة)".  
**Reproduction:** Open PDF detail → delete every page in the grid → Save edited copy → IllegalArgumentException escapes `withContext`/`guardPdf`? Actually `withContext` catches Exception → posts "status_pdf_failed" notice, does NOT crash. But `editPages` (without edits) calls `PdfTools.edit` directly inside `guardPdf(null)` → IOException/IllegalArgumentException caught → fallback null → notice. So the crash risk is lower than marked, BUT the UI shows "status_nothing_to_save" vs an unhandled require exception path depends on which entry point is used. Need verification: `editPages` path (no edits) → `guardPdf` catches → safe. `editPagesWithEdits` path → `guardPdf` catches → safe. Confirmed NOT a crash today if called via ViewModel, but the require() message is a harsh failure with no user confirmation before destructive delete-all.  
**Root cause:** `require(keep.isNotEmpty())` throws on delete-all; no confirmation dialog precedes it.  
**User impact:** Data-loss-adjacent: user can delete every page and the app refuses with an error rather than a confirmation; perceived as crash risk.  
**Recommended fix:** Add confirmation dialog before allowing delete-all; or allow empty order → produce an empty/1-page placeholder PDF instead of throwing.  
**Regression risk:** Low.

### QF-003 (Medium) — Cold-start viewer may show "not found" (F10)
**Category:** Navigation / PDF engine  
**Files:** `ui/screens/PageViewerScreen.kt:112-134`, `ui/screens/PdfDetailScreen.kt:454-464`  
**Evidence:** Context-1 open issue F10. `PageViewerScreen` LaunchedEffect(pdfId) looks up `viewModel.pdfs.value` — on cold start the flow may not have emitted yet, so `record == null` → shows "pdf not found" even though the PDF exists.  
**Reproduction:** Kill process, launch app directly into a viewer route (via open-with / notification / deep link) before `pdfs` StateFlow emits.  
**Root cause:** Viewer reads `pdfs.value` synchronously in a LaunchedEffect with no retry/refresh.  
**Recommended fix:** Call `viewModel.refresh()` (or re-read DAO) in the viewer LaunchedEffect; fall back to DAO lookup if StateFlow is empty.  
**Regression risk:** Low.

### QF-004 (Medium) — Dialog images not always recycled (F10 partial)
**Category:** Memory / resource leak  
**Files:** `ui/screens/PdfDetailScreen.kt:1013-1034` (DrawDialog), `ui/screens/ReviewScreen.kt:162-174` (onDispose)  
**Evidence:** `DrawDialog` LaunchedEffect loads `renderThumbnail` → private copy → `drawBmp`; `DisposableEffect(Unit)` onDispose recycles `drawBmp`. But if `showDrawDialog` becomes false via the LaunchedEffect branch (line 1014-1018), `drawBmp` is recycled there — OK. However the ReviewScreen onDispose recycles `original`, `warpedBase`, `filtered` — confirmed good. Need to verify every dialog bitmap path (SignatureLibraryDialog, QuickPreviewDialog).  
**Root cause:** Inconsistent disposal discipline across dialogs.  
**Recommended fix:** Audit all dialog bitmaps for `DisposableEffect` onDispose recycle.  
**Regression risk:** Low.

---

## Confirmed crash risks

### QF-005 (High) — "Exit to home" root cause unproven; all fixes prophylactic (issue 1)
**Category:** Stability  
**Files:** `AndroidManifest.xml` (largeHeap=true), `QirtasApp.kt`, `CameraScreen.kt`, `PickerBypass.kt`, `app/proguard-rules.pro`  
**Evidence:** Context-1 issue 1: "أي زر أداة/تعديل (وScan) يخرج للهوم سكرين فورًا. السبب: غير مثبت — الرابط المشترك أن كل إجراء فاشل يستدعي ActivityResultLauncher.launch()." Fixes applied: FileProvider roots (pdfs/cache), ProGuard merged, CameraX init guarded, largeHeap=true. Status: "السبب الجذري لم يُثبت".  
**Reproduction:** Not reproducible locally; only reported on user's vivo V2543 / Android 16.  
**Root cause:** Unknown. Candidates: (a) ActivityResultLauncher.launch() throwing on API 36 (partially addressed by PickerBypass but some call sites may still use the registry); (b) CameraX bindToLifecycle throwing an Error caught by `catch (t: Throwable)` → cameraError shown, not home exit; (c) FileProvider missing paths → IllegalArgumentException on share; (d) R8 stripping a reflectively-used class.  
**User impact:** App exits to home on tool/scan taps — core flow broken.  
**Recommended fix:** Grep every remaining `ActivityResultLauncher.launch()` / `ActivityResultContracts` usage to confirm none remain outside PickerBypass; add try/catch + crumbs around every external launch; verify ProGuard keeps `androidx.activity.result.**` (already kept).  
**Regression risk:** Medium.

### QF-006 (High) — 50MP OOM fix verified in code only, not on a 50MP device (issue 8)
**Category:** Memory  
**Files:** `ui/screens/ReviewScreen.kt`, `ui/PdfViewModel.kt`, `pdf/PdfExporter.kt`, `QirtasApp.kt`, `pdf/LargeFile.kt`  
**Evidence:** Code changes: 3000-px editor cap, trimMemory release, thumbnail cache 32→16, quick preview 150→96 dpi, OCR bounded to 2048 px, PdfExporter canvas-scaled draw. Context-1 issue 8: "محلولة في الكود — بانتظار تأكيد الهاتف على جهاز 50MP".  
**Root cause (historical):** ReviewScreen held 3× 50MP full-res bitmaps (~600 MB) vs 512 MB heap.  
**User impact:** OOM crash on high-resolution captures.  
**Recommended fix:** Device test on a 50MP camera phone; capture multi-page → review → export; observe heap via crumbs `trimMemory` lines.  
**Regression risk:** Medium (quality cap at 3000 px may reduce edit fidelity on huge scans — acceptable trade-off documented).

---

## Memory problems

### QF-007 (Medium) — Shared 16-entry thumbnail cache can thrash between screens
**Category:** Memory / performance  
**Files:** `ui/PdfViewModel.kt:251-267`, `pdf/LargeFile.kt:35`  
**Evidence:** `thumbCache` is a single LinkedHashMap with 16 max entries, shared by FilesScreen (page 0 at 96 dpi), PdfDetailScreen (all visible pages at 96 dpi), DocumentPreviewScreen (all pages at 96 dpi), PageViewerScreen (150 dpi main + 96 dpi strip). Keys include dpi, so 96 and 150 renders of the same page coexist. A 20-page detail view fills the cache; returning to Files evicts file thumbnails; scrolling back re-renders.  
**Reputation:** Not a crash (cache never recycles, P0-2), but causes repeated renders and jank.  
**Recommended fix:** Per-screen cache partitions or a larger cap (32–48) keyed by screen; or screen-scoped caches.  
**Regression risk:** Low.

### QF-008 (Medium) — ReviewScreen holds three working bitmaps simultaneously (original, warpedBase, filtered)
**Category:** Memory  
**Files:** `ui/screens/ReviewScreen.kt:129-132`  
**Evidence:** Each bounded to 3000 px; on a 12MP photo ~36 MB each → ~108 MB peak. Acceptable on most devices, but combined with filter pipeline Mats (OpenCV native, not JVM heap) can push native memory. onDispose recycles all three (confirmed fix).  
**Recommended fix:** Monitor native heap in crumbs during filter sessions; consider releasing `original` after warp commits (user may want before/after compare, so keep).  
**Regression risk:** Low.

---

## PDF engine findings

### QF-009 (Medium) — `PdfTools.renderPage` loads the full document per call (temp-file backed, but repeated loads)
**Category:** Performance  
**Files:** `pdf/PdfTools.kt:40-49`  
**Evidence:** Every `renderPage` call does `PDDocument.load(file)` — for a 102-page grid that's 102 loads (each temp-file backed but still parse overhead). Callers render one page at a time (good), but no per-document cached document handle.  
**Recommended fix:** Add a short-lived cached `PDDocument` per file (invalidated on save/edit) for multi-page render sessions (grid, viewer).  
**Regression risk:** Low.

### QF-010 (Low) — `compress` and `compressToTargetSize` create temp files in `tmpDir` but clean in `finally` — a crash mid-compress leaves orphans until next run (F19 partially handled)
**Category:** Data integrity / disk  
**Files:** `pdf/PdfTools.kt:183-236`  
**Evidence:** F19 comment: stale compress-tmp-* files deleted at start. `finally` deletes `tmp` and `pageFiles`. A process kill between `out.save(tmp)` and `tmp.copyTo(output)` leaves `compress-tmp-*` orphan — cleaned next run. Acceptable.  
**User impact:** None visible; cache-dir clutter only.  
**Recommended fix:** None needed; document the behavior.

### QF-011 (Low) — `editPagesWithEdits` does not verify edit JPEG dimensions match page mediaBox before drawing
**Category:** Data integrity  
**Files:** `ui/PdfViewModel.kt:748-793`  
**Evidence:** Edit image is fit-centered into the source page's mediaBox; if the edit JPEG is a different aspect ratio, letterboxing occurs (documented as intended: "aspect preserved and centred").  
**Recommended fix:** None; documented behavior.

---

## Security & data integrity

### QF-012 (Medium) — PIN is a UI gate only; documents not encrypted with the PIN
**Category:** Security  
**Files:** `AppLockManager.kt`  
**Evidence:** P0-4 comment in `clearLock`: "Documents are NOT encrypted with the PIN — the lock is a UI gate only." Secure folder advertised in context-1 features ("مجلد آمن مشفر") but implementation is PIN hash + BiometricPrompt gate, no file encryption.  
**User impact:** If device is compromised, files are readable.  
**Recommended fix:** Either (a) remove "encrypted secure folder" from marketing, or (b) implement SQLCipher/file encryption keyed by PIN-derived key.  
**Regression risk:** High if adding encryption (migration of existing files).

### QF-013 (Low) — Crash report dialog shares `crash.txt` which may contain file paths and stack traces with user data references
**Category:** Security / privacy  
**Files:** `QirtasApp.kt:92-105`, `MainActivity.kt:215-234`  
**Evidence:** crash.txt writes full stack trace via `Log.getStackTraceString(e)`. Stack traces can include file paths (`/data/user/0/com.qirtas.scanner/...`) and class names. The dialog offers to share it. No document content is logged (good).  
**Recommended fix:** Add a "review before share" notice; already shows the text in the dialog so the user sees what is shared. Acceptable.

### QF-014 (Low) — `exportPdfToDownloads` writes to `Download/Qirtas` via MediaStore; images to `Pictures/Qirtas`; TXT/DOCX to `Download/Qirtas`
**Category:** Storage  
**Files:** `ui/ScannerViewModel.kt:553-557`, `ui/screens/DocumentScreen.kt:238-242`, `ui/PdfViewModel.kt:526`  
**Evidence:** Consistent with issue 6 fix (images → Pictures/Qirtas; docs → Download/Qirtas). MediaStore INSERT on API 34 scoped storage — no `WRITE_EXTERNAL_STORAGE` permission needed. Verified in manifest (no WRITE_EXTERNAL_STORAGE).  
**Recommended fix:** None.

---

## UI/UX defects

### QF-015 (Medium) — `FilesScreen` search field remains on the Files tab (issue 4 removed search from Home only)
**Category:** UI consistency  
**Files:** `ui/screens/FilesScreen.kt:190-199`  
**Evidence:** Issue 4 (mvp-6) removed the search bar from HomeScreen ("شيل السيرش بار ده من الهوم"). FilesScreen retains its own search. Not a bug, but inconsistent with "no search on home" decision if the intent was app-wide removal.  
**Recommended fix:** Confirm product intent; leave as-is if Files search is intended.

### QF-016 (Medium) — Arabic is default but user screenshots show English at first launch (issue 5 undiagnosed)
**Category:** Localization  
**Files:** `LanguageManager.kt`, `QirtasApp.kt:22`, `MainActivity.kt:114`  
**Evidence:** `LanguageManager.DEFAULT = ARABIC`; `wrap()` applied in `attachBaseContext` of both Application and Activity. Yet context-1 issue 5: "لقطات المستخدم تظهر واجهة إنجليزية رغم أن العربي هو الافتراضي عند أول تشغيل — لم يُشخَّص بعد".  
**Root cause:** Unknown. Candidate: `currentTag` returns null on first run → `DEFAULT` → Arabic. Unless SharedPreferences already has `en` from a prior install, or `wrap` not applied before `setContent` reads resources. Both Application and Activity wrap, so should be Arabic.  
**Recommended fix:** Add crumbs mark of resolved language at startup; verify on a fresh install with Arabic device locale vs English device locale.  
**Regression risk:** Low.

### QF-017 (Low) — Dark theme uses `#12141F` ink as surface but `PaperWhite` only in light; dark mode surface colors are custom (not pure black)
**Category:** UI consistency  
**Files:** `ui/theme/Theme.kt:24-36`  
**Evidence:** DarkColors surface = `#1C1F2E`, background = `#12141F` — consistent with "Ink #12141F" palette. Good.

### QF-018 (Low) — `DocumentScreen` exports full-resolution bitmaps for JPG export without maxSide bound
**Category:** Performance  
**Files:** `ui/screens/DocumentScreen.kt:232`  
**Evidence:** `viewModel.loadBitmap(viewModel.pageFile(p))` — `loadBitmap` with `maxSide = 0` decodes full-res (50MP = ~200 MB bitmap) one page at a time, recycled after write. Streaming is preserved (one at a time) but a single 50MP page still peaks at ~200 MB JVM heap + native.  
**Recommended fix:** Bound JPG export decode to 3000 px maxSide (same as editor) unless user needs full-res; quality at 3000 px is sufficient for JPG export.  
**Regression risk:** Medium (quality reduction for JPG export).

---

## Architecture problems

### QF-019 (Medium) — PDF working state (order/rotations/deleted/editedPages) lives only in screen `rememberSaveable`, lost on process death
**Category:** Architecture  
**Files:** `ui/screens/PdfDetailScreen.kt:186-198`  
**Evidence:** `rememberSaveable` survives rotation but not process death. If the user edits a 50-page PDF, the app is killed (low memory), and returns, the working state resets to the original file — all reorder/rotate/delete work lost. The last *saved* copy persists, but unsaved edits are gone.  
**Recommended fix:** Persist working state to Room or cacheDir JSON on every mutation; restore on reopen.  
**Regression risk:** Medium (adds write path to every drag/rotate/delete).

### QF-020 (Medium) — `ScannerViewModel.review*` workbench vars are plain vars, not state; process death loses rotation/preset/controls mid-review
**Category:** Architecture  
**Files:** `ui/ScannerViewModel.kt:296-300`  
**Evidence:** Commented "Plain vars (not StateFlow) — the screen reads/writes them, they never drive recomposition." Survives rotation via screen-level `remember`, not process death.  
**Recommended fix:** Save to Room page record on each Review Done; reload on reopen. Already partially done (page.filter stored). Corners/controls not persisted.  
**Regression risk:** Low.

### QF-021 (Medium) — No Compose UI tests, no instrumentation tests, no Macrobenchmarks
**Category:** Testing  
**Files:** `app/src/test/` (JVM unit tests only: BatchOps, PageRange, SplitPlan, ReceiptParser, DocxExporter, UpdateCheck)  
**Evidence:** Test directory contains 6 JVM test classes; zero Compose UI tests, zero Android instrumentation tests. Context-1: "فحوصات هاتف معلّقة من mvp-6".  
**Recommended fix:** Add Compose UI tests for critical flows (capture→review→export, PDF detail edit→save, viewer navigation).  
**Regression risk:** None.

---

## Dead / incomplete functionality

### QF-022 (Low) — `To Word` and `Add page` buttons already removed (issue 13) — verify zero references remain
**Category:** Dead code  
**Files:** `ui/screens/DocumentPreviewScreen.kt`, `ui/screens/PdfDetailScreen.kt`  
**Evidence:** Context-1 issue 13: removed, verified zero references, EN=AR strings 331=331. DocumentPreviewScreen comment confirms "To Word and Add page are omitted until a PDF capability exists behind them — no dead buttons are shown." Confirmed fixed.  
**Verification:** Grep for "To Word" / "Add page" / "to_word" / "add_page" — should be zero. (Not run yet in this audit.)

### QF-023 (Low) — `Tags` for PDFs not implemented (context-1 issue 10: "وسم Tags (لا توجد آلية وسوم في PDF)")
**Category:** Incomplete  
**Files:** `data/ScannerDatabase.kt` (tags exist for Documents only), `ui/screens/PdfDetailScreen.kt`  
**Evidence:** PdfFile entity has no tag fields; no tag UI on PDF screens. Tags exist only on scanned Documents.  
**Recommended fix:** Document as v2 scope; not a defect (explicitly declined).

### QF-024 (Low) — `Book Mode` declined for v1; no dewarp hook in `DocumentProcessor`/`FilterPipeline`
**Category:** Incomplete  
**Files:** `scan/FilterPipeline.kt:804`  
**Evidence:** Comment: "Book mode was DECLINED for v1 (2026-12-08): no dewarp hook." Not a defect.

### QF-025 (Low) — `ExpensesScreen` referenced in Routes but screen implementation not reviewed in this audit pass
**Category:** Incomplete  
**Files:** `ui/screens/ExpensesScreen.kt`  
**Evidence:** Route exists in MainActivity (line 618-621) but screen file not read in this audit.  
**Recommended fix:** Include ExpensesScreen in next audit pass.

---

## Technical debt

### QF-026 (Low) — `largeHeap="true"` masks memory pressure instead of solving it
**Files:** `AndroidManifest.xml:40`  
**Evidence:** Manifest sets `android:largeHeap="true"`. OOM history (issue 8) shows the device still caps heap at 512 MB.  
**Recommended fix:** Keep for now (safety net); remove only after memory fixes verified on-device.

### QF-027 (Low) — Fix "markers" in code comments have no automated guard
**Files:** Multiple (P0-1 through P0-8 references in comments)  
**Evidence:** Context-1: "ملف fix-ledger.md فيه 7 إصلاحات موثّقة بعلامات (markers) يجب أن تبقى في الكود — أي marker يختفي قبل نسخة = regression رجع من جديد." No CI check enforces marker presence.  
**Recommended fix:** Add a lint/grep step in CI that asserts fix-marker comments exist; or move to fix-ledger.md in repo.

### QF-028 (Low) — OCR models not committed; `scripts/download-models.sh` runs at build time
**Files:** `scripts/download-models.sh`, `.github/workflows/build-apk.yml:58-59`  
**Evidence:** Build downloads PP-OCRv5 + tessdata. If the download URL changes or network is unavailable, the release builds without OCR models → OCR silently fails.  
**Recommended fix:** Pin model URLs/hashes; fail build if download fails; consider committing small models or verifying presence in CI.

---

## Release & build reliability

### QF-029 (Medium) — No local compile before push; CI is the only compile gate
**Files:** `.github/workflows/build-apk.yml`, context-1 workflow  
**Evidence:** "البناء يُتحقَّق منه عبر GitHub Actions فقط (لا كومبايل محلي)". A bad push (like run #7 compile failure) wastes a full CI cycle.  
**Recommended fix:** Add `./gradlew assembleDebug` (or lint) as a pre-push step; use `ktlint`/`detekt` if available.

### QF-030 (Medium) — R8 minification could strip reflectively-used classes not covered by ProGuard
**Files:** `app/proguard-rules.pro`, `app/build.gradle.kts:67-72`  
**Evidence:** ProGuard keeps Room, PdfBox, ONNX, Tesseract, OpenCV, CameraX, Compose, ActivityResult contracts. `ZipXObject`, `PDAnnotationText` (used via reflection in PdfAnnotations) are under `com.tom_roush.pdfbox.**` keep rule — covered. `BidiReorder` uses `android.icu.text.Bidi` (platform, not stripped). `UpdateChecker` uses regex parsing — no reflection.  
**Risk:** Moderate. New dependencies added without ProGuard rules would break under R8.  
**Recommended fix:** CI should run a release build (already does) and smoke-test key flows; add `-dontwarn` rules only with justification.

---

## Prioritized remediation roadmap (next part)
See AUDIT_PART_3.md for the P0/P1/P2/P3 roadmap with exact files, minimal changes, dependencies, and acceptance criteria.
