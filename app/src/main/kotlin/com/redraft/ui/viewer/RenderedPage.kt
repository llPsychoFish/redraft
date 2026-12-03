package com.redraft.ui.viewer

import android.graphics.Bitmap

/**
 * A page as it is actually rendered: the bitmap on screen, the zoom bucket
 * that bitmap was rendered at, and the render version that produced it.
 *
 * The bucket deliberately lags the live zoom during a gesture. A re-render
 * only happens once the pinch settles (D-09), so this pair is the single
 * source of truth for "what is on screen right now". The live zoom is
 * applied on top as a uniform transform, which is what keeps the page from
 * blanking or being stretched at a bucket boundary.
 */
data class RenderedPage(
    val bitmap: Bitmap,
    val bucket: Int,
    // Default keeps older constructions valid. Page items must always pass the
    // current renderVersion: an unversioned (-1) entry would let a stale bitmap
    // win the freshness check (T-04-01).
    val version: Int = -1,
)

/**
 * Decides whether the page item must render the page itself.
 *
 * A fresh, version-tagged bitmap published by the ViewModel wins immediately —
 * the item must never start a competing render for the same edit. When there is
 * no fresh bitmap, the old pixels already on screen still win if they are for
 * the target bucket at the current render version: that keeps the page visible
 * (no grey placeholder) while Apply publishes the new bitmap. Only a genuine
 * mismatch renders locally.
 */
fun needsLocalRender(
    renderedBucket: Int,
    renderedVersion: Int,
    targetBucket: Int,
    renderVersion: Int,
    freshBitmapAvailable: Boolean,
): Boolean = when {
    freshBitmapAvailable -> false
    renderedBucket == targetBucket && renderedVersion == renderVersion -> false
    else -> true
}

/**
 * The zoom factor a bitmap of [bucket] was rendered at.
 *
 * Pure function (no Android types) so the display-scale invariant can be
 * unit-tested on the JVM.
 */
fun renderedZoomForBucket(bucket: Int): Float = Z_00_SCALE_BUCKETS[bucket]

/**
 * The uniform scale to apply on top of the rendered page so that it matches
 * [liveZoom].
 *
 * The scale is derived from the RENDERED bucket — the bucket the bitmap on
 * screen was actually rendered at — and not from the live bucket. It is a
 * single value: the same number feeds `scaleX` and `scaleY`, because an
 * unequal pair is an aspect-ratio stretch (gap G-01-5).
 */
fun uniformDisplayScale(liveZoom: Float, renderedBucket: Int): Float =
    liveZoom / renderedZoomForBucket(renderedBucket)
