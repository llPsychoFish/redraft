package com.redraft.pdf

import android.content.res.AssetManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redraft.pdfcore.PdfDocumentHandle
import com.redraft.pdfcore.PdfRect
import com.redraft.pdfcore.selection.PageTextLayout
import com.redraft.pdfcore.selection.TextLine
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented, manifest-driven assertions over the seven generated Phase 2 fixtures.
 *
 * Every fixture PDF is opened through [PdfDocumentHandle] and every assertion is
 * bound to the values decoded from its `.expected.json` sidecar: this is a real
 * PDFium extraction check, not a log-only probe. Fixture bytes and sidecars are
 * treated as data — parsed with Android's built-in `org.json`, never evaluated.
 */
@RunWith(AndroidJUnit4::class)
class TextExtractionTest {

    private data class ExpectedLine(
        val text: String,
        val originPt: Pair<Float, Float>,
        val widthPt: Float,
        val heightPt: Float,
        val charRange: IntRange,
    )

    private data class ExtractionManifest(val lines: List<ExpectedLine>)

    private fun readManifest(assets: AssetManager, pdfName: String): ExtractionManifest {
        val json = assets.open(pdfName + MANIFEST_SUFFIX).use { stream ->
            JSONObject(String(stream.readBytes(), StandardCharsets.UTF_8))
        }
        val entries = json.getJSONArray("lines")
        val lines = (0 until entries.length()).map { index ->
            val entry = entries.getJSONObject(index)
            val origin = entry.getJSONArray("originPt")
            val range = entry.getJSONArray("charRange")
            ExpectedLine(
                text = entry.getString("text"),
                originPt = origin.getDouble(0).toFloat() to origin.getDouble(1).toFloat(),
                widthPt = entry.getDouble("widthPt").toFloat(),
                heightPt = entry.getDouble("heightPt").toFloat(),
                charRange = range.getInt(0)..range.getInt(1),
            )
        }
        return ExtractionManifest(lines)
    }

    /** Opens one fixture on IO, extracts page 0, and closes the native handle in `finally`. */
    private fun extractPage(assets: AssetManager, pdfName: String): PageTextLayout =
        runBlocking(Dispatchers.IO) {
            val bytes = assets.open(pdfName).use { it.readBytes() }
            val handle = PdfDocumentHandle.open(bytes)
            try {
                val geometry = handle.pageSize(0)
                handle.pageTextLayout(0, geometry)
            } finally {
                handle.close()
            }
        }

    private fun assertLineMatches(expected: ExpectedLine, actual: TextLine, assetName: String) {
        val actualText = actual.chars.joinToString("") { it.text }
        // A separator synthesised between two text objects stays on the preceding
        // reduced line, so compare the glyph text without that trailing space.
        assertEquals("$assetName: line text", expected.text, actualText.trimEnd())
        // PDFium synthesises separators between text objects and line breaks, so
        // the sidecar's char range is an inclusive window, not an exact index.
        assertTrue(
            "$assetName: firstCharIndex ${actual.firstCharIndex} outside manifest range ${expected.charRange}",
            actual.firstCharIndex in expected.charRange,
        )
        assertOriginMatches(expected, actual.rect, assetName)
    }

    /**
     * The sidecar stores the text-matrix origin and the font's full advance size.
     * PDFium returns glyph *ink* boxes inset by side bearings, so raw box edges
     * are not equal to that origin. Bracket the origin between the left inset
     * and the right inset derived from the manifest width instead.
     */
    private fun assertOriginMatches(expected: ExpectedLine, rect: PdfRect, assetName: String) {
        assertTrue(
            "$assetName: line x origin ${expected.originPt.first} not bracketed by glyph box " +
                "(${rect.minX}, ${rect.maxX}) and manifest width ${expected.widthPt}",
            expected.originPt.first >= rect.minX - INK_INSET_TOLERANCE_PT &&
                expected.originPt.first <= rect.maxX - expected.widthPt + INK_INSET_TOLERANCE_PT,
        )
        assertTrue(
            "$assetName: line y origin ${expected.originPt.second} not bracketed by glyph box " +
                "(${rect.minY}, ${rect.maxY}) and manifest height ${expected.heightPt}",
            expected.originPt.second >= rect.minY - VERTICAL_INK_TOLERANCE_PT &&
                expected.originPt.second <= rect.maxY - expected.heightPt + VERTICAL_INK_TOLERANCE_PT,
        )
    }

    @Test
    fun fragmentedRunsMerge_yieldsOneLineWithExpectedOrigin() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val assetName = "fragmented_runs.pdf"
        val manifest = readManifest(assets, assetName)
        assertEquals("$assetName: manifest line count", 1, manifest.lines.size)

