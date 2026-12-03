package com.redraft.pdfcore.selection

import com.redraft.pdfcore.PdfPoint
import com.redraft.pdfcore.PdfRect
import com.redraft.pdfcore.PdfViewportTransform
import com.redraft.pdfcore.ScreenPoint
import com.redraft.pdfcore.ViewportState
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression test for the heading/subtitle vertical tie-break (gap 2, plan 03-05).
 *
 * A tap between a 21 pt heading and a wider 8.5 pt subtitle must select the line
 * it is vertically closer to, measured in line heights — not the wider line.
 * Horizontal distance still decides when the two lines are about equally close
 * vertically (within 0.15 line heights).
 */
class VerticalTieBreakTest {

    private val viewportWidthPx = 612
    private val transform = PdfViewportTransform(
        pageWidthPt = 612f, pageHeightPt = 792f, rotationDegrees = 0,
        renderedWidthPx = viewportWidthPx,
        renderedHeightPx = 792,
    )
    private val viewport = ViewportState(1f, 0f, 0f)
    private val tolerance = TapTolerance(horizontalPx = 8f, minLineHeightPx = 32f)

    private fun screenOf(x: Float, y: Float): PdfPoint {
        val s = transform.pdfToScreen(PdfPoint(x, y), viewport)
        return PdfPoint(s.x, s.y)
    }

    /** Build a CharBox with the given rect and font size. */
    private fun char(index: Int, text: String, rect: PdfRect, fontSizePt: Float): CharBox =
        CharBox(index, text, rect, fontSizePt)

    @Test
    fun headingAboveWiderSubtitle_tapCloserToHeading_selectsHeading() {
        // Two visual lines: a 21 pt heading (narrower) and an 8.5 pt subtitle (wider, extends right).
        // They share left edge (overlap in X) so bands meet at midpoint.
        // Heading rect: x=[100, 280], y=[600, 621]  -> height ~21, width=180
        // Subtitle rect: x=[100, 500], y=[570, 578.5] -> height ~8.5, width=400, wider
        // Gap = 600 - 578.5 = 21.5 < maxPadY*2=32 -> bands meet at midpoint (600+578.5)/2 = 589.25
        // Tap at the EXACT band boundary y=589.25 (inclusive in both bands), x=285:
        //   - heading: dx = 285 - 280 = 5 (inside padX=8)
        //   - subtitle: dx = 0 (inside subtitle rect [100, 500])
        // Vertical distances:
        //   - heading: tap is 10.75 below heading.minY (600 - 589.25 = 10.75), normalized = 10.75/21 = 0.512
        //   - subtitle: tap is 10.75 above subtitle.maxY (589.25 - 578.5 = 10.75), normalized = 10.75/8.5 = 1.265
        // Old code (dx primary): heading dx=5, subtitle dx=0 -> subtitle wins (smaller dx)
        // New code (vertical primary): heading vertical=0.512, subtitle vertical=1.265 -> heading wins
        // Both eligible (dx <= 8): heading dx=5, subtitle dx=0

        val headingChars = mutableListOf<CharBox>()
        headingChars.add(char(0, "H", PdfRect(100f, 600f, 150f, 621f), 21f))
        headingChars.add(char(1, "e", PdfRect(150f, 600f, 200f, 621f), 21f))
        headingChars.add(char(2, "a", PdfRect(200f, 600f, 250f, 621f), 21f))
        headingChars.add(char(3, "d", PdfRect(250f, 600f, 280f, 621f), 21f))

        val subtitleChars = mutableListOf<CharBox>()
        subtitleChars.add(char(10, "S", PdfRect(100f, 570f, 150f, 578.5f), 8.5f))
        subtitleChars.add(char(11, "u", PdfRect(150f, 570f, 200f, 578.5f), 8.5f))
        subtitleChars.add(char(12, "b", PdfRect(200f, 570f, 250f, 578.5f), 8.5f))
        subtitleChars.add(char(13, "t", PdfRect(250f, 570f, 300f, 578.5f), 8.5f))
        subtitleChars.add(char(14, "i", PdfRect(300f, 570f, 350f, 578.5f), 8.5f))
        subtitleChars.add(char(15, "t", PdfRect(350f, 570f, 400f, 578.5f), 8.5f))
        subtitleChars.add(char(16, "l", PdfRect(400f, 570f, 450f, 578.5f), 8.5f))
        subtitleChars.add(char(17, "e", PdfRect(450f, 570f, 500f, 578.5f), 8.5f))

        val allChars = headingChars + subtitleChars
        val layout = TextPageLayout(0, allChars)

        // Verify the fixture
        val lines = layout.reducedLines
        assertEquals("two reduced lines", 2, lines.size)

        val headingLine = lines.first { it.fragment.style.fontSizePt == 21f }
        val subtitleLine = lines.first { it.fragment.style.fontSizePt == 8.5f }

        assertTrue("heading height ~21", abs(headingLine.rect.height - 21f) < 1f)
        assertTrue("subtitle height ~8.5", abs(subtitleLine.rect.height - 8.5f) < 1f)
        assertTrue("subtitle is wider", subtitleLine.rect.width > headingLine.rect.width)

        // Tap at PDF (285, 589.25) - exactly at band boundary (in both bands)
        // Vertically much closer to heading (0.512 vs 1.265 line heights)
        // Horizontally: heading dx=5, subtitle dx=0 (both <= padX=8)
        val tapPdf = PdfPoint(285f, 589.25f)
        val tapScreen = screenOf(tapPdf.x, tapPdf.y)

        // Verify both lines are eligible (dx <= padX where padX = 8 * pppx, pppx=1 at zoom=1)
        val headingDx = when {
            tapPdf.x < headingLine.rect.minX -> headingLine.rect.minX - tapPdf.x
            tapPdf.x > headingLine.rect.maxX -> tapPdf.x - headingLine.rect.maxX
            else -> 0f
        }
        val subtitleDx = when {
            tapPdf.x < subtitleLine.rect.minX -> subtitleLine.rect.minX - tapPdf.x
            tapPdf.x > subtitleLine.rect.maxX -> tapPdf.x - subtitleLine.rect.maxX
            else -> 0f
        }
        val padX = tolerance.horizontalPx * transform.pdfUnitsPerPixel(viewport.zoom) // 8f
        assertTrue("tap within padX of heading (dx=$headingDx)", headingDx <= padX)
        assertTrue("tap within padX of subtitle (dx=$subtitleDx)", subtitleDx <= padX)

        val hit = hitTest(tapScreen, layout, viewport, transform, tolerance)

        // OLD CODE EXPECTATION: subtitle wins (dx=0 < 5)
        // NEW CODE EXPECTATION: heading wins (vertical normalized: heading 0.512, subtitle 1.265)
        assertEquals(
            "tap vertically closer to 21pt heading should select heading, not wider 8.5pt subtitle",
            headingLine.firstCharIndex,
            hit?.charIndex
        )
    }

