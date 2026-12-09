# Qirtas — Audit Report Part 3: Prioritized Remediation Roadmap

No code is changed in this phase. This is a plan only. Each task lists finding IDs, exact files, minimal change, dependencies, regression risk, required tests, and acceptance criteria.

---

## P0 — Critical crashes, data loss, core functionality

### P0-1. Investigate and fix the 102-page PDF blank/freeze/"pdf not found" bug
**Finding IDs:** QF-001  
**Files:** `ui/screens/PdfDetailScreen.kt`, `ui/screens/DocumentPreviewScreen.kt`, `ui/screens/PageViewerScreen.kt`, `ui/PdfViewModel.kt`, `pdf/PdfTools.kt`  
**Minimal change:**
1. Add crumbs logging in `renderPage`/`renderThumbnail`/`renderPageForEdit` per (file, pageIndex, dpi, success/null).
2. Verify `PdfTools.pageCount(file)` returns the true count for the 102-page file.
3. Make grid/viewer cells null-safe: show a placeholder + retry instead of blank/"not found".
4. Trace working-state handoff: `order`/`deleted`/`editedPages` passed from PdfDetailScreen → savedStateHandle → PageViewerScreen; ensure the viewer's `record` lookup refreshes if `pdfs.value` is empty on cold start (call `viewModel.refresh()` or DAO fallback).
**Dependencies:** QF-003 (cold-start viewer), QF-007 (cache thrash)
**Regression risk:** High — touches mvp-7's new PDF edit/viewer path.
**Tests required:** Instrumentation test on a 100+ page PDF (physical device); assert every page renders non-null; assert tapping any page opens viewer without "not found".
**Acceptance criteria:** All 102 pages render; no freeze; tapping any page for edit opens ReviewScreen; crumbs show per-page render success.

