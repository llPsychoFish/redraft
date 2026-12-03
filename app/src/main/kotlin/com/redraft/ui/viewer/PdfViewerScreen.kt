package com.redraft.ui.viewer

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.redraft.data.DocumentHandle
import com.redraft.pdfcore.PdfPageGeometry
import com.redraft.pdfcore.PdfPoint
import com.redraft.pdfcore.PdfRect
import com.redraft.pdfcore.PdfViewportTransform
import com.redraft.pdfcore.ViewportState
import com.redraft.pdfcore.selection.TextPageLayout
import com.redraft.pdfcore.selection.TapTolerance
import android.util.Log
import com.redraft.ui.MIN_ZOOM
import com.redraft.ui.PdfViewerViewModel
import com.redraft.ui.settings.SettingsViewModel
import com.redraft.ui.viewer.SelectionOverlay
import com.redraft.ui.viewer.SelectionOverlayState
import com.redraft.ui.viewer.reselectEditedLine
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.withContext

private const val DEBOUNCE_MS = 250L

@Composable
fun PdfViewerScreen(
    viewModel: PdfViewerViewModel,
    settingsViewModel: SettingsViewModel,
    onSingleTap: () -> Unit = {},
    // Space at the top that a floating app bar occupies; page 1 starts just below it.
    topContentPadding: Dp = 0.dp,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val handle by viewModel.handle.collectAsStateWithLifecycle()
    val selectionState by viewModel.selectionState.collectAsStateWithLifecycle()
    val editMode by viewModel.editMode.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()
    // The cache is OWNED by the ViewModel, not by this composition: leaving the viewer to open
    // the page overview must not throw away every rendered page, and recycling happens in
    // PdfViewerViewModel.closeDocument() when the document is actually closed (A-1, A-2).
    val cache = viewModel.pageBitmapCache

    // Apply a scroll COMMAND. This is the ONLY thing that may move the list.
    //
    // The old effect restored the position from the ViewModel's MIRROR of the
    // scroll, which is one frame behind the list during a fling - so it
    // yanked the list back and cancelled the fling, and a hard flick could
    // only ever move one page.
    //
    // The gesture guard defers a command that arrives while a pinch is
    // running: the focal anchoring owns the scroll position then. The effect
    // re-runs when the gesture flag clears, so the command is applied after.
    //
    // A command is applied EXACTLY once and then consumed. A LaunchedEffect
    // body re-runs on every re-composition, so a command that was never
    // cleared would be re-applied whenever the viewer is rebuilt - a rotation,
    // or a return from the page overview - overriding the saveable list state
    // and dropping the reader back to the commanded page.
    //
    // The order matters: apply FIRST, consume AFTERWARDS. If the effect is
    // cancelled between the two, the command survives and is applied later -
    // losing a jump is worse than applying one twice.
    LaunchedEffect(uiState.scrollCommand, uiState.gestureActive) {
        val command = uiState.scrollCommand ?: return@LaunchedEffect
        if (uiState.gestureActive) return@LaunchedEffect
        if (command.pageIndex !in 0 until uiState.pageCount) return@LaunchedEffect
        listState.scrollToItem(command.pageIndex, command.offsetPx)
        viewModel.onScrollCommandConsumed(command.token)
    }

    // Mirror the scroll position into the ViewModel. This is a MIRROR, not a
    // command: nothing may move the list based on it.
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (index, offset) -> viewModel.onScroll(index, offset) }
    }

    // Report the pages that are on screen (D-28): the ViewModel cancels the
    // extraction of a page that left the viewport and evicts its cached
    // layout.  The selected page keeps its layout so the overlay survives.
    LaunchedEffect(listState) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.index }.toSet() }
            .collect { visible -> viewModel.onVisiblePagesChanged(visible) }
    }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize(),
    ) {
        val density = LocalDensity.current
        val viewportWidthPx = with(density) { maxWidth.toPx() }.roundToInt()
        // The width the gesture handlers clamp against, held in a State and read at
        // USE time. The pointer blocks are keyed so Compose never restarts them, so
        // they must not capture this value (01.1-REVIEW W-01).
        val currentViewportWidthPx = rememberUpdatedState(viewportWidthPx)

        // How far a tap may miss a line's box and still select it. The reader's finger
        // is a constant PHYSICAL size, and neither the ViewModel nor pdfcore has a
        // display density, so dp becomes pixels exactly here.
        val tapTolerance = remember(density) {
            with(density) {
                TapTolerance(horizontalPx = 8.dp.toPx(), minLineHeightPx = 32.dp.toPx())
            }
        }

        // RESELECTION AFTER EDIT (D-305): When text layout for the selected page changes
        // after an edit commit, reselect the edited line at the same position.
        val selection = selectionState
        val blockIdsByPageFlow = viewModel.blockIdsByPageFlow
        LaunchedEffect(selection, editMode) {
            if (selection == null || !editMode) return@LaunchedEffect
            val pageIndex = selection.pageIndex
            val baselineRect = selection.selectedLine?.rect ?: return@LaunchedEffect
            val tolerance = TapTolerance(horizontalPx = 8f, minLineHeightPx = 32f)
            
            // Observe blockIds changes for the selected page - this signals layout is ready
            snapshotFlow { blockIdsByPageFlow.value[pageIndex] }
                .distinctUntilChanged()
                .collect { blockIds: Map<Int, String>? ->
                    // Also check that the layout is actually available
                    val newLayout = viewModel.getTextLayout(pageIndex)
                    newLayout?.let {
                        val viewport = ViewportState(uiState.zoom, uiState.panX, 0f)
                        val pageSize = uiState.pageSizes.firstOrNull { it.pageIndex == pageIndex }
                        val transform = pageSize?.let {
                            val base = it.slotBaseSizePx(viewportWidthPx)
                            PdfViewportTransform(
                                pageWidthPt = it.widthPt,
                                pageHeightPt = it.heightPt,
                                rotationDegrees = it.rotationDegrees,
                                renderedWidthPx = base.widthPx,
                                renderedHeightPx = base.heightPx,
                                cropOriginX = it.cropBox.minX,
                                cropOriginY = it.cropBox.minY,
                            )
                        } ?: return@collect
                        
                        reselectEditedLine(
                            pageIndex = pageIndex,
                            baselineRect = baselineRect,
                            newLayout = newLayout,
                            viewport = viewport,
                            transform = transform,
                            tolerance = tolerance,
                            blockIdsByPage = blockIds,
                            onSelectionChange = { newState ->
                                viewModel.updateSelection(newState)
                            }
                        )
                    }
                }
        }

        if (uiState.pageCount == 0) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (uiState.error != null) {
                    Text(
                        text = uiState.error?.message.orEmpty(),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                } else {
                    CircularProgressIndicator()
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .zoomInput(viewModel, listState, currentViewportWidthPx)
                    .singlePointerDoubleTap(onSingleTap = onSingleTap) {
                        // In Edit mode a double tap belongs to the selected line:
                        // open its editor. The zoom toggle used to run here for
                        // every double tap, so it fired even while editing (and
                        // after the first tap had already opened the panel).
                        val selected = viewModel.selectionState.value
                        if (editMode && selected != null) {
                            viewModel.onEditText()
                            return@singlePointerDoubleTap
                        }
                        val current = viewModel.uiState.value.zoom
                        val target = if (current > 1.2f) 1f else 2f
                        viewModel.onZoomChanged(target)
                        // At fit-width there is no horizontal room: re-clamp the pan
                        // so no offset is left over from the zoomed state.
                        viewModel.onPanChanged(
                            clampPanX(
                                viewModel.uiState.value.panX,
                                viewportWidthPx.toFloat(),
                                target,
                            ),
                        )
                    },
                contentPadding = PaddingValues(top = topContentPadding),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(
                    count = uiState.pageCount,
                    key = { it },
                    contentType = { "pdf-page" },
                ) { pageIndex ->
                    val renderVersion by viewModel.renderVersionFlow(pageIndex).collectAsState(initial = 0)
                    val documentGeneration by viewModel.documentGeneration.collectAsState(initial = 0)
                    val editedPageGeometry by viewModel.editedPageGeometry.collectAsState()
                    val pageGeometryOverride = editedPageGeometry?.let { (idx, geom) -> if (idx == pageIndex) geom else null }
                    PdfPageItem(
                        pageIndex = pageIndex,
                        pageCount = uiState.pageCount,
                        zoom = uiState.zoom,
                        panX = uiState.panX,
                        viewportWidthPx = viewportWidthPx,
                        handle = handle,
                        cache = cache,
                        selectionState = selectionState,
                        tapTolerance = tapTolerance,
                        editMode = editMode,
                        viewModel = viewModel,
                        renderVersion = renderVersion,
                        documentGeneration = documentGeneration,
                        pageGeometryOverride = pageGeometryOverride,
                        onTap = { tapScreen, pageIdx, viewport, transform, tolerance ->
                            viewModel.onTap(tapScreen, pageIdx, viewport, transform, tolerance)
                        },
                        onDoubleTapSelectedLine = { viewModel.onEditText() },
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
            }

            // Auto-hiding page indicator: reveals on page change (or document open),
            // fades out after 2 s. Overlaid — it never shifts page layout.
            PageIndicatorPill(
                visible = uiState.pageCount > 0,
                pageIndex = uiState.visiblePageIndex,
                pageCount = uiState.pageCount,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 24.dp),
            )
        }
    }
}

