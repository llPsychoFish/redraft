# Redraft

An Android PDF editor that performs **true content editing** — changing existing text and
images inside a PDF — rather than just annotating it. Pages are rendered through PDFium
(via NDK/JNI) and edited at the page-object level, regenerating the content stream on save.

> **Status: Phase 3 Text Editing MVP implemented (gap-closure builds installed).** Redraft opens,
> renders, zooms, pans and navigates documents, with a branded theme, Settings and About/Support.
> Phase 2 (selection & hit-testing) and Phase 3 (inline text editing with undo/redo, font-subset
> fallback, and a 360 dp Edit-mode top bar) are implemented. Phase 4 (image/object editing) and
> Phase 5 (save & hardening) remain planned. See `AGENTS.md` / `.planning/` for the full decision
> and verification record.

---

## What it does today

| | |
|---|---|
| **Open** | Any PDF through the Storage Access Framework, with the permission persisted so it reopens without the picker |
| **Recents** | An MRU list of recently opened files, deduped, capped at 10, persisted in DataStore |
| **Render** | Lazy paging through PDFium — only the visible pages are composed and rendered |
| **Zoom** | Pinch-to-zoom that zooms the page *in place*, under your fingers, with the content re-anchored on the pinch focal point every frame |
| **Pan** | A zoomed page pans sideways to either end; one-finger horizontal drags pan, vertical drags page |
| **Navigate** | A page overview — a lazy grid of page thumbnails — so you can see the shape of a document and jump to any page |
| **Survive rotation** | Zoom, pan and scroll position all survive a rotation or a configuration change |
| **Degrade gracefully** | Corrupt, password-protected and inaccessible files produce a readable error and return you to Home — no crash, no blank viewer |
| **Stay bounded** | A byte-sized LRU bitmap cache with reference-counted recycling. Measured flat at ~115 MB total / ~21 MB of bitmaps while scrolling a 120-page document |
| **Stay off the main thread** | Every PDFium call is guarded by an assertion; StrictMode is on in debug builds and reports nothing |
| **Edit text (Phase 3)** | Tap a line in Edit mode → docked editor → Apply. Edits the PDF's existing text objects in place via a custom JNI module (`FPDFText_SetText`), with remove+insert replacement when the font cannot encode the new text, live font-subset fallback notices, and Undo/Redo via a per-commit command stack |
| **Re-render after edit** | Only the edited page's caches are invalidated; the edited page is re-rendered once and published atomically with its render version (no grey flash / double render). Undo/redo share the same publish path |
| **Fit at 360 dp** | Edit-mode top bar keeps Back, title, page counter, Undo, Redo, Edit-text and pencil visible; Fit width / Page overview move into an overflow menu |

### What it does *not* do yet

Image/object editing (move, resize, replace) and a dedicated save-as flow. Those are Phases 4 and 5.
Paragraph reflow, new text-block insertion, cross-page copy-paste, OCR and vertical/RTL editing are
deferred beyond v1. Text editing is JVM/native-tested; device verification of every phone checklist
is still pending (see the phase 03 SUMMARY files).

---

## Screenshots

Captured on a phone, not mocked up: `adb exec-out screencap -p > docs/screenshots/<name>.png`,
720 × 1600, no staging beyond opening a real PDF.

| Home — no recents yet | Viewer | Settings |
|---|---|---|
| <img src="docs/screenshots/home.png" width="240" alt="Home screen: no recent PDFs yet, with the Open PDF button"> | <img src="docs/screenshots/viewer.png" width="240" alt="Viewer: page 2 of 3 of a document, with the page counter and overview button in the bar"> | <img src="docs/screenshots/settings.png" width="240" alt="Settings: appearance, viewer and storage sections"> |

| Home — light theme, with a recent file | Settings — light theme |
|---|---|
| <img src="docs/screenshots/light_home.png" width="240" alt="Home screen in the light theme, one recent file listed"> | <img src="docs/screenshots/light_settings.png" width="240" alt="Settings in the light theme"> |

To refresh one, open the app to the screen you want and run the `adb exec-out screencap` line
above with the name it already has, so the links here keep working.

---

## Tech stack