### P0-2. Prove or eliminate the "exit to home" root cause (issue 1)
**Finding IDs:** QF-005  
**Files:** `MainActivity.kt`, `CameraScreen.kt`, `PickerBypass.kt`, `ui/screens/*` (all picker launch sites), `app/proguard-rules.pro`, `AndroidManifest.xml`  
**Minimal change:**
1. Grep for every remaining `ActivityResultLauncher` / `ActivityResultContracts` / `.launch(` outside `PickerBypass`; route them through `PickerBypass` or `safeLaunch`.
2. Add crumbs `launch.before`/`launch.ok`/`launch.THROW` (already via SafeLaunch) around every external intent start (share, picker, settings, browser).
3. Wrap CameraX `bindToLifecycle` in try/catch Throwable (already done) — confirm no throw escapes to crash the process.
4. Verify ProGuard keeps `androidx.activity.result.**` (present) and `androidx.camera.**` (present).
**Dependencies:** QF-005
**Regression risk:** Medium.
**Tests required:** Physical-device test (user's vivo V2543 / API 36 if available; otherwise any API 34+ device): tap Scan, picker, import image/files, share — verify no home exit; crumbs show `launch.ok` not `launch.THROW`.
**Acceptance criteria:** Zero unexplained home exits; every external launch either succeeds or shows an in-app message (never kills the process).

### P0-3. Confirm delete-all-pages behavior is safe, add confirmation
**Finding IDs:** QF-002  
**Files:** `ui/PdfViewModel.kt:748-793` (`editPagesWithEdits`), `ui/screens/PdfDetailScreen.kt:609-621` (Save button)  
**Minimal change:** Before `editPagesWithEdits` when `deleted` covers every page in `order`, show a confirmation dialog ("سيتم حذف جميع الصفحات — متابع؟"). If confirmed, either (a) produce a single blank/placeholder page, or (b) refuse with a clear notice rather than a require() throw.  
**Dependencies:** QF-002
**Regression risk:** Low.
**Tests required:** Unit/instrumentation: delete all pages → save → assert app does not crash and shows a clear result.
**Acceptance criteria:** No crash on delete-all-save; user gets a clear confirmation or refusal.

### P0-4. 50MP OOM verification on physical device
**Finding IDs:** QF-006  
**Files:** `ui/screens/ReviewScreen.kt`, `ui/PdfViewModel.kt`, `pdf/PdfExporter.kt`, `QirtasApp.kt`  
**Minimal change:** None to code — verification only. If a 50MP device is unavailable, document the limitation and keep `largeHeap` + 3000-px cap.  
**Dependencies:** QF-006
**Regression risk:** None (verification only).
**Tests required:** Physical 50MP device: capture multi-page → review (crop+filter) → export PDF; observe crumbs `trimMemory` heap lines; assert no OOM.
**Acceptance criteria:** Heap stays under ~400 MB of 512 MB cap during review+export of 50MP captures.

---

## P1 — Major reliability and performance problems

### P1-1. Cold-start viewer "not found" fix
**Finding IDs:** QF-003  
**Files:** `ui/screens/PageViewerScreen.kt:112-134`  
**Minimal change:** In `LaunchedEffect(pdfId)`, if `record == null`, call `viewModel.refresh()` (or read DAO directly via a new suspended lookup) and retry once; keep showing placeholder until loaded.  
**Dependencies:** QF-003
**Regression risk:** Low.
**Tests required:** Cold-start launch into viewer route (open-with/share intent); assert page renders.
**Acceptance criteria:** Viewer never shows "not found" for a PDF that exists in the library.

### P1-2. Thumbnail cache thrash — per-screen partition or larger cap
**Finding IDs:** QF-007  
**Files:** `ui/PdfViewModel.kt:251-267`, `pdf/LargeFile.kt:35`  
**Minimal change:** Raise `THUMBNAIL_CACHE_MAX_ENTRIES` from 16 to 48, keyed already by (id, page, dpi). Add per-screen clearing (FilesScreen clears its own keys on detach).  
**Dependencies:** QF-007
**Regression risk:** Low (more RAM for thumbnails; bounded by 48 × ~3.6 MB at 96 dpi ≈ 172 MB worst case — acceptable on 2 GB+ devices; monitor via crumbs).
**Tests required:** Scroll a large library grid then open a PDF detail then return; assert no visible reload flash / no OOM in crumbs.
**Acceptance criteria:** No repeated re-render of the same thumbnail within a session; heap stable.

### P1-3. Dialog bitmap disposal audit
**Finding IDs:** QF-004  
**Files:** `ui/screens/PdfDetailScreen.kt:1013-1034` (DrawDialog), `ui/screens/ReviewScreen.kt:162-174`, `ui/screens/SignatureLibraryDialog.kt`, `ui/screens/QuickPreviewDialog.kt`  
**Minimal change:** Verify every dialog that holds a bitmap recycles it in `DisposableEffect` onDispose and on dismissal; add missing disposals.  
**Dependencies:** QF-004
**Regression risk:** Low.
**Tests required:** Open/close draw dialog, signature dialog, quick preview repeatedly; assert heap growth flat in crumbs.
**Acceptance criteria:** No bitmap leak across dialog open/close cycles.

### P1-4. ReviewScreen: release `original` after warp commits (optional memory trim)
**Finding IDs:** QF-008  
**Files:** `ui/screens/ReviewScreen.kt:271-300` (`rewarp`)  
**Minimal change:** In `rewarp` Main-thread commit, if `original !== w` and before/after compare is not needed for the current flow, recycle `original` and set `original = null`. Keep if compare UI depends on it.  
**Dependencies:** QF-008
**Regression risk:** Medium (before/after compare needs `original`). Defer if compare is required.
**Tests required:** Memory profiling during filter sessions.
**Acceptance criteria:** Native heap stable during consecutive refilters.

### P1-5. PDF render: cache PDDocument per file during multi-page sessions
**Finding IDs:** QF-009  
**Files:** `pdf/PdfTools.kt:40-49`  
**Minimal change:** Add a small LRU of open `PDDocument` handles keyed by file, invalidated after any edit/save/compress; use in `renderThumbnail`-heavy paths (grid/viewer). Close handles in `MemoryPressure.releaseAll()`.  
**Dependencies:** QF-009, QF-007
**Regression risk:** Medium (file handles + PdfBox memory; must close on edit/save).
**Tests required:** Render a 50-page PDF grid; assert no file-descriptor leak; crumbs heap stable.
**Acceptance criteria:** Grid rendering of large PDFs faster; no FD leak.

---

## P2 — UI/UX and usability improvements

### P2-1. Language-at-first-launch diagnosis (Arabic default but English seen)
**Finding IDs:** QF-016  
**Files:** `LanguageManager.kt`, `QirtasApp.kt:22`, `MainActivity.kt:114`  
**Minimal change:** Add crumbs mark of resolved language tag at `QirtasApp.onCreate` and at each Activity `attachBaseContext`; add a debug-only first-run language override for testing.  
**Dependencies:** QF-016
**Regression risk:** Low.
**Tests required:** Fresh install on Arabic-locale device → assert UI Arabic; fresh install on English-locale device → assert UI Arabic (default) unless user previously chose English.
**Acceptance criteria:** First launch is Arabic on any device locale; crumbs log confirms tag resolution.

### P2-2. DocumentScreen JPG export: bound decode to 3000 px
**Finding IDs:** QF-018  
**Files:** `ui/screens/DocumentScreen.kt:232`  
**Minimal change:** `viewModel.loadBitmap(viewModel.pageFile(p), maxSide = 3000)` for JPG export rows.  
**Dependencies:** QF-018
**Regression risk:** Medium (JPG export quality capped at 3000 px — document as acceptable).
**Tests required:** Export a 12MP+ scan as JPG; assert output readable and no OOM.
**Acceptance criteria:** JPG export does not OOM on high-res pages; output quality acceptable.

### P2-3. Confirm "To Word" / "Add page" zero references (already removed)
**Finding IDs:** QF-022  
**Files:** `ui/screens/*`  
**Minimal change:** Grep the tree for "to_word", "add_page", "To Word", "Add page"; assert zero hits outside comments/docs.  
**Dependencies:** QF-022
**Regression risk:** None.
**Tests required:** grep + compile.
**Acceptance criteria:** Zero references to removed actions.

### P2-4. Add fix-marker guard in CI
**Finding IDs:** QF-027  
**Files:** CI workflow, `fix-ledger.md` (if created), code comments with P0-1…P0-8 markers  
**Minimal change:** Add a CI step that greps for the 7 fix-marker comments and fails if any is missing.  
**Dependencies:** QF-027
**Regression risk:** None.
**Tests required:** CI run passes with markers present; fails (intentionally) when one is removed.
**Acceptance criteria:** CI enforces fix-marker presence.

### P2-5. Pin OCR model downloads; fail build if missing
**Finding IDs:** QF-028  
**Files:** `scripts/download-models.sh`, `.github/workflows/build-apk.yml:58-59`  
**Minimal change:** Pin model URLs + SHA-256 hashes in the download script; `set -e` so a failed download fails the build; assert `assets/ocr/*` and `assets/tessdata/*` exist post-download.  
**Dependencies:** QF-028
**Regression risk:** Low.
**Tests required:** CI build with network; assert OCR assets present in APK.
**Acceptance criteria:** Every release APK ships complete OCR models; build fails if download fails.

---

## P3 — Secondary optimizations and technical debt

### P3-1. Remove `largeHeap="true"` after memory fixes verified
**Finding IDs:** QF-026  
**Files:** `AndroidManifest.xml:40`  
**Minimal change:** Remove `android:largeHeap="true"` once QF-004/006/007 verified on-device.  
**Dependencies:** QF-006, QF-007
**Regression risk:** Medium (removes safety net). Defer until on-device verification complete.
**Tests required:** Full memory test suite on a 512 MB-heap device.
**Acceptance criteria:** No OOM without largeHeap.

### P3-2. Add Compose UI tests for critical flows
**Finding IDs:** QF-021  
**Files:** `app/src/androidTest/` (new)  
**Minimal change:** Add Compose tests: (a) camera capture → review → done returns to scans; (b) PDF detail → reorder/rotate/delete → save → new file; (c) viewer open page → zoom → back.  
**Dependencies:** QF-021
**Regression risk:** None (additive).
**Tests required:** Run on emulator + physical device.
**Acceptance criteria:** Green UI tests for core flows before each release.

### P3-3. Persist PDF working state across process death
**Finding IDs:** QF-019  
**Files:** `ui/screens/PdfDetailScreen.kt:186-198`  
**Minimal change:** Save `order`/`rotations`/`deleted`/`editedPages` to cacheDir JSON on every mutation; restore on `pdfId` LaunchedEffect if `rememberSaveable` is empty.  
**Dependencies:** QF-019
**Regression risk:** Medium (new write path).
**Tests required:** Edit a PDF, kill process, reopen → working state restored.
**Acceptance criteria:** Unsaved PDF edits survive process death.

### P3-4. Review workbench state persistence
**Finding IDs:** QF-020  
**Files:** `ui/ScannerViewModel.kt:296-300`  
**Minimal change:** Persist `reviewCorners`/`reviewPreset`/`reviewControls` to the page record in Room on Review Done; reload on re-edit.  
**Dependencies:** QF-020
**Regression risk:** Low.
**Tests required:** Re-edit a page → corners/preset restored.
**Acceptance criteria:** Page re-edit restores previous crop/preset.

### P3-5. `ExpensesScreen` audit (not reviewed this pass)
**Finding IDs:** QF-025  
**Files:** `ui/screens/ExpensesScreen.kt`  
**Minimal change:** Include in next audit pass; verify all buttons functional, no dead actions.  
**Dependencies:** QF-025
**Regression risk:** Low.

---

## Definition of done for remediation
- P0 tasks: all verified on physical device; zero unexplained crashes; 102-page PDF fully usable.
- P1 tasks: no memory leaks across dialogs; viewer cold-start reliable; thumbnail thrash eliminated.
- P2/P3: addressed as time permits; none block a release.

**Note:** Per the audit mandate, no source file is modified in this phase. Implementation begins only after explicit authorization, one P0 task at a time, reconciled through the same lane that produced this roadmap.