private fun Modifier.zoomInput(
    viewModel: PdfViewerViewModel,
    listState: LazyListState,
    // A State, not an Int: the pointer block below is keyed on `Unit`, so Compose
    // reuses its node and never restarts the block. A captured Int would keep its
    // first-composition value, and every clamp after a rotation, a multi-window
    // resize or a fold would then be computed against the old viewport
    // (01.1-REVIEW W-01). Reading `.value` at each use keeps an in-flight pan or
    // pinch alive across the resize instead of tearing the gesture down.
    viewportWidthPx: State<Int>,
): Modifier = this
    .pointerInput(Unit) {
        // Custom multi-touch handler (gap G-01-5): detectTransformGestures never reached
        // multi-touch mode because the LazyColumn's own scroll detector consumed the
        // second pointer-down first. Here we track the two pressed pointers ourselves
        // and only consume once both are down, leaving single-finger drags to the list.
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pointerId = down.id
            // The horizontal-pan mode is decided ONCE per segment: a drag that
            // changes direction halfway through must not flip modes.
            var panState = panSegmentStart(down.position.x, down.position.y)
            // True while the current gesture is a pinch; the first single-pointer
            // frame afterwards starts a fresh segment at the remaining finger.
            var wasPinching = false
            var previousPair: TouchPair? = null
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val pressed = event.changes.filter { it.pressed }
                    if (pressed.isEmpty()) break
                    if (pressed.size >= 2) {
                        // The pinch takes over: the leftover horizontal state must
                        // not be applied later.
                        panState = panState.copy(horizontal = false)
                        wasPinching = true
                        // The gesture owns the scroll position from here on: the
                        // scroll-restore effect must not fight the focal anchoring.
                        viewModel.onGestureActiveChanged(true)
                        val currentPair = TouchPair(
                            pressed[0].position.x,
                            pressed[0].position.y,
                            pressed[1].position.x,
                            pressed[1].position.y,
                        )
                        previousPair?.let { previous ->
                            val delta = gestureDelta(previous, currentPair)
                            val before = viewModel.uiState.value.zoom
                            val after = nextZoom(before, delta.zoomChange)
                            val k = if (before > 0f) after / before else 1f

                            // Re-anchor the scroll on the focal point so the content
                            // under the fingers does not move. requestScrollToItem is
                            // applied in the NEXT layout pass, so it must be requested
                            // in the same frame as the zoom change - otherwise the
                            // content visibly slides for one frame and then snaps back.
                            //
                            // `focalY` is in the viewer's local pixel space and
                            // `item.offset` is the item's top in the viewport, also in
                            // local pixels: the LazyColumn fills the viewport, so the
                            // two spaces coincide.
                            val focalY = delta.focalY
                            val focalItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { item ->
                                focalY >= item.offset && focalY < item.offset + item.size
                            }
                            if (focalItem != null) {
                                listState.requestScrollToItem(
                                    index = focalItem.index,
                                    scrollOffset = anchorScrollOffset(
                                        focalY = focalY,
                                        itemOffset = focalItem.offset,
                                        itemSize = focalItem.size,
                                        k = k,
                                    ),
                                )
                            }

                            viewModel.onZoomChanged(after)

                            // The horizontal midpoint drift, clamped to the content
                            // bounds so the page cannot walk off-centre. The vertical
                            // drift is dropped: the list scroll owns that axis (D-06).
                            val pan = viewModel.uiState.value.panX + delta.panX
                            viewModel.onPanChanged(
                                clampPanX(pan, viewportWidthPx.value.toFloat(), after),
                            )
                        }
                        previousPair = currentPair
                        event.changes.forEach { it.consume() }
                    } else {
                        // Single pointer.
                        //
                        // A predominantly HORIZONTAL drag pans the zoomed page: a
                        // page wider than the screen has a far end that nothing
                        // else can reach (the two-finger midpoint drift is not a
                        // usable way to pan it).
                        //
                        // A VERTICAL drag is left completely unconsumed so the
                        // LazyColumn keeps paging. The decision is made once, when
                        // the touch slop is first exceeded, so a drag never changes
                        // direction halfway through.
                        previousPair = null
                        val zoom = viewModel.uiState.value.zoom
                        val resumedAfterPinch = wasPinching
                        wasPinching = false
                        if (zoom > MIN_ZOOM) {
                            // Prefer the original pointer, but it may be the one lifted at the
                            // end of the pinch: fall back to a PRESSED change, never a lifted
                            // one, or the next delta spans both fingers and jumps the page.
                            val change = pressed.firstOrNull { it.id == pointerId }
                                ?: pressed.first()
                            if (resumedAfterPinch) {
                                // The pointer that remains after a pinch is at a new
                                // place: start a fresh segment here so the first delta
                                // is measured from this position, not from before the
                                // pinch.
                                panState = panSegmentStart(change.position.x, change.position.y)
                            }
                            val frame = panFrame(
                                state = panState,
                                panX = viewModel.uiState.value.panX,
                                x = change.position.x,
                                y = change.position.y,
                                touchSlop = viewConfiguration.touchSlop,
                                viewportWidthPx = viewportWidthPx.value.toFloat(),
                                zoom = zoom,
                            )
                            panState = frame.state
                            if (frame.consume) {
                                change.consume()
                                viewModel.onPanChanged(frame.panX)
                            }
                        }
                    }
                }
            } finally {
                // ALWAYS clear the flag, including when the gesture is cancelled
                // mid-pinch: a flag stuck at true would disable the scroll restore
                // for the rest of the session and lose the position on rotation.
                viewModel.onGestureActiveChanged(false)
            }
        }
    }

