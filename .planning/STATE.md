---
gsd_state_version: 1.0
milestone: v1.0
milestone_name: milestone
current_phase: 04
current_phase_name: Image & Object Editing
status: executing
stopped_at: Phase 03 complete, transitioned to Phase 04
last_updated: "2026-12-03T15:06:00Z"
last_activity: 2026-12-03
last_activity_desc: Phase 03 UAT passed 8/8, transitioned to Phase 04
progress:
  total_phases: 4
  completed_phases: 4
  total_plans: 34
  completed_plans: 34
state_head: 9fad27d4f64d15d75513ecd8d886ed05db0c487d
---

# Project State

## Project Reference

See: .planning/PROJECT.md (updated 2026-11-30)

**Core value:** Editing existing PDF content must actually work — true content editing inside PDFs, not annotation.
**Current focus:** Phase 04 — image-object-editing

## Current Position

Phase: 04 — Image & Object Editing
Plan: Not started
Status: Ready to execute
Last activity: 2026-12-03 — Phase 03 on-device UAT passed 8/8, transitioned to Phase 04

Progress: [██████████] 100% - Phases 1, 01.1, 2, 3 complete

## Performance Metrics

**Velocity:**

- Total plans completed: 27
- Average duration: —
- Total execution time: — hours

**By Phase:**

| Phase | Plans | Total | Avg/Plan |
|-------|-------|-------|----------|
| 01 | 14 | - | - |
| 01.1 | 8 | - | - |
| 02 | 5 | - | - |

**Recent Trend:**

- Last 5 plans: —
- Trend: —

*Updated after each plan completion*
**Per-Plan Metrics:**

| Plan | Duration | Tasks | Files |
|------|----------|-------|-------|
| Phase 1 P01-01 | 0 | 3 tasks | 22 files |
| Phase 1 P01-02 | 0 | 3 tasks | 13 files |
| Phase 1 P01-03 | 0 | 3 tasks | 12 files |
| Phase quick-01 P01 | 3min | 3 tasks | 2 files |
| Phase 02 Pgap-closure | 1800 | 3 tasks | 4 files |
| Phase 03 P01 | 4200 | 3 tasks | 27 files |
| Phase 03-text-editing-mvp P02 | 3600 | 3 tasks | 25 files |
| Phase 03 P03 | 5400 | 3 tasks | 15 files |
| Phase 02 P04 | 35min | 3 tasks | 1 files |

## Accumulated Context

### Decisions

Decisions are logged in PROJECT.md Key Decisions table.
Recent decisions affecting current work:

- 2026-10-17: Project mode = Vertical MVP (mvp); 5 phases derived from research SUMMARY.md ordering (viewer → selection → text → image → save)
- 2026-10-17: FALLBACK category added (subset fonts, fragmented runs) — mapped to Phase 3 with degraded-mode requirement FALLBACK-02
- 2026-10-17: Use the pdfiumandroid suspend API (PdfiumCoreKt/PdfDocumentKt/PdfPageKt) so threading confinement is library-enforced rather than reimplemented in pdfcore
- 2026-10-17: Tracer test document (app/src/main/assets/sample.pdf) is generated deterministically by tools/gen_sample_pdf.py, not a committed opaque binary
- 2026-10-17: ViewModels stay Android-framework-free (plain ViewModel + RecentsStore interface + String URIs) so they are JVM-testable without Robolectric
- 2026-10-17: Navigation uses a replay=0 SharedFlow event rather than state-derived navigation, so returning to Home does not re-navigate to the viewer
- 2026-10-17: PdfViewportTransform is pure/`android.graphics`-free in pdfcore so Phase 2 hit-testing reuses it verbatim; page layout is driven by `renderedSize` (rotation-aware)
- 2026-10-17: Zoom clamped to [1f, 5f] and quantized to Z_00_SCALE_BUCKETS; pinch live-scales the cached bitmap and re-renders only after a 250 ms settle
- 2026-11-03: A selection tap is detected on finger LIFT (unconsumed, single pointer, under the long-press timeout, within touch slop) rather than on pointer-down; the page slot's geometry is remembered with the document handle key and refetched on handle change
- 2026-11-03: Only extraction and `groupBlocks` leave Main in the ViewModel — the layout LRU, per-page states and job map are Main-confined, and extraction is never started from Read mode
- [Phase 02]: JNI module uses byte-array font loading instead of file descriptors for testability
- [Phase 02]: Content resolver provider injected for testability; editing engine only initializes when provider present
- [Phase 02]: Tracer uses Path A only (FPDFText_SetText) with objectIndex=0 stub; Path B and proper charIndex→objectIndex mapping deferred to Plan 03-02
- [Phase 02]: Editor panel uses defaults for keyboardOptions/keyboardActions (Compose 1.12 API)
- [Phase 02]: Command stack uses per-commit granularity with EditCommand.inverse() for undo/redo
- [Phase 02]: Targeted cache invalidation via PageBitmapCache.invalidatePage() + ThumbnailCache.invalidate()
- [Phase 02]: Reselection via SelectionOverlay.reselectEditedLine() using baselineRect center hit-test
- [Phase 02]: PdfEditModule lazy native load via double-checked locking
- [Phase 02]: Modifier.semantics { contentDescription } with pre-resolved string (Modifier.contentDescription unavailable)
- [Phase 03]: JNI replaceTextObject accepts FontHandle instead of fontName string for bundled font reuse
- [Phase 03]: Font fallback analysis runs on every keystroke in updateEditorState for live feedback
- [Phase 03]: Subset fonts (^[A-Z]{6}\+) always trigger bundled Liberation fallback for safety
- [Phase 03]: Standard 14 fonts keep original only for WinAnsi chars; non-WinAnsi to Liberation
- [Phase 03]: Unsupported chars (outside U+0020..U+024F) disable Apply with specific notice
- [Phase 03]: findObjectIndexForCharIndex runs in coroutine (suspend) for JNI calls
- [Phase 03]: Font cache keyed by Liberation variant name (e.g., LiberationSerifBoldItalic)
- [Phase 03]: SIL OFL 1.1 license added to AboutScreen open-source notices
- [Phase 03]: Cross-fade re-render: old bitmap cross-fades to new (200ms FastOutSlowInEasing), no white flash
- [Phase 03]: Safe reopen: new doc verified (pageCount>0, can render page 0) before closing old doc
- [Phase 03]: Failure handling: failed save/reopen keeps old doc, emits EditFailed snackbar, editor retains draft, stacks unchanged
- [Phase 03]: Rotation survival: all edit state (draft, caret, stacks, selection) in ViewModel StateFlows
- [Phase 03]: Double-tap: hit-test verifies tap on same selected line (blockId or charIndex range) in Edit mode
- [Phase 03]: Non-editable lines: disabled Edit action with snackbar 'This text can't be edited: vertical or right-to-left text'
- [Phase 03]: BackHandler precedence: editor → selection → edit mode → viewer (enabled only in Edit mode)
- [Phase 03]: Targeted cache invalidation: bitmap (all buckets), thumbnail, text layout for edited page only
- [Phase 03]: Reselection fallback: exact hit-test → nearest line by vertical distance → clear selection
- [Phase 03]: Command stack rollback on failure: popAndExecute snapshots and restores stacks on exception
- [Phase 03]: KeyboardOptions: Done action, Sentences capitalization, focusRequester on panel appear
- [Phase 03]: String resources: all editor strings externalized, no hardcoded text
- [Phase 03]: Bold/italic are synthetic styling on the line's own text object (fill+stroke, 0.21 matrix shear) so the PDF's embedded font survives; a size change recreates the object with its own embedded font
- [Phase 03]: EditCommand stores the style delta (boldDelta/italicDelta) so undo replays the opposite operation instead of rewriting the original text
- [Phase 03]: UAT 8/8 pass on device — text editing, undo/redo, subset fallback, rotation, 360 dp bar and double-tap all confirmed
- [Phase ?]: Use AGP-supported -Pandroid.testInstrumentationRunnerArguments.class filter instead of unsupported --tests
- [Phase ?]: Bracket PDFium glyph ink boxes against manifest origins instead of raw rect equality
- [Phase ?]: Treat sidecar charRange as an inclusive window and trim trailing PDFium separators
- [Phase ?]: Assert table.pdf cells as merged manifest rows because PDFium synthesises a gutter separator

### Pending Todos

None yet.

### Blockers/Concerns

- pdfiumandroid 3.0.4-alpha01 is alpha — MEDIUM stability risk; pin exact version (research flag)
- Content-stream regeneration strategy (minimal diff vs full) unresolved — Phase 3/5 deep research needed
- 01-01 on-device verification outstanding (no emulator this session): render page 1 of sample.pdf, rotate, no main-thread PDFium call, PdfHandleRegistry.openCount == 0 after disposal
- 01-02 on-device verification outstanding: SAF pick → viewer, recents survive relaunch, corrupt/encrypted/revoked degrade without crashing
- 01-03 on-device verification outstanding: 100+ page scroll/memory bound, pinch-zoom/pan survive rotation, double-tap fit-width ⇄ 2×, no StrictMode PDFium-on-main violations, intrinsic /Rotate layout

### Quick Tasks Completed