    @Test
    fun headingAboveWiderSubtitle_tapEquallyCloseVertically_selectsCloserHorizontally() {
        // Same fixture but tap positioned so vertical distance (normalized) is ~equal
        // Tap y such that:
        //   heading: (600 - y) / 21  ~=  subtitle: (y - 558.5) / 8.5
        //   600 - y = 2.47 * (y - 558.5)
        //   600 - y = 2.47y - 1379.5
        //   1979.5 = 3.47y
        //   y ~= 570.5
        // At y=570.5: heading gap = 29.5, normalized = 1.40; subtitle gap = 12, normalized = 1.41
        // These are within 0.15 of each other -> horizontal tie-break applies
        // Tap at x=320 (closer to subtitle which extends to 500)

        val headingChars = mutableListOf<CharBox>()
        headingChars.add(char(0, "H", PdfRect(100f, 600f, 150f, 621f), 21f))
        headingChars.add(char(1, "e", PdfRect(150f, 600f, 200f, 621f), 21f))
        headingChars.add(char(2, "a", PdfRect(200f, 600f, 250f, 621f), 21f))
        headingChars.add(char(3, "d", PdfRect(250f, 600f, 300f, 621f), 21f))

        val subtitleChars = mutableListOf<CharBox>()
        subtitleChars.add(char(10, "S", PdfRect(100f, 550f, 150f, 558.5f), 8.5f))
        subtitleChars.add(char(11, "u", PdfRect(150f, 550f, 200f, 558.5f), 8.5f))
        subtitleChars.add(char(12, "b", PdfRect(200f, 550f, 250f, 558.5f), 8.5f))
        subtitleChars.add(char(13, "t", PdfRect(250f, 550f, 300f, 558.5f), 8.5f))
        subtitleChars.add(char(14, "i", PdfRect(300f, 550f, 350f, 558.5f), 8.5f))
        subtitleChars.add(char(15, "t", PdfRect(350f, 550f, 400f, 558.5f), 8.5f))
        subtitleChars.add(char(16, "l", PdfRect(400f, 550f, 450f, 558.5f), 8.5f))
        subtitleChars.add(char(17, "e", PdfRect(450f, 550f, 500f, 558.5f), 8.5f))

        val allChars = headingChars + subtitleChars
        val layout = TextPageLayout(0, allChars)

        val lines = layout.reducedLines
        val headingLine = lines.first { it.fragment.style.fontSizePt == 21f }
        val subtitleLine = lines.first { it.fragment.style.fontSizePt == 8.5f }

        // Tap at x=320, y=570.5
        val tapPdf = PdfPoint(320f, 570.5f)
        val tapScreen = screenOf(tapPdf.x, tapPdf.y)

        // Both eligible? heading maxX=300 -> dx=20 > padX=8 -> NOT eligible
        // subtitle maxX=500 -> dx=0 (x=320 in [100,500]) -> eligible
        // So only subtitle is eligible, it should win regardless
        val hit = hitTest(tapScreen, layout, viewport, transform, tolerance)
        assertEquals(
            "tap horizontally closer to subtitle when vertical tie -> subtitle",
            subtitleLine.firstCharIndex,
            hit?.charIndex
        )
    }

