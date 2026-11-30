package com.redraft.pdf

import android.content.res.AssetManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.redraft.pdfcore.PdfDocumentHandle
import com.redraft.pdfcore.selection.PageTextLayout
import com.redraft.pdfcore.selection.TextLine
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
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
        assertEquals("$assetName: line text", expected.text, actualText)
        assertEquals("$assetName: firstCharIndex", expected.charRange.start, actual.firstCharIndex)
        assertEquals("$assetName: origin x", expected.originPt.first, actual.rect.minX, ORIGIN_TOLERANCE_PT)
        assertEquals("$assetName: origin y", expected.originPt.second, actual.rect.minY, ORIGIN_TOLERANCE_PT)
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
            assertEquals("$assetName: reduced line count", manifest.lines.size, lines.size)
            manifest.lines.zip(lines).forEach { (expected, actual) ->
                assertLineMatches(expected, actual, assetName)
            }
        }
    }

    private companion object {
        const val MANIFEST_SUFFIX = ".expected.json"
        const val ORIGIN_TOLERANCE_PT = 0.5f
        const val SCAN_ONLY_FIXTURE = "scan_only.pdf"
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
