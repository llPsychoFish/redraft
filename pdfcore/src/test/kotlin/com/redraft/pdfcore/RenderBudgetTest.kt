package com.redraft.pdfcore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RenderBudgetTest {

    @Test
    fun `a normal page is left untouched`() {
        val size = clampRenderSize(1080, 1397)
        assertEquals(1080, size.widthPx)
        assertEquals(1397, size.heightPx)
    }

    @Test
    fun `a 5x page is clamped below the draw limit`() {
        val size = clampRenderSize(14_400, 18_600)
        val bytes = size.widthPx.toLong() * size.heightPx * 4
        assertTrue("bytes=$bytes", bytes <= MAX_RENDER_PIXELS.toLong() * 4)
        assertTrue(size.widthPx <= MAX_RENDER_EDGE_PX)
    }

    @Test
    fun `clamping preserves the aspect ratio`() {
        val size = clampRenderSize(10_000, 20_000)
        val original = 10_000.0 / 20_000.0
        val clamped = size.widthPx.toDouble() / size.heightPx
        assertEquals(original, clamped, 0.01)
    }

    @Test
    fun `a degenerate request still produces a positive size`() {
        val size = clampRenderSize(0, 0)
        assertTrue(size.widthPx > 0 && size.heightPx > 0)
    }
}