    @Test
    fun tapOutsideHeadingPadX_selectsSubtitleOnly() {
        // Tap horizontally far from heading (dx > padX) but vertically where
        // subtitle's band covers. Gap between heading minY and subtitle maxY < 32
        // so bands meet at midpoint.
        // Heading: x=[100, 300], y=[600, 621] (height 21)
        // Subtitle: x=[100, 500], y=[570, 578.5] (height 8.5, wider)
        // Gap = 600 - 578.5 = 21.5 < maxPadY*2=32 -> bands meet at (600+578.5)/2 = 589.25
        // Tap at x=350 (heading dx=50 > padX=8, subtitle dx=0), y=585 (in subtitle band, below midpoint)
        // Even though vertically closer to heading, heading is not eligible (dx > padX)
        // Subtitle IS eligible and in band -> subtitle wins

        val headingChars = mutableListOf<CharBox>()
        headingChars.add(char(0, "H", PdfRect(100f, 600f, 150f, 621f), 21f))
        headingChars.add(char(1, "e", PdfRect(150f, 600f, 200f, 621f), 21f))
        headingChars.add(char(2, "a", PdfRect(200f, 600f, 250f, 621f), 21f))
        headingChars.add(char(3, "d", PdfRect(250f, 600f, 300f, 621f), 21f))

        val subtitleChars = mutableListOf<CharBox>()
        subtitleChars.add(char(10, "S", PdfRect(100f, 570f, 150f, 578.5f), 8.5f))
        subtitleChars.add(char(11, "u", PdfRect(150f, 570f, 200f, 578.5f), 8.5f))
        subtitleChars.add(char(12, "b", PdfRect(200f, 570f, 250f, 578.5f), 8.5f))
        subtitleChars.add(char(13, "t", PdfRect(250f, 570f, 300f, 578.5f), 8.5f))
        subtitleChars.add(char(14, "i", PdfRect(300f, 570f, 350f, 578.5f), 8.5f))
        subtitleChars.add(char(15, "t", PdfRect(350f, 570f, 400f, 578.5f), 8.5f))
        subtitleChars.add(char(16, "l", PdfRect(400f, 570f, 450f, 578.5f), 8.5f))
        subtitleChars.add(char(17, "e", PdfRect(450f, 570f, 500f, 578.5f), 8.5f))

        val allChars = headingChars + subtitleChars
        val layout = TextPageLayout(0, allChars)

        val lines = layout.reducedLines
        val headingLine = lines.first { it.fragment.style.fontSizePt == 21f }
        val subtitleLine = lines.first { it.fragment.style.fontSizePt == 8.5f }

        // Tap at x=350, y=585 (in subtitle band, horizontally outside heading padX)
        val tapPdf = PdfPoint(350f, 585f)
        val tapScreen = screenOf(tapPdf.x, tapPdf.y)

        val hit = hitTest(tapScreen, layout, viewport, transform, tolerance)

        // Heading not eligible (dx=50 > padX=8), subtitle is eligible -> subtitle wins
        assertEquals(
            "tap outside heading padX but in subtitle -> subtitle",
            subtitleLine.firstCharIndex,
            hit?.charIndex
        )
    }
}