| # | Description | Date | Commit | Directory |
|---|-------------|------|--------|-----------|
| 261022-fub | Redesign About and Support screens with grouped M3 cards (Fossify/PixelPlayer patterns); Support platforms = GitHub Sponsors / Buy Me a Coffee / PayPal / Crypto; filled GitHub URLs | 2026-10-22 | 2e18bb8 | [261022-fub-redesign-about-and-support-donate-screen](./quick/261022-fub-redesign-about-and-support-donate-screen/) |
| 261022-hyn | Fix Open PDF button contrast in all themes (opaque primary/onPrimary at button level only) and keep Settings switch toggles inside viewport (weight(1f) labels); Color.kt/Theme.kt untouched | 2026-10-22 | 003a334, e1d7490 | [261022-hyn-fix-open-pdf-fab-contrast-theme-bug-and-](./quick/261022-hyn-fix-open-pdf-fab-contrast-theme-bug-and-/) |
| 261022-jcc | Fix predictive back gesture flicker on About/Support/Settings (explicit M3 slide+fade NavHost transitions replacing default cross-fade) | 2026-10-22 | 3b81327 | [261022-jcc-fix-predictive-back-gesture-flicker-glit](./quick/261022-jcc-fix-predictive-back-gesture-flicker-glit/) |
| 261022-mcb | Bundle genuine Inter font TTF assets into res/font and activate in RedraftTypography | 2026-10-22 | ce7c92a | [261022-mcb-bundle-inter-font-ttf-and-use-in-typography](./quick/261022-mcb-bundle-inter-font-ttf-and-use-in-typography/) |
| 261022-k5s | Fix predictive back gesture flicker and window leaks via background Surface wrap and 25% pure-slide pop transitions; wrap About chips on FlowRow | 2026-10-22 | a2b5541 | [261022-k5s-fix-predictive-back-window-leaks-on-abou](./quick/261022-k5s-fix-predictive-back-window-leaks-on-abou/) |
| 261023-hb1 | Fix PDF viewer top bar overlap: page content renders behind the TopAppBar and into the status bar area in ViewerRoute | 2026-10-23 | 2e5a499 | [261023-hb1-fix-pdf-viewer-top-bar-overlap-page-cont](./quick/261023-hb1-fix-pdf-viewer-top-bar-overlap-page-cont/) |
| 261023-jlt | Add PDF intent-filter and uses-permission to AndroidManifest.xml, plus runtime storage permission request in HomeScreen.kt Compose UI | 2026-10-23 | f5c493a | [261023-jlt-fix-open-with-and-storage-permissions-fo](./quick/261023-jlt-fix-open-with-and-storage-permissions-fo/) |
| 261023-jlt | Fix Open With and storage permissions for Redraft PDF viewer | 2026-10-23 | f5c493a | [261023-jlt-fix-open-with-and-storage-permissions-fo](./quick/261023-jlt-fix-open-with-and-storage-permissions-fo/) |
| 261023-lr6 | Fix Open With Redraft never opening the PDF (intent handling, buffered event, NavHost collector) and the top bar covering the start of page 1 | 2026-10-23 | 72d9857 | [261023-lr6-apply-patch-fixes-for-1-open-with-redraf](./quick/261023-lr6-apply-patch-fixes-for-1-open-with-redraf/) |
| 261023-mt0 | Create PdfViewerViewModel in MainActivity via by viewModels so incoming PDF intents do not crash | 2026-10-23 | ed78af2 | [261023-mt0-apply-updated-redraft-fixes-patch-create](./quick/261023-mt0-apply-updated-redraft-fixes-patch-create/) |
| 11 | Add device screenshots (docs/screenshots) and wire them into README Screenshots section | 2026-10-23 | 2a4d708 | — |
| 261130-gc1 | Fix first tap in Edit mode being silently dropped while page text extraction is still loading: await the extraction instead of a 1s cap, and show the PageTextNotReady hint once per visit | 2026-11-30 | — | [261130-gc1-fix-first-tap-in-edit-mode-being-silentl](./quick/261130-gc1-fix-first-tap-in-edit-mode-being-silentl/) |

### Roadmap Evolution

- Phase 01.1 inserted after Phase 1: UI, Settings & Release Prep (URGENT)

## Deferred Items

| Category | Item | Status | Deferred At |
|----------|------|--------|-------------|
| VIEWER-06 (Phase 1 wiring) | The page's `/Rotate` never reaches `PdfViewportTransform`: `PdfDocumentHandle.pageSize` stores PDFium's `getPageRotation()` — an **index 0..3**, not degrees — in a field named `rotationDegrees`, so `normalizeRotation` collapses it to 0 and the 90/270 arms of the transform are unreachable in production (`pdfcore/src/main/kotlin/com/redraft/pdfcore/PdfDocumentHandle.kt:50`). No Phase-1 user-visible impact (PDFium's width/height are already rotated, so pages display correctly); it lands on Phase 2's hit-testing. **Fix it at the source** and do NOT swap the dimensions twice — a naive "1 -> 90" would double-swap. | Deferred to Phase 2 — recorded in ROADMAP.md's Phase 2 section ("Carried from Phase 1") | 2026-10-20 (phase 01 re-verification) |
| 261111-ptx | Fix Phase 3 text editing: reachable Edit-text action, docked editor panel, engine wiring, real native PDFium build and bounds+text object matching | 2026-11-11 | 8a780ba, 4d2dc2c, e890361 | [261111-ptx-phase3-text-editing-fixes](./quick/261111-ptx-phase3-text-editing-fixes/) |

## Session Continuity

Last session: 2026-12-03T15:06:00Z
Stopped at: Phase 03 verified on device (UAT 8/8), Phase 04 not started
Resume file: .planning/phases/03-text-editing-mvp/03-UAT.md
