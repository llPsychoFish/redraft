package com.redraft.ui

import android.graphics.Bitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.redraft.data.DocumentError
import com.redraft.data.DocumentHandle
import com.redraft.data.RecentFile
import com.redraft.data.RecentsStore
import com.redraft.data.upsert
import com.redraft.pdfcore.PdfDocumentSource
import com.redraft.pdfcore.PdfPageGeometry
import com.redraft.pdfcore.PdfPoint
import com.redraft.pdfcore.PdfRect
import com.redraft.pdfcore.PdfViewportTransform
import com.redraft.pdfcore.ViewportState
import com.redraft.pdfcore.selection.CharBox
import com.redraft.pdfcore.selection.TapTolerance
import com.redraft.pdfcore.selection.PageTextLayout
import com.redraft.pdfcore.selection.TextFragment
import com.redraft.pdfcore.selection.TextLine
import com.redraft.pdfcore.selection.TextPageLayout
import com.redraft.pdfcore.selection.TextStyle
import com.redraft.ui.viewer.SelectionOverlayState
import com.redraft.pdfedit.EditingHandle
import com.redraft.pdfedit.FontHandle
import com.redraft.pdfedit.PdfEditingEngine
import io.legere.pdfiumandroid.suspend.PdfDocumentKt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PdfViewerViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private class FakeRecents : RecentsStore {
        private val state = MutableStateFlow<List<RecentFile>>(emptyList())
        val removed = mutableListOf<String>()
        val pageUpdates = mutableListOf<Pair<String, Int>>()
        override val recents = state
        override suspend fun addOrUpdate(file: RecentFile) {
            state.value = state.value.upsert(file)
        }

        override suspend fun updateLastPage(uri: String, pageIndex: Int) {
            pageUpdates += uri to pageIndex
        }

        override suspend fun remove(uri: String) {
            removed += uri
            state.value = state.value.filterNot { it.uri == uri }
        }

        override suspend fun clear() {
            state.value = emptyList()
        }
    }

    private class FakeHandle(
        override var pageCount: Int,
        private val name: String,
        private val log: MutableList<String>,
    ) : DocumentHandle {
        override val document: PdfDocumentKt
            get() = throw UnsupportedOperationException("document not used in view model tests")

        override suspend fun open(source: PdfDocumentSource) {
            log += "open:$name"
        }

        override suspend fun pageSize(index: Int): PdfPageGeometry =
            PdfPageGeometry(pageIndex = index, cropBox = PdfRect(0f, 0f, 612f, 792f), rotationIndex = 0)

        override suspend fun renderPage(
            index: Int,
            targetWidthPx: Int,
            targetHeightPx: Int,
        ): Bitmap = throw UnsupportedOperationException("renderPage is not exercised here")

        override suspend fun close() {
            log += "close:$name"
        }
    }

    private class FakeEditingEngine : PdfEditingEngine {
        val setTextCalls = mutableListOf<Triple<Int, Int, String>>()
        val editLineCalls = mutableListOf<Triple<Int, String, String>>()
        /** The override values passed to the last [editLine], for the style contract. */
        var lastFontSizePt: Float = Float.NaN
        var lastColor: Int = Int.MIN_VALUE
        var lastMatrix: FloatArray? = null
        var findTextObjectResult = 0
        var lineObjectCount = 1
        var lineText = ""
        var lineFontSize = 0f
        var lineFillColorValue = 0
        /** The [editLine] forceReplace flag of the last call. */
        var lastForceReplace: Boolean? = null
        /** The synthetic bold/italic deltas of the last [editLine]. */
        var lastBoldDelta = 0
        var lastItalicDelta = 0
        /** Font names passed to [loadBundledFont], in call order. */
        val bundledFontCalls = mutableListOf<String>()
        var editLineOutcome = com.redraft.pdfedit.LineEditOutcome.OK
        var saveAsCopyResult = true

        override suspend fun open(uri: android.net.Uri, pfd: android.os.ParcelFileDescriptor): Result<EditingHandle> =
            Result.success(EditingHandle(0))
        override suspend fun close(handle: EditingHandle) {}
        override suspend fun setText(handle: EditingHandle, pageIndex: Int, objectIndex: Int, newText: String): Boolean {
            setTextCalls += Triple(pageIndex, objectIndex, newText)
            return true
        }
        override suspend fun replaceTextObject(handle: EditingHandle, pageIndex: Int, objectIndex: Int, newText: String, fontHandle: FontHandle, fontSizePt: Float, color: Int, matrix: FloatArray?): Boolean = true
        override suspend fun findTextObject(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float, text: String): Int = findTextObjectResult
        override suspend fun lineText(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float): String = lineText
        override suspend fun lineObjectCount(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float): Int = lineObjectCount
        override suspend fun lineFontSize(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float): Float = lineFontSize
        override suspend fun lineFillColor(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float): Int = lineFillColorValue
        override suspend fun pdfiumTest(): String = "ok"
        override suspend fun editLine(handle: EditingHandle, pageIndex: Int, left: Float, top: Float, right: Float, bottom: Float, expectedText: String, newText: String, fontHandle: FontHandle, fontSizePt: Float, color: Int, matrix: FloatArray?, forceReplace: Boolean, boldDelta: Int, italicDelta: Int): com.redraft.pdfedit.LineEditOutcome {
            editLineCalls += Triple(pageIndex, expectedText, newText)
            lastFontSizePt = fontSizePt
            lastColor = color
            lastMatrix = matrix
            lastForceReplace = forceReplace
            lastBoldDelta = boldDelta
            lastItalicDelta = italicDelta
            return editLineOutcome
        }
        override suspend fun saveAsCopy(handle: EditingHandle, destPath: String): Boolean = saveAsCopyResult
        override suspend fun loadBundledFont(handle: EditingHandle, fontName: String, bold: Boolean, italic: Boolean): FontHandle {
            bundledFontCalls += fontName
            return FontHandle(0)
        }
        override suspend fun getTextObjectCount(handle: EditingHandle, pageIndex: Int): Int = 0
        override suspend fun getTextObjectCharCount(handle: EditingHandle, pageIndex: Int, objectIndex: Int): Int = 0
    }

    private fun viewModel(
        recents: RecentsStore,
        log: MutableList<String> = mutableListOf(),
        extractor: suspend (DocumentHandle, Int) -> PageTextLayout = { _, _ -> PageTextLayout.Empty },
        engine: FakeEditingEngine = FakeEditingEngine(),
        renderer: EditedPageRenderer = EditedPageRenderer { _, _, _ -> true },
        opener: (String) -> Result<DocumentHandle>,
    ): PdfViewerViewModel = PdfViewerViewModel(
        recentsRepository = recents,
        openDocument = { uri -> opener(uri) },
        resolveDisplayName = { "resolved-name" },
        clock = { 0L },
        ioDispatcher = dispatcher,
        cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
        computeDispatcher = dispatcher,
        extractPageText = extractor,
        editingEngineFactory = { engine },
        contentResolverProvider = null,
        editedPageRenderer = renderer,
        editTempFileFactory = { java.io.File.createTempFile("edit_test_", ".pdf").apply { deleteOnExit() } },
    )

    @Test
    fun openRecent_with_a_stored_page_commands_that_page() = runTest(dispatcher) {
        val recents = FakeRecents()
        val vm = viewModel(recents) { Result.success(FakeHandle(10, "doc", mutableListOf())) }

        vm.openRecent(
            RecentFile(uri = "uri", displayName = "doc", lastOpenedEpochMs = 0L, lastPageIndex = 4),
            startPage = 4,
        )
        advanceUntilIdle()

        // The page is applied by a COMMAND; the mirror only follows once the list reports back.
        assertEquals(4, vm.uiState.value.scrollCommand?.pageIndex)
        assertEquals(4, recents.recents.value.single().lastPageIndex)
    }

    @Test
    fun scrolling_persists_the_page_once_per_change() = runTest(dispatcher) {
        val recents = FakeRecents()
        val vm = viewModel(recents) { Result.success(FakeHandle(10, "doc", mutableListOf())) }
        vm.open("uri")
        advanceUntilIdle()

        vm.onScroll(visiblePageIndex = 3, offsetPx = 0)
        vm.onScroll(visiblePageIndex = 3, offsetPx = 120)
        advanceUntilIdle()
        vm.onScroll(visiblePageIndex = 5, offsetPx = 0)
        advanceUntilIdle()

        assertEquals(listOf("uri" to 3, "uri" to 5), recents.pageUpdates)
    }

    @Test
    fun opening_second_document_closes_first_before_opening_second() = runTest(dispatcher) {
        val log = mutableListOf<String>()
        var counter = 0
        val vm = viewModel(FakeRecents(), log) {
            counter += 1
            log += "open:$counter"
            Result.success(FakeHandle(1, counter.toString(), log))
        }

        vm.open("uri-1")
        advanceUntilIdle()
        vm.open("uri-2")
        advanceUntilIdle()

        assertEquals(listOf("open:1", "close:1", "open:2"), log)
    }

    @Test
    fun onCleared_closes_the_open_handle() = runTest(dispatcher) {
        val log = mutableListOf<String>()
        val store = ViewModelStore()
        val factory = viewModelFactory {
            initializer {
                PdfViewerViewModel(
                    recentsRepository = FakeRecents(),
                    openDocument = {
                        log += "open"
                        Result.success(FakeHandle(5, "doc", log))
                    },
                    resolveDisplayName = { "doc" },
                    clock = { 0L },
                    ioDispatcher = dispatcher,
                    cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
                    editingEngineFactory = { FakeEditingEngine() },
                    contentResolverProvider = null,
                )
            }
        }
        val vm = ViewModelProvider(store, factory).get(PdfViewerViewModel::class.java)

        vm.open("uri")
        advanceUntilIdle()
        store.clear()
        advanceUntilIdle()

        assertTrue("close:doc" in log)
    }

    @Test
    fun open_failure_sets_error_and_leaves_no_open_handle() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.failure(DocumentError.Unreadable()) }

        vm.open("bad-uri")
        advanceUntilIdle()

        assertTrue(vm.uiState.value.error is DocumentError.Unreadable)
        assertNull(vm.handle.value)
    }

    @Test
    fun failed_recent_open_removes_entry_from_recents() = runTest(dispatcher) {
        val recents = FakeRecents()
        val vm = viewModel(recents) { Result.failure(DocumentError.AccessRevoked()) }

        vm.openRecent(RecentFile("uri-x", "X", 1L))
        advanceUntilIdle()

        assertTrue("uri-x" in recents.removed)
        assertTrue(vm.uiState.value.error is DocumentError.AccessRevoked)
    }

    @Test
    fun onScrollCommanded_puts_a_command_in_the_state_with_the_requested_page() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(2)

        val command = vm.uiState.value.scrollCommand
        assertNotNull(command)
        assertEquals(2, command?.pageIndex)
        assertEquals(0, command?.offsetPx)
    }

    @Test
    fun onScrollCommanded_clamps_the_page_index_to_the_document() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(99)

        assertEquals(2, vm.uiState.value.scrollCommand?.pageIndex)
    }

    @Test
    fun two_commands_to_the_same_page_are_two_different_commands() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(1)
        val first = vm.uiState.value.scrollCommand
        vm.onScrollCommanded(1)
        val second = vm.uiState.value.scrollCommand

        assertNotNull(first)
        assertNotNull(second)
        assertEquals(1, first?.pageIndex)
        assertEquals(1, second?.pageIndex)
        assertTrue(
            "the token must advance so the second command is not equal to the first",
            (second?.token ?: 0L) != (first?.token ?: 0L),
        )
    }

    @Test
    fun successful_open_commands_the_list_to_page_zero() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }

        vm.open("uri-ok")
        advanceUntilIdle()

        val command = vm.uiState.value.scrollCommand
        assertNotNull(command)
        assertEquals(0, command?.pageIndex)
        assertEquals(0, command?.offsetPx)
    }

    @Test
    fun consuming_a_scroll_command_clears_it_from_the_state() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(2)
        val token = vm.uiState.value.scrollCommand?.token
        assertNotNull(token)

        vm.onScrollCommandConsumed(token!!)

        assertNull(vm.uiState.value.scrollCommand)
    }

    @Test
    fun consuming_a_stale_token_does_not_clear_a_newer_command() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(1)
        val staleToken = vm.uiState.value.scrollCommand?.token
        vm.onScrollCommanded(2)
        val newer = vm.uiState.value.scrollCommand
        assertNotNull(newer)

        vm.onScrollCommandConsumed(staleToken!!)

        assertEquals(newer, vm.uiState.value.scrollCommand)
    }

    @Test
    fun an_unconsumed_command_is_still_in_the_state() = runTest(dispatcher) {
        val vm = viewModel(FakeRecents()) { Result.success(FakeHandle(3, "doc", mutableListOf())) }
        vm.open("uri-ok")
        advanceUntilIdle()

        vm.onScrollCommanded(2)

        val command = vm.uiState.value.scrollCommand
        assertNotNull(command)
        assertEquals(2, command?.pageIndex)
    }

    @Test
    fun successful_open_records_recent_and_updates_state() = runTest(dispatcher) {
        val recents = FakeRecents()
        val vm = viewModel(recents) { Result.success(FakeHandle(3, "doc", mutableListOf())) }

        vm.open("uri-ok")
        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("resolved-name", state.documentName)
        assertEquals(3, state.pageCount)
        assertEquals(false, state.isLoading)
        assertNull(state.error)
        assertEquals(listOf("uri-ok"), recents.recents.value.map { it.uri })
    }

    // ─── Extraction lifecycle (D-28 … D-31) ─────────────────────────────────

    /** A one-line layout: the glyph "H" at PDF (100, 700), 10 pt wide. */
    private fun textLayout(pageIndex: Int = 0): TextPageLayout = TextPageLayout(
        pageIndex = pageIndex,
        chars = listOf(
            CharBox(
                index = 0,
                text = "H",
                rect = PdfRect(100f, 700f, 110f, 710f),
                fontSizePt = 10f,
            ),
        ),
    )

    private val viewport = ViewportState(zoom = 1f, panX = 0f, panY = 0f)
    private val tolerance = TapTolerance(horizontalPx = 8f, minLineHeightPx = 32f)
    private val transform = PdfViewportTransform(
        pageWidthPt = 612f,
        pageHeightPt = 792f,
        rotationDegrees = 0,
        renderedWidthPx = 612,
        renderedHeightPx = 792,
    )

    /** Screen point that lands on the glyph of [textLayout] (PDF y is flipped). */
    private val tapOnText = PdfPoint(105f, 92f)

    private fun TestScope.openInEditMode(
        vm: PdfViewerViewModel,
    ) {
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
    }

    @Test
    fun a_tap_during_loading_resolves_when_the_extraction_completes() = runTest(dispatcher) {
        val gate = CompletableDeferred<PageTextLayout>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> gate.await() },
        )
        openInEditMode(vm)

        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        // The extraction is still running: the tap waits, nothing is selected.
        assertNull(vm.selectionState.value)

        gate.complete(PageTextLayout.Ready(textLayout()))
        runCurrent()

        assertNotNull("the tap must resolve once the extraction finished", vm.selectionState.value)
        assertEquals(1, vm.cachedLayoutCount)
    }

    @Test
    fun a_tap_is_never_dropped_and_the_loading_hint_is_sent_once_per_visit() = runTest(dispatcher) {
        val gate = CompletableDeferred<PageTextLayout>()
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> gate.await() },
        )
        backgroundScope.collectMessages(vm, received)
        openInEditMode(vm)

        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        // Still extracting: the tap is parked — not dropped — and no hint is
        // shown yet, because a quick extraction must not flash one.
        assertNull(vm.selectionState.value)
        assertEquals(0, received.count { it == ViewerMessage.PageTextNotReady })

        // The wait passes the hint threshold: the reader is told once.
        advanceTimeBy(LOADING_HINT_DELAY_MS * 2)
        runCurrent()
        assertEquals(1, received.count { it == ViewerMessage.PageTextNotReady })

        // Further taps while the extraction runs do NOT repeat the hint.
        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        assertEquals(1, received.count { it == ViewerMessage.PageTextNotReady })

        // The extraction finishes well past the old one-second cap: the parked
        // taps must still select, proving none of them were dropped.
        advanceTimeBy(5_000)
        gate.complete(PageTextLayout.Ready(textLayout()))
        runCurrent()

        assertNotNull(
            "a tap that waited longer than a second must still select",
            vm.selectionState.value,
        )
    }

    @Test
    fun two_taps_on_one_empty_page_emit_one_message() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Empty },
        )
        backgroundScope.collectMessages(vm, received)
        openInEditMode(vm)

        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()

        assertEquals(1, received.size)
        assertEquals(ViewerMessage.NoSelectableText, received.single())
    }

    @Test
    fun changing_the_visible_page_allows_a_second_message() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(3, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Empty },
        )
        backgroundScope.collectMessages(vm, received)
        openInEditMode(vm)

        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        assertEquals(1, received.size)

        // The reader leaves page 0 for page 1: the rate limit is cleared.
        vm.onVisiblePagesChanged(setOf(1))
        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()

        assertEquals(2, received.size)
    }

    @Test
    fun closing_the_document_clears_layouts_jobs_selection_and_edit_mode() = runTest(dispatcher) {
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
        )
        openInEditMode(vm)

        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        assertNotNull(vm.selectionState.value)
        assertTrue(vm.editMode.value)
        assertEquals(1, vm.cachedLayoutCount)

        vm.closeDocument()
        advanceUntilIdle()

        assertNull(vm.selectionState.value)
        assertEquals(false, vm.editMode.value)
        assertEquals(0, vm.cachedLayoutCount)
        assertEquals(0, vm.activeExtractionCount)
    }

    // ─── Edit-text entry point (Task 3) and Apply wiring (Task 4) ────────────

    /** A selection whose line is [text]; [editable] mirrors the line's fragment. */
    private fun selectionFor(text: String, editable: Boolean = true): SelectionOverlayState {
        val chars = text.mapIndexed { i, c ->
            CharBox(
                index = i,
                text = c.toString(),
                rect = PdfRect(100f + i * 10f, 700f, 110f + i * 10f, 710f),
                fontSizePt = 10f,
            )
        }
        val fragment = TextFragment(
            chars = chars,
            style = TextStyle(fontSizePt = 10f, baselineY = 700f),
            editable = editable,
        )
        return SelectionOverlayState(
            selectedLine = TextLine(
                chars = chars,
                rect = PdfRect(100f, 700f, 100f + chars.size * 10f, 710f),
                fragment = fragment,
            ),
            blockId = "p0:b0",
            editable = editable,
            pageIndex = 0,
        )
    }

    @Test
    fun edit_text_with_nothing_selected_reports_nothing_selected() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
        )
        backgroundScope.collectMessages(vm, received)
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)

        vm.onEditText()
        runCurrent()

        assertEquals(listOf(ViewerMessage.NothingSelected), received)
    }

    @Test
    fun edit_text_on_a_non_editable_line_reports_why() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
        )
        backgroundScope.collectMessages(vm, received)
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("Hi", editable = false))

        vm.onEditText()
        runCurrent()

        assertEquals(listOf(ViewerMessage.LineNotEditable), received)
    }

    @Test
    fun edit_text_without_a_document_reports_page_text_not_ready() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
        )
        backgroundScope.collectMessages(vm, received)
        runCurrent()
        vm.updateSelection(selectionFor("Hi"))

        vm.onEditText()
        runCurrent()

        assertEquals(listOf(ViewerMessage.PageTextNotReady), received)
    }

    @Test
    fun edit_text_re_extracts_a_missing_layout_and_opens_the_editor() = runTest(dispatcher) {
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        // A selection with no cached layout: the old code returned silently here.
        vm.updateSelection(selectionFor("H"))

        vm.onEditText()
        advanceUntilIdle()

        assertNotNull("the editor must open after re-extracting the page", vm.editorState.value)
        assertEquals("H", vm.editorState.value?.originalText)
    }

    @Test
    fun apply_without_an_editing_session_reports_editing_unavailable() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
        )
        backgroundScope.collectMessages(vm, received)
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.onEditText()
        advanceUntilIdle()
        assertNotNull(vm.editorState.value)

        vm.onApplyEdit("J")
        runCurrent()

        assertTrue(
            "Apply must say why instead of returning silently",
            ViewerMessage.EditingUnavailable in received,
        )
    }

    @Test
    fun a_missing_native_module_does_not_stop_the_viewer_opening() = runTest(dispatcher) {
        val vm = PdfViewerViewModel(
            recentsRepository = FakeRecents(),
            openDocument = { Result.success(FakeHandle(2, "doc", mutableListOf())) },
            resolveDisplayName = { "doc" },
            clock = { 0L },
            ioDispatcher = dispatcher,
            cleanupScope = CoroutineScope(SupervisorJob() + dispatcher),
            computeDispatcher = dispatcher,
            extractPageText = { _, _ -> PageTextLayout.Empty },
            editingEngineFactory = { throw UnsatisfiedLinkError("libpdfedit is not built") },
            contentResolverProvider = { throw UnsatisfiedLinkError("libpdfedit is not built") },
        )

        vm.open("uri")
        advanceUntilIdle()

        assertEquals(2, vm.uiState.value.pageCount)
        assertNull(vm.uiState.value.error)
        assertNotNull("the document must stay open", vm.handle.value)
    }

    @Test
    fun apply_reaches_the_editing_engine() = runTest(dispatcher) {
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.onTap(tapOnText, 0, viewport, transform, tolerance)
        runCurrent()
        assertNotNull(vm.selectionState.value)
        vm.onEditText()
        runCurrent()
        assertNotNull(vm.editorState.value)

        // The production path needs a real ContentResolver; attach the same fake
        // engine the ViewModel would have opened.
        vm.attachEditingSessionForTest(engine, EditingHandle(1))

        vm.onApplyEdit("J")
        advanceUntilIdle()

        assertEquals(1, engine.editLineCalls.size)
        assertEquals("H", engine.editLineCalls.single().second)
        assertEquals("J", engine.editLineCalls.single().third)
    }

    @Test
    fun editor_text_comes_from_the_line_objects_not_the_character_boxes() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply {
            lineText = "KOFORIDUA TECHNICAL UNIVERSITY"
            lineObjectCount = 3
        }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        assertEquals(
            "the editor must show the text objects' text with both spaces",
            "KOFORIDUA TECHNICAL UNIVERSITY",
            vm.editorState.value?.originalText,
        )
        assertEquals(3, vm.editorState.value?.lineObjectCount)
    }

    @Test
    fun a_piece_mismatch_is_reported_inside_the_panel() = runTest(dispatcher) {
        val received = mutableListOf<ViewerMessage>()
        val engine = FakeEditingEngine().apply {
            editLineOutcome = com.redraft.pdfedit.LineEditOutcome.TEXT_MISMATCH
        }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        backgroundScope.collectMessages(vm, received)
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        advanceUntilIdle()

        val state = vm.editorState.value
        assertNotNull("the panel must stay open so the message is visible", state)
        assertEquals(
            com.redraft.ui.viewer.EditorEditFailure.PIECES_DO_NOT_ADD_UP,
            state?.applyError,
        )
        assertFalse("the spinner must stop", state?.applyInProgress ?: true)
        assertFalse(
            "Apply problems must not go to the bottom snackbar",
            ViewerMessage.EditTargetAmbiguous in received,
        )
    }

    @Test
    fun a_save_failure_is_reported_inside_the_panel() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply { saveAsCopyResult = false }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        advanceUntilIdle()

        assertNotNull(
            "the failure must be shown in the panel",
            vm.editorState.value?.applyError,
        )
        assertFalse("the panel must stay open", vm.editorState.value?.applyInProgress ?: true)
        assertTrue("the command stack is untouched", engine.setTextCalls.isEmpty())
    }

    @Test
    fun a_line_not_found_is_reported_inside_the_panel() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply { lineObjectCount = 0 }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        advanceUntilIdle()

        val state = vm.editorState.value
        assertNotNull("the panel must stay open so the message is visible", state)
        assertEquals(
            com.redraft.ui.viewer.EditorEditFailure.TARGET_NOT_FOUND,
            state?.applyError,
        )
        assertFalse("the spinner must stop", state?.applyInProgress ?: true)
    }

    @Test
    fun zoom_to_line_with_no_page_sizes_is_noop() = runTest(dispatcher) {
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
        )
        vm.open("uri")
        advanceUntilIdle()

        val initialZoom = vm.uiState.value.zoom
        val initialPanX = vm.uiState.value.panX

        vm.updateSelection(selectionFor("H"))
        vm.zoomToLine(PdfRect(100f, 700f, 200f, 710f), 1000)

        // With no page sizes configured, zoomToLine is a safe no-op
        assertEquals(initialZoom, vm.uiState.value.zoom)
        assertEquals(initialPanX, vm.uiState.value.panX)
    }

    @Test
    fun the_editor_stays_open_until_the_edited_page_is_re_rendered() = runTest(dispatcher) {
        val gate = CompletableDeferred<Boolean>()
        var renderedPage = -1
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
            renderer = EditedPageRenderer { pageIndex, _, _ ->
                renderedPage = pageIndex
                gate.await()
            },
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        runCurrent()

        assertEquals("the edited page is the one re-rendered", 0, renderedPage)
        assertNotNull(
            "the editor must not close before the new pixels exist",
            vm.editorState.value,
        )
        assertTrue(
            "the Apply spinner must keep running",
            vm.editorState.value?.applyInProgress ?: false,
        )
        assertTrue(
            "no command may be committed before the page is visible",
            vm.pastCommands.value.isEmpty(),
        )

        gate.complete(true)
        advanceUntilIdle()

        assertNull("the editor closes once the re-render lands", vm.editorState.value)
        assertEquals(1, vm.pastCommands.value.size)
    }

    @Test
    fun first_apply_bumps_render_version_and_closes_only_after_render() = runTest(dispatcher) {
        val gate = CompletableDeferred<Boolean>()
        val engine = FakeEditingEngine()
        var renderCalls = 0
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
            renderer = EditedPageRenderer { _, _, _ ->
                renderCalls++
                gate.await()
                true
            },
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        assertNotNull("editor opened", vm.editorState.value)

        val versionBefore = vm.renderVersionFlow(0).value
        vm.onApplyEdit("J")
        runCurrent()

        // The renderer gate is held: the editor must stay open until the new
        // pixels exist, and the version must not move before the bitmap exists.
        assertNotNull("panel stays open while render is pending", vm.editorState.value)
        assertTrue("Apply spinner keeps running", vm.editorState.value?.applyInProgress ?: false)
        assertEquals(
            "version must not move until the bitmap exists",
            versionBefore,
            vm.renderVersionFlow(0).value,
        )

        gate.complete(true)
        advanceUntilIdle()

        // New bitmap stored: render version bumps and the editor closes at the
        // same moment the new pixels are on screen (no second render).
        assertTrue("render version bumped after new bitmap stored", vm.renderVersionFlow(0).value > versionBefore)
        assertNull("editor closes once new pixels visible", vm.editorState.value)
        assertEquals("one Apply renders the edited page exactly once", 1, renderCalls)
        assertEquals(1, vm.pastCommands.value.size)
    }

    @Test
    fun a_failed_re_render_keeps_the_editor_open_with_an_error() = runTest(dispatcher) {
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
            renderer = EditedPageRenderer { _, _, _ -> false },
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        advanceUntilIdle()

        val state = vm.editorState.value
        assertNotNull("the panel must stay open so the error is visible", state)
        assertEquals(
            com.redraft.ui.viewer.EditorEditFailure.RERENDER_FAILED,
            state?.applyError,
        )
        assertFalse("the spinner must stop", state?.applyInProgress ?: true)
        assertTrue("no command may be recorded", vm.pastCommands.value.isEmpty())
    }

    @Test
    fun apply_without_formatting_changes_keeps_the_original_object_style() = runTest(dispatcher) {
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        vm.onApplyEdit("J")
        advanceUntilIdle()

        assertEquals(
            "a 0 size override tells native to reuse the object's own size",
            0f,
            engine.lastFontSizePt,
            0.001f,
        )
        assertEquals(
            "an alpha-0 colour override tells native to reuse the object's colour",
            0,
            engine.lastColor,
        )
        assertNull(
            "a null matrix tells native to reuse the object's own origin",
            engine.lastMatrix,
        )
    }

    @Test
    fun a_colour_change_is_applied_in_place_and_undo_restores_the_colour() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply { lineFillColorValue = 0xFF112233.toInt() }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        val opened = vm.editorState.value!!
        assertEquals(
            "the editor starts from the page's own colour, not black",
            0xFF112233.toInt(),
            opened.textColor,
        )

        val red = 0xFFFF0000.toInt()
        vm.updateEditorState(opened.copy(selectedColor = red))
        assertTrue("a colour change can be applied", vm.editorState.value!!.canApply)

        vm.onApplyEdit(opened.draftText)
        advanceUntilIdle()

        assertEquals(
            "a colour change must edit the object in place",
            false,
            engine.lastForceReplace,
        )
        assertEquals(red, engine.lastColor)
        assertTrue(
            "a colour change must not load a bundled font",
            engine.bundledFontCalls.isEmpty(),
        )
        assertEquals(1, vm.pastCommands.value.size)

        vm.onUndo()
        advanceUntilIdle()

        assertEquals("undo edits the colour in place too", false, engine.lastForceReplace)
        assertEquals(
            "undo restores the colour the page had",
            0xFF112233.toInt(),
            engine.lastColor,
        )
    }

    @Test
    fun a_bold_change_keeps_the_pdf_font_and_undo_removes_the_bold() = runTest(dispatcher) {
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        val opened = vm.editorState.value!!
        vm.updateEditorState(opened.copy(selectedBold = true))
        assertTrue("a bold change can be applied", vm.editorState.value!!.canApply)

        vm.onApplyEdit(opened.draftText)
        advanceUntilIdle()

        assertEquals(
            "bold must be drawn onto the line's own text object, not a new one",
            false,
            engine.lastForceReplace,
        )
        assertEquals("bold is a synthetic +1 style delta", 1, engine.lastBoldDelta)
        assertTrue(
            "a bold change must keep the PDF's embedded font",
            engine.bundledFontCalls.isEmpty(),
        )

        vm.onUndo()
        advanceUntilIdle()

        assertEquals("undo takes the style off the same object", false, engine.lastForceReplace)
        assertEquals("undo replays the opposite delta", -1, engine.lastBoldDelta)
        assertTrue(
            "undo must not load a bundled font either",
            engine.bundledFontCalls.isEmpty(),
        )
    }

    @Test
    fun an_italic_change_keeps_the_pdf_font_and_undo_removes_the_italic() = runTest(dispatcher) {
        val engine = FakeEditingEngine()
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        val opened = vm.editorState.value!!
        vm.updateEditorState(opened.copy(selectedItalic = true))

        vm.onApplyEdit(opened.draftText)
        advanceUntilIdle()

        assertEquals(
            "italic must be sheared onto the line's own text object",
            false,
            engine.lastForceReplace,
        )
        assertEquals("italic is a synthetic +1 style delta", 1, engine.lastItalicDelta)
        assertTrue(
            "an italic change must keep the PDF's embedded font",
            engine.bundledFontCalls.isEmpty(),
        )

        vm.onUndo()
        advanceUntilIdle()

        assertEquals("undo replays the opposite italic delta", -1, engine.lastItalicDelta)
        assertTrue(
            "undo must not load a bundled font",
            engine.bundledFontCalls.isEmpty(),
        )
    }

    @Test
    fun the_editor_shows_the_size_pdfium_reports_for_the_text_object() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply { lineFontSize = 11.5f }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        assertEquals(
            "the editor must show the native size, not the character-box estimate",
            11.5f,
            vm.editorState.value?.fontSizePt ?: 0f,
            0.001f,
        )
    }

    @Test
    fun expandedEditRect_growsByFractionOfFontSize_withoutSwappingAxes() {
        // Regression for the "No text objects on the line" failure: the native
        // engine keeps a text object only when >=60% of its own bounds lies in
        // the supplied rect. The char-box union can be tighter than the object
        // bounds, so the rect is expanded by 0.5em horizontally and 0.25em
        // vertically before it reaches the engine.
        val fontSize = 12f
        val chars = listOf(
            CharBox(0, "H", PdfRect(100f, 700f, 110f, 712f), fontSize),
            CharBox(1, "i", PdfRect(110f, 700f, 115f, 712f), fontSize),
        )
        val line = TextLine(
            chars = chars,
            rect = PdfRect(100f, 700f, 115f, 712f),
            fragment = TextFragment(chars, TextStyle(fontSizePt = fontSize, baselineY = 700f)),
        )

        val r = expandedEditRect(line)
        val padX = 0.5f * fontSize  // 6f
        val padY = 0.25f * fontSize // 3f

        assertEquals("minX grown by 0.5em", 100f - padX, r.minX, 0.001f)
        assertEquals("maxX grown by 0.5em", 115f + padX, r.maxX, 0.001f)
        assertEquals("minY grown by 0.25em", 700f - padY, r.minY, 0.001f)
        assertEquals("maxY grown by 0.25em", 712f + padY, r.maxY, 0.001f)
        // Y stays below X in PDF space: no accidental top/bottom swap.
        assertTrue("y axis preserved (bottom < top)", r.minY < r.maxY)
        assertTrue("x axis preserved (left < right)", r.minX < r.maxX)
    }

    @Test
    fun documentGeneration_incrementsOnOpen_andEditedPageGeometryIsNull() = runTest(dispatcher) {
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
        )

        // Initial state
        assertEquals("documentGeneration starts at 0", 0, vm.documentGeneration.value)
        assertNull("editedPageGeometry is null initially", vm.editedPageGeometry.value)

        // Open a document
        vm.open("uri")
        advanceUntilIdle()

        // Document generation should increment exactly once
        assertEquals("documentGeneration increments on open", 1, vm.documentGeneration.value)
        assertNull("editedPageGeometry is null after open (no edit yet)", vm.editedPageGeometry.value)

        // Open another document (simulates openInternal being called again)
        vm.open("uri2")
        advanceUntilIdle()

        // Document generation should increment again
        assertEquals("documentGeneration increments on second open", 2, vm.documentGeneration.value)
        assertNull("editedPageGeometry is null after second open", vm.editedPageGeometry.value)
    }

    @Test
    fun an_unknown_font_name_does_not_force_the_bundled_font() = runTest(dispatcher) {
        val engine = FakeEditingEngine().apply { lineText = "Hello World" }
        val vm = viewModel(
            recents = FakeRecents(),
            opener = { Result.success(FakeHandle(1, "doc", mutableListOf())) },
            extractor = { _, _ -> PageTextLayout.Ready(textLayout()) },
            engine = engine,
        )
        vm.open("uri")
        advanceUntilIdle()
        vm.setEditMode(true)
        vm.updateSelection(selectionFor("H"))
        vm.attachEditingSessionForTest(engine, EditingHandle(1))
        vm.onEditText()
        advanceUntilIdle()

        val state = vm.editorState.value!!
        vm.updateEditorState(state.copy(draftText = "J"))

        assertNull(
            "a font name the binding cannot supply must not force Liberation",
            vm.editorState.value?.fontChangeNotice,
        )
    }

    /** Collects the ViewModel's one-shot messages into [into]. */
    private fun CoroutineScope.collectMessages(
        vm: PdfViewerViewModel,
        into: MutableList<ViewerMessage>,
    ) {
        launch { vm.messages.collect { into += it } }
    }
}