        val layout = extractPage(assets, assetName)
        assertTrue(
            "$assetName: expected Ready layout, got ${layout::class.simpleName}",
            layout is PageTextLayout.Ready,
        )
        val lines = (layout as PageTextLayout.Ready).layout.reducedLines
        assertEquals("$assetName: reduced line count", 1, lines.size)
        assertLineMatches(manifest.lines[0], lines[0], assetName)
    }

    @Test
    fun allSevenFixtures_matchManifestLineCountsTextAndOrigins() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        for (assetName in ALL_FIXTURES) {
            val manifest = readManifest(assets, assetName)
            val layout = extractPage(assets, assetName)

            if (assetName == SCAN_ONLY_FIXTURE) {
                assertTrue(
                    "$assetName: empty sidecar was not read",
                    manifest.lines.isEmpty(),
                )
                assertTrue(
                    "$assetName: expected Empty layout, got ${layout::class.simpleName}",
                    layout is PageTextLayout.Empty,
                )
                continue
            }

            assertTrue("$assetName: manifest must not be empty", manifest.lines.isNotEmpty())
            assertTrue(
                "$assetName: expected Ready layout, got ${layout::class.simpleName}",
                layout is PageTextLayout.Ready,
            )
            val lines = (layout as PageTextLayout.Ready).layout.reducedLines
            if (assetName == TABLE_FIXTURE) {
                assertTableRows(manifest, lines, assetName)
            } else {
                assertEquals("$assetName: reduced line count", manifest.lines.size, lines.size)
                manifest.lines.zip(lines).forEach { (expected, actual) ->
                    assertLineMatches(expected, actual, assetName)
                }
            }
        }
    }

    /**
     * In the generated table PDFium synthesises a separator in the 0.8 em cell
     * gutter, so the reducer sees a word gap there and keeps both cells of a row
     * on one visual line. Assert the row-level result against the two manifest
     * cells instead of expecting one reduced line per cell.
     */
    private fun assertTableRows(
        manifest: ExtractionManifest,
        lines: List<TextLine>,
        assetName: String,
    ) {
        val rows = manifest.lines.groupBy { it.originPt.second }.values.toList()
        assertEquals("$assetName: manifest must hold three rows", 3, rows.size)
        assertEquals("$assetName: reduced row count", rows.size, lines.size)
        rows.zip(lines).forEachIndexed { rowIndex, (cells, line) ->
            val actualText = line.chars.joinToString("") { it.text }.trimEnd()
            assertEquals(
                "$assetName: row $rowIndex text",
                cells.joinToString(" ") { it.text },
                actualText,
            )
            val left = cells.first()
            val right = cells.last()
            assertTrue(
                "$assetName: row $rowIndex firstCharIndex outside first cell range",
                line.firstCharIndex in left.charRange,
            )
            assertTrue(
                "$assetName: row $rowIndex must start at the first cell origin",
                line.rect.minX >= left.originPt.first - INK_INSET_TOLERANCE_PT &&
                    line.rect.minX <= left.originPt.first + INK_INSET_TOLERANCE_PT,
            )
            assertTrue(
                "$assetName: row $rowIndex must cover the second cell",
                line.rect.maxX >= right.originPt.first + right.widthPt - INK_INSET_TOLERANCE_PT,
            )
            assertTrue(
                "$assetName: row $rowIndex baseline must cross the manifest y origin",
                line.rect.minY <= left.originPt.second && line.rect.maxY >= left.originPt.second,
            )
        }
    }

    @Test
    fun twoColumns_separatesColumnsAndScanOnlyReturnsEmpty() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets

        // A green result must be backed by sidecars that were actually parsed.
        for (assetName in ALL_FIXTURES) {
            if (assetName == SCAN_ONLY_FIXTURE) continue
            val manifest = readManifest(assets, assetName)
            assertTrue(
                "$assetName: text-bearing manifest is empty — sidecar was not read",
                manifest.lines.isNotEmpty() && manifest.lines.first().text.isNotBlank(),
            )
        }

        val twoColumns = "two_columns.pdf"
        val manifest = readManifest(assets, twoColumns)
        val xOrigins = manifest.lines.map { it.originPt.first }.distinct().sorted()
        assertEquals("$twoColumns: expected exactly two column x origins", 2, xOrigins.size)
        val leftOrigin = xOrigins[0]
        val rightOrigin = xOrigins[1]
        val columnBoundary = (leftOrigin + rightOrigin) / 2f

        val layout = extractPage(assets, twoColumns)
        assertTrue(
            "$twoColumns: expected Ready layout, got ${layout::class.simpleName}",
            layout is PageTextLayout.Ready,
        )
        val lines = (layout as PageTextLayout.Ready).layout.reducedLines
        assertEquals("$twoColumns: reduced line count", manifest.lines.size, lines.size)
        var leftLines = 0
        var rightLines = 0
        for (line in lines) {
            val isLeft = line.rect.minX < columnBoundary
            val origin = if (isLeft) leftOrigin else rightOrigin
            assertTrue(
                "$twoColumns: line glyph box must start in the $origin pt manifest x band " +
                    "(rect.minX=${line.rect.minX})",
                line.rect.minX >= origin - INK_INSET_TOLERANCE_PT &&
                    line.rect.minX <= origin + INK_INSET_TOLERANCE_PT,
            )
            assertFalse(
                "$twoColumns: a reduced line spans both column bands",
                isLeft && line.rect.maxX > columnBoundary,
            )
            if (isLeft) leftLines++ else rightLines++
        }
        assertTrue("$twoColumns: left column lost its lines", leftLines > 0)
        assertTrue("$twoColumns: right column lost its lines", rightLines > 0)

        val scanManifest = readManifest(assets, SCAN_ONLY_FIXTURE)
        assertTrue(
            "$SCAN_ONLY_FIXTURE: empty sidecar was not read",
            scanManifest.lines.isEmpty(),
        )
        val scanLayout = extractPage(assets, SCAN_ONLY_FIXTURE)
        assertTrue(
            "$SCAN_ONLY_FIXTURE: expected Empty layout, got ${scanLayout::class.simpleName}",
            scanLayout is PageTextLayout.Empty,
        )
    }

    private companion object {
        const val MANIFEST_SUFFIX = ".expected.json"
        const val INK_INSET_TOLERANCE_PT = 2f
        const val VERTICAL_INK_TOLERANCE_PT = 4f
        const val SCAN_ONLY_FIXTURE = "scan_only.pdf"
        const val TABLE_FIXTURE = "table.pdf"
        val ALL_FIXTURES = listOf(
            "fragmented_runs.pdf",
            "two_columns.pdf",
            "table.pdf",
            "list_bulleted.pdf",
            "list_lettered.pdf",
            "justified.pdf",
            SCAN_ONLY_FIXTURE,
        )
    }
}