| | |
|---|---|
| Language | Kotlin 2.4.20 |
| UI | Jetpack Compose (BOM 2026.09.00), Material 3 |
| Typography | Inter font (TTF, bundled) |
| PDF engine | [pdfiumandroid](https://github.com/johngray1965/PdfiumAndroidKt) 3.0.4-alpha01 (PDFium via NDK/JNI) |
| Native editing | Custom CMake/JNI module linking the AAR's `libpdfium.so` — text-object mutation, font loading, content-stream regeneration |
| Bundled fonts | Liberation Serif/Sans/Mono (SIL OFL 1.1) for subset-font fallback |
| Build | AGP 9.4.0, Gradle 9.6.0, JDK 17 toolchain |
| Platform | minSdk 26, targetSdk 37, ABIs `arm64-v8a` + `x86_64` |
| Async | Coroutines 1.9.0, DataStore Preferences 1.2.1, Navigation Compose 2.10.2 |
| Tests | JUnit 4 — 100+ unit tests plus native host tests (`tools/native-host-test`), no Robolectric (the logic is kept Android-free) |

Three parts: `app` (UI, state, navigation, plus the JNI editing module under `src/main/cpp/pdfedit`),
`pdfcore` (the PDFium wrapper, the coordinate transform, the hit-test and selection logic), and
`tools/native-host-test` (a host-side harness that exercises the native editing engine against
real PDF fixtures). The split keeps the native engine out of the UI module and makes the pure
logic unit-testable on the JVM.

---

## Getting started

### Requirements

- **JDK 17** (the `pdfcore` module pins `jvmToolchain(17)`)
- Android SDK with **compileSdk 37**
- The Gradle wrapper handles the rest — no local Gradle install needed
- A device or emulator on API 26+ (x86_64 for the emulator)

### Build and test

```bash
./gradlew :app:assembleDebug          # build the APK (includes the CMake/JNI editing module)
./gradlew :app:testDebugUnitTest       # run the JVM unit tests
./gradlew :pdfcore:test               # run the pure pdfcore geometry / hit-test tests
cd tools/native-host-test && ./run_host_tests.sh   # exercise the native edit engine against PDF fixtures
```

The debug APK lands in `app/build/outputs/apk/debug/app-debug.apk`.

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Release build

```bash
./gradlew :app:assembleRelease
```

The APK lands in `app/build/outputs/apk/release/`. R8 shrinking is on, and its keep rules for
the PDFium JNI binding live in `app/proguard-rules.pro`; the mapping file is written to
`app/build/outputs/mapping/release/mapping.txt` — **keep it**, it is the only way to read a
release stack trace.

Signing material is never committed. The build reads these keys from `local.properties` (or the
same names in the environment), and simply produces an **unsigned** APK when they are absent:

```properties
RELEASE_STORE_FILE=/absolute/path/to/redraft-release.jks
RELEASE_STORE_PASSWORD=...
RELEASE_KEY_ALIAS=redraft
RELEASE_KEY_PASSWORD=...
```

The keystore must be backed up in **two places** before the first upload: a lost key cannot be
replaced, and a replacement key blocks every future update to installed users.

> `applicationId` is still `com.redraft`. It must be settled before the first publish, because
> changing it afterwards ships a different app (see the TODO in `app/build.gradle.kts`).

### Sample document

`app/src/main/assets/sample.pdf` is generated deterministically — it is not an opaque committed
binary:

```bash
python3 tools/gen_sample_pdf.py
```

---

## Project structure

```
redraft/
├─ app/                                    # UI, state, navigation
│  └─ src/main/kotlin/com/redraft/
│     ├─ MainActivity.kt                   # single activity, edge-to-edge, StrictMode in debug
│     ├─ ui/
│     │  ├─ home/                          # the recents list
│     │  ├─ nav/                           # the NavHost and the routes
│     │  ├─ viewer/                        # the document viewer + inline editor
│     │  │  ├─ PdfViewerScreen.kt          #   the list, the gesture handlers, the item layout
│     │  │  ├─ ViewerRoute.kt              #   the top bar (Read/Edit modes), back handler
│     │  │  ├─ EditorPanel.kt              #   the docked text editor + error reporting
│     │  │  ├─ EditorPanelState.kt         #   the editor's immutable state
│     │  │  ├─ PageBitmapCache.kt          #   the byte-bounded LRU
│     │  │  ├─ BitmapRefTracker.kt         #   the two-owner reference counting
│     │  │  ├─ RenderedPage.kt             #   bitmap + bucket + render version; needsLocalRender
│     │  │  ├─ PageSizeFetchPolicy.kt      #   pure JNI-refetch gate for page geometry
│     │  │  ├─ SelectionOverlay.kt         #   selection box, caret, reselection after edit
│     │  │  └─ SinglePointerDoubleTap.kt   #   a double tap that a pinch cannot trigger
│     │  └─ overview/                      # the page overview grid
│     ├─ data/                             # SAF, the recents repository, the document handle
│     ├─ pdfedit/                          # Kotlin API + JNI bridge to the native editing engine
│     └─ PdfViewerViewModel.kt             # viewer + edit state, command stack, render publication
│  └─ src/main/cpp/pdfedit/                # CMake module: text-object mutation, fonts, save
│
├─ pdfcore/                                # the PDFium wrapper + pure logic
│  └─ src/main/kotlin/com/redraft/pdfcore/
│     ├─ PdfDocumentHandle.kt              #   a suspend handle over one document
│     ├─ PdfViewportTransform.kt           #   pure screen <-> PDF user-space math
│     ├─ PdfHandleRegistry.kt              #   the leak registry
│     └─ selection/                        #   CharBox, LineReducer, HitTest, BlockGrouping
│
├─ tools/
│  ├─ gen_sample_pdf.py                    # the deterministic sample generator
│  └─ native-host-test/                    # host-side native edit tests against real PDF fixtures
├─ CODE_REVIEW_REPORT.md                   # full bug / visual-issue audit
└─ .planning/                              # plans, roadmap and verification record (not tracked)
```

---

## Architecture notes

A few decisions that are not obvious from the code alone.

**The bitmap cache counts two owners, not one.** A page bitmap can be held by the cache (it is
in an LRU slot) *and* by the drawer (it is on screen). Recycling it while either still holds it
is a use-after-free that crashes the draw pass with `Canvas: trying to use a recycled bitmap`.
`BitmapRefTracker` counts both claims independently and the free is deferred by two frames,
because the frame that last drew the bitmap may still be in flight on the render thread.

**The gesture math is pure and lives outside the composable.** `ZoomGestureMath` and
`ZoomAnchor` contain no Android and no Compose imports, so the rules that decide how a pinch
behaves are unit-testable on the JVM. The same pattern is used for `PdfViewportTransform` in
`pdfcore`, which Phase 2 reuses verbatim for hit-testing.

**The pinch is a hand-rolled multi-touch handler, not `detectTransformGestures`.** The
LazyColumn's own scroll detector is innermost in the pointer dispatch order, so it receives the
second pointer-down first and swallows it — `detectTransformGestures` never sees two pointers
and pinch-zoom silently does nothing. The handler inspects `event.changes` itself: one pointer
means the events are left *unconsumed* so the list keeps scrolling, two or more means it takes
over.

**The zoom is a transform over a page, not a re-layout of the page.** The page's slot follows
the live zoom, so the drawn page always exactly fills its slot, and the bitmap is scaled by a
single factor on both axes — an unequal pair is exactly the aspect-ratio stretch the UAT caught
during development.

**Only an explicit command may move the list.** The ViewModel holds a *mirror* of the scroll
position, and a one-shot, token-stamped `ScrollCommand` for actually moving it. A mirror must
never drive the list: during a fling the mirror is a frame behind, and restoring from it cancels
the fling. (That bug cost three plans to find — the symptom was "a hard flick only moves one
page".)

---

## Roadmap

| Phase | Name | Status |
|---|---|---|
| 1 | Foundation & Viewer | **Done** — 14/14 plans, UAT 19/19, verification passed |
| 01.1 | UI, Settings & Release Prep | **Done** — v0.1.0: brand theme, Settings, About/Support, adaptive icon, signed-release configuration |
| 01.2 | Polish & Performance | **Done** — v0.1.2: navigation transition fix, dark mode contrast, Inter font bundled |
| 2 | Selection & Hit-Testing | **Done** — taps reliably select the object you meant; selection overlays draw only on the owning page; zoomed taps work correctly |
| 3 | Text Editing MVP | **Implemented** — 7 plans: inline editor, JNI text mutation, font-subset fallback, undo/redo, 4 gap-closure fixes (first-Apply render order, hit-test tie-break, Apply timing + geometry refetch, 360 dp top bar). Phone checklists pending — phase not formally closed |
| 4 | Image & Object Editing | Planned — select, move, resize, delete, replace |
| 5 | Save & Hardening | Planned — dedicated save-as flow |

The full plan, requirement and decision history lives in `.planning/`. A full audit of remaining
bugs and visual issues lives in `CODE_REVIEW_REPORT.md`.

---

## Recent improvements

- **Phase 3 text editing** (7 plans): docked inline editor, real PDFium text-object editing via a custom JNI module, font-subset detection with bundled Liberation fallback, per-commit undo/redo, targeted cache invalidation and single-render publication (no grey flash), and a 360 dp Edit-mode top bar.
- **Gap-closure fixes**: first-Apply new pixels appear immediately (store bitmap before bumping render version); hit-test ranks by height-normalized vertical distance so a heading is not stolen by a wider subtitle; Apply emits per-step timings and skips geometry refetch for unedited pages; the editor rect is expanded so edge text objects are matched reliably.
- **Navigation transitions**: Fixed back-gesture glitch where screens overlapped and jumped. `popExitTransition` slides out to the right, transition durations reduced 300 ms → 250 ms.
- **Dark/AMOLED contrast**: About screen body text uses `onSurface`, feature chips use `primaryContainer`/`onPrimaryContainer`, the Support button uses `primary`/`onPrimary` — readable in Light, Dark and AMOLED.
- **Typography**: Genuine Inter TTF fonts bundled via `res/font/` and wired into `RedraftTypography`.
- **Phase 2 selection & hit-testing**: Taps reliably select the intended object; overlays draw only on the page that owns the selection.

---

## Known issues

- **Page rotation does not reach the coordinate transform.** `PdfDocumentHandle.pageSize` stores
  PDFium's `getPageRotation()` — an *index* 0..3, not degrees — in a field named
  `rotationDegrees`, so `PdfViewportTransform` collapses it to 0 and its 90/270 arms are
  unreachable. There is no Phase 1 user-visible impact (PDFium's width and height are already
  rotated, so pages display correctly), but it lands directly on Phase 2's hit-testing. Fix it at
  the source, and do **not** swap the dimensions twice.
- **Scrolling a zoomed document janks.** About 19% of frames exceed their deadline, all of it
  UI-thread work — the GPU is fine (1 ms median). The cause is the cache budget: it is
  `maxMemory / 8` (32 MB on a 256 MB heap) while a single page bitmap is 23 MB at 3× and 64 MB
  at 5×, so a zoomed document re-renders pages instead of reusing them.
- **Encrypted and password-protected PDFs are not supported.** They fail with a readable error
  rather than opening.
- **Font subsetting.** PDFs frequently embed subset fonts containing only the characters
  already used, so new characters may have no glyph. Phase 3 handles this by replacing the whole
  line with a bundled Liberation font (with a "Font will change" notice), but only Latin text is
  covered — non-Latin scripts are intentionally out of scope for v1.
- **Phone verification pending.** The Phase 3 gap-closure plans (03-04 … 03-07) each carry a
  phone checklist that has not yet been fully recorded; see the phase 03 SUMMARY files and
  `CODE_REVIEW_REPORT.md`. Automated JVM/native tests and `assembleDebug` all pass.

---

## Development workflow

This project is developed with the GSD planning workflow (see `AGENTS.md` for the rules).
Work moves `discuss → plan → execute → verify`, and every decision is recorded:

- `.planning/PROJECT.md` — what the project is, the core value, the key decisions
- `.planning/ROADMAP.md` — the phases, their goals and their success criteria
- `.planning/STATE.md` — where the work is right now
- `.planning/phases/NN-*/` — each phase's plans, the code they produced, and its UAT record

`.planning/` is not tracked by git. `AGENTS.md` holds the project conventions, the stack
rationale and the workflow rules.

---

## License

MIT — see [LICENSE](LICENSE). The same text ships inside the app at `res/raw/licence.txt` and is
shown in Settings → About → Licence.

PDFium's own `LICENSE` carries the BSD-3-Clause text for PDFium code and the Apache 2.0 terms for
its bundled parts; `io.legere:pdfiumandroid`, Kotlin, kotlinx.coroutines and the AndroidX libraries
declare Apache 2.0 in their published Maven metadata. Settings → About lists them, with each
licence checked against the resolved artifact rather than copied from memory.