@Composable
private fun PageIndicatorPill(
    visible: Boolean,
    pageIndex: Int,
    pageCount: Int,
    modifier: Modifier = Modifier,
) {
    var show by remember { mutableStateOf(false) }

    // Reveal on page change or document open, then auto-hide. A closed document
    // (pageCount == 0) must force-hide instead of returning early, or a pill left
    // visible would freeze at "x / 0".
    LaunchedEffect(pageIndex, pageCount) {
        if (pageCount <= 0) {
            show = false
            return@LaunchedEffect
        }
        show = true
        delay(2_000)
        show = false
    }

    val alpha by animateFloatAsState(
        targetValue = if (show && visible) 1f else 0f,
        label = "pagePillAlpha",
    )
    // Drop the pill entirely at alpha ~0 so it holds no semantics while hidden.
    if (alpha > 0.01f) {
        Surface(
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f),
            modifier = modifier.graphicsLayer { this.alpha = alpha },
        ) {
            Text(
                text = "${pageIndex + 1} / $pageCount",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun PdfPageItem(
    pageIndex: Int,
    pageCount: Int,
    zoom: Float,
    panX: Float,
    viewportWidthPx: Int,
    handle: DocumentHandle?,
    cache: PageBitmapCache,
    selectionState: SelectionOverlayState?,
    tapTolerance: TapTolerance,
    editMode: Boolean,
    viewModel: PdfViewerViewModel,
    renderVersion: Int,
    documentGeneration: Int,
    pageGeometryOverride: com.redraft.pdfcore.PdfPageGeometry?,
    onTap: (PdfPoint, Int, ViewportState, PdfViewportTransform, TapTolerance) -> Unit,
    onDoubleTapSelectedLine: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // Where the LIVE zoom would render.
    val liveBucket = scaleBucketForZoom(zoom)

    // The page as it is actually rendered. The bucket lags the live zoom during
    // a gesture: a re-render only happens once the pinch settles, so crossing a
    // bucket boundary must NOT drop the bitmap (that blanked the page to the
    // grey placeholder mid-pinch).
    // Keyed on the PAGE only. Neither the render version nor the document
    // handle may recreate this state: Apply swaps the handle straight from old
    // to new (never through null) and bumps the version before the new bitmap
    // is visible. Recreating here is exactly what blanked the page to the grey
    // placeholder and started a competing render (gap 1 / D-305 cross-fade).
    // The DisposableEffect(drawnBitmap) below keeps the old bitmap claim alive
    // after invalidateEditedPage recycles the cache entry, so it can stay on
    // screen until the new one is published.
    var rendered by remember(pageIndex) {
        val cached = cache.acquire(PageKey(pageIndex, liveBucket), renderVersion)
        mutableStateOf(cached?.let { RenderedPage(it, liveBucket, renderVersion) })
    }

    // Only a REAL document change resets the pixels. openInternal calls
    // closeDocument() first, which sets the handle to null before publishing a
    // different one; an edit reopen never passes through null. Do NOT add
    // `handle` or `renderVersion` to the `remember(pageIndex)` key above.
    LaunchedEffect(handle) {
        if (handle == null) rendered = null
    }

    // Geometry state keyed on PAGE only (not handle). An edit reopen never
    // passes through null, so the old geometry survives the handle swap.
    // sizeGeneration tracks which document generation this cached size belongs to.
    // -1 guarantees the first fetch runs because no document generation is negative.
    var pageSize by remember(pageIndex) { mutableStateOf<PdfPageGeometry?>(null) }
    var sizeGeneration by remember(pageIndex) { mutableIntStateOf(-1) }
    var renderTick by remember { mutableIntStateOf(0) }

    // The bucket the bitmap on screen was actually rendered at. This is NOT the
    // live bucket: during a gesture the live zoom has moved on while the bitmap
    // has not been re-rendered yet.
    val renderedBucket = rendered?.bucket ?: liveBucket

    // Debounced re-render on zoom settle (D-09, T-03-03): never render per-frame.
    LaunchedEffect(zoom) {
        snapshotFlow { zoom }.debounce(DEBOUNCE_MS).collect { renderTick++ }
    }

    // Hold a display claim on the bitmap this item is drawing.
    // Keyed on the bitmap, not the cache key: a re-render swaps the bitmap under
    // the same key, and the claim must follow the bitmap that was drawn. The
    // claim is what stops the cache from recycling a bitmap that is on screen
    // (threat T-03-02).
    val drawnBitmap = rendered?.bitmap

    // An edit invalidates the page. Consume that flag when the fresh bitmap
    // arrives and fade it in instead of jumping from the grey placeholder.
    var pageAlpha by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(drawnBitmap) {
        if (drawnBitmap == null) return@LaunchedEffect
        if (cache.checkAndClearInvalidated(pageIndex)) {
            pageAlpha = 0f
            androidx.compose.animation.core.animate(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = androidx.compose.animation.core.tween(180),
            ) { value, _ ->
                pageAlpha = value
            }
        } else {
            pageAlpha = 1f
        }
    }

    DisposableEffect(drawnBitmap) {
        val drawn = drawnBitmap
        if (drawn != null) cache.retainDisplay(drawn)
        onDispose { if (drawn != null) cache.releaseDisplay(drawn) }
    }

    // Fetch geometry only when PageSizeFetchPolicy says so.
    // Uses the override from the ViewModel (edited page) when available,
    // otherwise gates the JNI call on document generation.
    //
    // Note: `handle` is deliberately NOT in the key list. An edit reopen swaps
    // the handle straight from old to new (never through null), so keying on
    // `handle` would re-run this effect for every page on every edit, causing
    // unedited pages to refetch geometry. We key on documentGeneration instead:
    // it only changes on a real document open, when every page legitimately
    // needs its geometry re-queried. The edited page uses pageGeometryOverride
    // instead of a JNI call.
    LaunchedEffect(pageIndex, documentGeneration, pageGeometryOverride) {
        val current = handle ?: return@LaunchedEffect
        val hasOverride = pageGeometryOverride != null
        val shouldFetch = shouldFetchPageSize(
            sizeGeneration = sizeGeneration,
            documentGeneration = documentGeneration,
            hasPageSize = pageSize != null,
            hasEditedPageOverride = hasOverride,
        )
        if (hasOverride) {
            pageSize = pageGeometryOverride
            // No JNI call; mark this generation as fetched so we don't refetch
            // when the override switches to a different page.
            sizeGeneration = documentGeneration
            return@LaunchedEffect
        }
        if (!shouldFetch) return@LaunchedEffect
        Log.d("RedraftEdit", "step=apply:page-size-refetch page=$pageIndex")
        pageSize = withContext(Dispatchers.IO) {
            current.pageSize(pageIndex)
        }
        sizeGeneration = documentGeneration
    }

    // The transform is the ONLY place rotation and the CropBox offset live
    // (D-02, D-14): the slot base size comes from the shared geometry rule and
    // the crop origin rides the transform — no rotation arithmetic here
    // (02-RESEARCH §2.3 rule 4).
    val size = pageSize
    val transform = remember(size, viewportWidthPx) {
        size?.let {
            val base = it.slotBaseSizePx(viewportWidthPx)
            PdfViewportTransform(
                pageWidthPt = it.widthPt,
                pageHeightPt = it.heightPt,
                rotationDegrees = it.rotationDegrees,
                renderedWidthPx = base.widthPx,
                renderedHeightPx = base.heightPx,
                cropOriginX = it.cropBox.minX,
                cropOriginY = it.cropBox.minY,
            )
        }
    }

    // The slot follows the LIVE zoom: the drawn page is scaled to exactly fill
    // it, so the slot and the page are always the same size. Sizing the slot
    // from the rendered bucket instead left the page drawn smaller (dark
    // margins) or larger (overlapping the next page) than the slot holding it.
    val display = remember(transform, zoom) {
        transform?.renderedSize(zoom)
    }

    // The page's real left edge - what the transform wants as its pan, and what the
    // overlay draws by. The list centres the item, so the edge is negative zoomed in
    // and positive zoomed below fit width. Clamping the slot to the page width, as
    // the inlined version did, reported `panX` in the second case and put every tap
    // and highlight half the page/viewport gap away from its glyph.
    val pageLeftPx = pageLeftInSlotPx(viewportWidthPx, display?.widthPx ?: 0, panX)

    // Re-render only when the pinch has settled (D-09): renderTick increments
    // 250 ms after the zoom stops moving. The bucket is read at that moment, so
    // a mid-gesture bucket crossing never triggers a render.
    //
    // `rendered` is deliberately NOT an effect key: setting it must not
    // re-trigger the effect (the guard below already handles the no-op case).
    LaunchedEffect(handle, pageIndex, renderVersion, renderTick, transform) {
        val current = handle ?: return@LaunchedEffect
        val target = scaleBucketForZoom(zoom)

        // The ViewModel stores the edited bitmap BEFORE bumping the version.
        // Consume that version-tagged entry first; a hit means the edit already
        // has its one and only render, so the item must not render again.
        val fresh = cache.acquire(PageKey(pageIndex, target), renderVersion)
        if (fresh != null) {
            val shown = rendered
            if (shown?.bitmap !== fresh ||
                shown.bucket != target ||
                shown.version != renderVersion
            ) {
                rendered = RenderedPage(fresh, target, renderVersion)
            }
            return@LaunchedEffect
        }

        // No published bitmap: keep the pixels already on screen if they are
        // current for this bucket and version, otherwise render locally (zoom
        // settle, first load). needsLocalRender owns this decision.
        val shouldRender = needsLocalRender(
            renderedBucket = rendered?.bucket ?: -1,
            renderedVersion = rendered?.version ?: -1,
            targetBucket = target,
            renderVersion = renderVersion,
            freshBitmapAvailable = false,
        )
        if (!shouldRender) return@LaunchedEffect

        val dimensions = transform?.renderedSize(renderedZoomForBucket(target))
            ?: return@LaunchedEffect
        if (dimensions.widthPx <= 0 || dimensions.heightPx <= 0) return@LaunchedEffect
        val renderedBitmap = withContext(Dispatchers.IO) {
            current.renderPage(pageIndex, dimensions.widthPx, dimensions.heightPx)
        }
        // Always tag the local render with the CURRENT version (T-04-01);
        // an unversioned entry would let a stale bitmap win the freshness test.
        cache.put(PageKey(pageIndex, target), renderedBitmap, renderVersion)
        rendered = RenderedPage(renderedBitmap, target, renderVersion)
    }

    // Fallback (letter) aspect until the page size loads, so layout never jumps to zero.
    val fallbackAspect = 792f / 612f
    val widthDp = with(LocalDensity.current) {
        ((display?.widthPx ?: (viewportWidthPx * zoom).roundToInt())
            .coerceAtLeast(1)).toDp()
    }
    val heightDp = with(LocalDensity.current) {
        ((display?.heightPx ?: (viewportWidthPx * zoom * fallbackAspect).roundToInt())
            .coerceAtLeast(1)).toDp()
    }

    Box(
        // The page is anchored to the TOP of its slot: the scale origin is the
        // top-centre, so a top-aligned page grows downwards into the slot.
        contentAlignment = Alignment.TopCenter,
        modifier = modifier
            // Soft drop shadow so each page reads as a sheet resting on the surface.
            // clip = false is mandatory: the bitmap may exceed the slot mid-pinch,
            // and clipping it to the slot bounds would crop the page.
            .shadow(elevation = 2.dp, shape = RectangleShape, clip = false)
            .width(widthDp)
            .height(heightDp),
    ) {
        val current = drawnBitmap
        if (current == null) {
            // Placeholder is a flat surfaceVariant rectangle at final size — never blank (D-09).
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            )
        } else {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = "Page ${pageIndex + 1} of $pageCount",
                contentScale = ContentScale.FillBounds,
                modifier = Modifier
                    // Laid out at the BITMAP's own pixel size, so the painter
                    // draws it 1:1 and ContentScale.FillBounds can never stretch
                    // the page. `requiredSize` ignores the slot's constraints:
                    // the bitmap can be larger than the slot while the live
                    // zoom is still below the bucket it was rendered at.
                    .requiredSize(
                        width = with(LocalDensity.current) { current.width.toDp() },
                        height = with(LocalDensity.current) { current.height.toDp() },
                    )
                    // The pan is a LAYOUT offset, in screen pixels: a graphicsLayer
                    // translation would be scaled by the zoom factor, which makes the
                    // pan bounds depend on the zoom in a way that cannot be reasoned
                    // about (and cannot be clamped correctly).
                    .offset { IntOffset(panX.roundToInt(), 0) }
                    .alpha(pageAlpha)
                    .graphicsLayer {
                        // The single uniform zoom factor: the live zoom over the
                        // bucket the bitmap was actually rendered at. One value
                        // for both axes - an unequal pair is an aspect-ratio
                        // stretch.
                        val scale = uniformDisplayScale(zoom, renderedBucket)
                        scaleX = scale
                        scaleY = scale
                        transformOrigin = TransformOrigin(0.5f, 0f)
                    }
                    .semantics { contentDescription = "Page ${pageIndex + 1} of $pageCount" },
            )

            // Text-selection tap handler (Phase 2, D-06): runs on every tap
            // that is NOT a pinch. The double-tap-to-zoom is handled by the
            // zoomInput modifier on the outer LazyColumn (separate pointer). Here
            // we intercept single-pointer taps only.
            val currentTransform = transform
            if (currentTransform != null) {
                val latestTransform = rememberUpdatedState(currentTransform)
                val latestViewport = rememberUpdatedState(ViewportState(zoom, pageLeftPx, 0f))
                val latestTolerance = rememberUpdatedState(tapTolerance)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(pageIndex) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = true)
                                // A tap is a SHORT, single-pointer press that
                                // LIFTS without another gesture claiming it.
                                // Firing on the frame after pointer-down made
                                // every scroll start, long press and pinch
                                // dispatch a "tap" from its start position - a
                                // line near the finger got selected and
                                // whitespace boxes appeared (02-REVIEW CR-01).
                                var sawSecondPointer = false
                                var wasConsumed = false
                                var upTime = down.uptimeMillis
                                var upPosition = down.position
                                while (true) {
                                    val event = awaitPointerEvent()
                                    if (event.changes.size > 1) sawSecondPointer = true
                                    // A scroll or pan CLAIMS the change; that,
                                    // not the distance travelled, is what tells
                                    // a tap from a drag.
                                    if (event.changes.any { it.isConsumed }) wasConsumed = true
                                    if (event.changes.none { it.pressed }) {
                                        upTime = event.changes.maxOf { it.uptimeMillis }
                                        upPosition = event.changes.first().position
                                        break
                                    }
                                }
                                if (sawSecondPointer || wasConsumed) return@awaitEachGesture
                                if (upTime - down.uptimeMillis >
                                    viewConfiguration.longPressTimeoutMillis
                                ) {
                                    return@awaitEachGesture
                                }
                                if ((upPosition - down.position).getDistance() >
                                    viewConfiguration.touchSlop
                                ) {
                                    return@awaitEachGesture
                                }
                                // Read the viewport at tap time. The pointer block
                                // is keyed on pageIndex, which never changes, so
                                // anything it captured instead would be frozen at
                                // first composition and every tap after a pinch
                                // would be converted with the old zoom.
                                // CR-01: use lift position (upPosition) rather than
                                // down position for tap detection — this resolves the
                                // "tap selects nothing / adjacent line" on-device defect.
                                // Check for double-tap on already-selected line (D-301-shortcut)
                                val isSelectedPage = selectionState?.pageIndex == pageIndex
                                val isSelectedLine = if (isSelectedPage && editMode) {
                                    // Perform hit test at tap position to check if it's the same line
                                    val layout = viewModel.getTextLayout(pageIndex)
                                    layout?.let { textLayout ->
                                        val hitResult = com.redraft.pdfcore.selection.hitTest(
                                            com.redraft.pdfcore.PdfPoint(upPosition.x, upPosition.y),
                                            textLayout,
                                            latestViewport.value,
                                            latestTransform.value,
                                            latestTolerance.value,
                                        )
                                        hitResult?.let { result ->
                                            // Same LINE means the same character range. A
                                            // blockId identifies the whole paragraph, so a tap on
                                            // another line of that paragraph used to reopen the
                                            // editor for the previous line.
                                            val selectedLine = selectionState?.selectedLine
                                            selectedLine != null &&
                                                result.line.firstCharIndex == selectedLine.firstCharIndex &&
                                                result.line.chars.lastOrNull()?.index ==
                                                selectedLine.chars.lastOrNull()?.index
                                        } ?: false
                                    } ?: false
                                } else false

                                if (isSelectedPage && isSelectedLine && editMode) {
                                    onDoubleTapSelectedLine()
                                    return@awaitEachGesture
                                }

                                onTap(
                                    PdfPoint(upPosition.x, upPosition.y),
                                    pageIndex,
                                    latestViewport.value,
                                    latestTransform.value,
                                    latestTolerance.value,
                                )
                            }
                        },
                ) {
                    // Draw the selection caret if this page is selected
                    SelectionOverlay(
                        pageIndex = pageIndex,
                        state = selectionState,
                        viewport = latestViewport.value,
                        transform = latestTransform.value,
                    )
                }
            }
        }
    }
}
