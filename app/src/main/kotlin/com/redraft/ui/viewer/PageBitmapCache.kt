package com.redraft.ui.viewer

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.Choreographer
import kotlin.math.abs

data class PageKey(val pageIndex: Int, val scaleBucket: Int)

/**
 * Quantized zoom ladder. Every render is bucketed to one of these zoom levels
 * so small zoom changes reuse cached bitmaps instead of thrashing the cache
 * (decision D-10). Values are the bucket zoom factors; the index is the
 * `scaleBucket` in [PageKey].
 */
val Z_00_SCALE_BUCKETS = listOf(0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f, 5f)

fun scaleBucketForZoom(zoom: Float): Int {
    var bestIndex = 0
    var bestDelta = Float.MAX_VALUE
    Z_00_SCALE_BUCKETS.forEachIndexed { index, bucket ->
        val delta = abs(bucket - zoom)
        if (delta < bestDelta) {
            bestDelta = delta
            bestIndex = index
        }
    }
    return bestIndex
}

/**
 * Byte-sized LRU of rendered page bitmaps (decision D-10, threats T-03-01/T-03-02).
 *
 * Keyed by `(pageIndex, scaleBucket)` and bounded by total bitmap bytes rather
 * than entry count.
 *
 * A bitmap has two independent owners, and it is recycled only once *both* have
 * let go:
 *
 *  - the **cache** — one claim per LRU slot the bitmap sits in;
 *  - the **drawer** — one claim per viewer item currently painting it.
 *
 * Recycling a bitmap that is still on screen is a use-after-free (CWE-416)
 * that crashes the draw pass with `Canvas: trying to use a recycled bitmap`
 * (T-03-02). It is easy to hit here: a single high-zoom page bitmap can be
 * larger than the whole byte budget, so the LRU evicts it the instant it is
 * inserted — while it is the bitmap on screen.
 *
 * The two claims are counted separately so a re-render that swaps the bitmap
 * under a key cannot release the claim held by the drawer that is still
 * painting the previous bitmap.
 */
/** Sentinel meaning "accept whatever version is cached" (no version check). */
private const val VERSION_ANY = -1

class PageBitmapCache(
    maxBytes: Long = Runtime.getRuntime().maxMemory() / 8,
    private val mainHandler: Handler? = try { Handler(Looper.getMainLooper()) } catch (_: Throwable) { null },
) {

    private val refs = BitmapRefTracker<Bitmap>()

    /** Bitmaps nothing references any more, waiting to be freed safely. */
    private val pendingRecycle = LinkedHashSet<Bitmap>()

    /** Pages that have been invalidated and need cross-fade on next render. */
    private val invalidatedPages = mutableSetOf<Int>()

    /** Render version that produced each cached bitmap; a mismatch means stale. */
    private val pageVersions = mutableMapOf<PageKey, Int>()

    private var recycled = 0
    private var recycleScheduled = false
    private var framesToWait = 0

    private val lru = object : LruCache<PageKey, Bitmap>(
        maxBytes.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt(),
    ) {
        override fun sizeOf(key: PageKey, value: Bitmap): Int = value.allocationByteCount

        override fun entryRemoved(
            evicted: Boolean,
            key: PageKey,
            oldValue: Bitmap,
            newValue: Bitmap?,
        ) {
            // oldValue left the LRU. When the very same instance is re-inserted
            // as newValue its cache claim carries over instead of being dropped
            // and re-taken.
            if (oldValue !== newValue) {
                refs.releaseFromCache(oldValue)
                recycleIfUnreferenced(oldValue)
            }
        }
    }

    val recycledCount: Int
        get() = synchronized(lru) { recycled }

    /** The total byte size of every bitmap the LRU currently holds. */
    val sizeBytes: Long
        get() = synchronized(lru) { lru.size().toLong() }

    /**
     * Returns the cached bitmap for [key], or null when it has not been
     * rendered yet.
     *
     * When [expectedVersion] is not [VERSION_ANY], the bitmap is only returned
     * if it was produced by that render version; a mismatch means the bitmap
     * belongs to a previous handle/version and is treated as "not rendered".
     * No claim is taken here: the drawer takes its display claim in
     * [retainDisplay] for the bitmap it actually paints.
     */
    fun acquire(key: PageKey, expectedVersion: Int = VERSION_ANY): Bitmap? {
        synchronized(lru) {
            val b = lru.get(key)
            if (b == null) return null
            if (expectedVersion != VERSION_ANY && pageVersions[key] != expectedVersion) return null
            return b
        }
    }

    /**
     * Returns any cached bitmap for [pageIndex], whatever the zoom bucket.
     *
     * Used after an edit to re-render at the size the page was last drawn at;
     * the exact bucket may have been evicted while another one survives.
     */
    fun acquireAny(pageIndex: Int): Bitmap? {
        synchronized(lru) {
            return try {
                lru.snapshot().entries
                    .firstOrNull { it.key.pageIndex == pageIndex }
                    ?.value
            } catch (_: Throwable) {
                // Ignore unmocked android.util.LruCache in JVM unit tests
                null
            }
        }
    }

    /**
     * Stores [bitmap] as the rendering for [key] produced by [version].
     *
     * The cache claim is taken before the bitmap enters the LRU, so a
     * high-zoom bitmap that exceeds the whole byte budget and is evicted
     * immediately still has a claim that the drawer can add to.
     */
    fun put(key: PageKey, bitmap: Bitmap, version: Int = VERSION_ANY) {
        synchronized(lru) {
            val existing = lru.get(key)
            // Re-storing the very same instance keeps the slot's claim; taking
            // another one would leak it.
            if (existing !== bitmap) {
                refs.retainForCache(bitmap)
            }
            pageVersions[key] = version
            lru.put(key, bitmap)
        }
    }

    /**
     * Takes a display claim: a drawer is painting [bitmap] right now.
     *
     * The claim is released by [releaseDisplay] when that drawer stops
     * painting it. The bitmap may be evicted from the LRU in the meantime; it
     * is recycled only once this claim is gone as well.
     */
    fun retainDisplay(bitmap: Bitmap) {
        synchronized(lru) {
            refs.retainForDisplay(bitmap)
        }
    }

    /** Releases a display claim taken by [retainDisplay]. */
    fun releaseDisplay(bitmap: Bitmap) {
        synchronized(lru) {
            refs.releaseFromDisplay(bitmap)
            recycleIfUnreferenced(bitmap)
        }
    }

    /** Drops every cached bitmap; used when the document is closed. */
    fun recycleAll() {
        synchronized(lru) {
            try {
                lru.evictAll()
            } catch (_: Throwable) {
                // Ignore unmocked android.util.LruCache in JVM unit tests
            }
        }
        invalidatedPages.clear()
        pageVersions.clear()
    }

    /**
     * Invalidates all cached bitmaps for [pageIndex] across all zoom buckets.
     * Marks the page for cross-fade on next render.
     * Called after an edit commits and the rendering document is reopened.
     */
    fun invalidatePage(pageIndex: Int) {
        synchronized(lru) {
            try {
                val keysToRemove = lru.snapshot().keys.filter { it.pageIndex == pageIndex }
                for (key in keysToRemove) {
                    val bitmap = lru.get(key)
                    if (bitmap != null) {
                        refs.releaseFromCache(bitmap)
                        recycleIfUnreferenced(bitmap)
                    }
                    lru.remove(key)
                    pageVersions.remove(key)
                }
                invalidatedPages.add(pageIndex)
            } catch (_: Throwable) {
                // Ignore unmocked android.util.LruCache in JVM unit tests
            }
        }
    }

    /**
     * Checks if a page was invalidated and needs cross-fade.
     * Clears the flag after checking.
     */
    fun checkAndClearInvalidated(pageIndex: Int): Boolean {
        synchronized(lru) {
            return invalidatedPages.remove(pageIndex)
        }
    }

    /**
     * A bitmap nothing references any more is queued for recycling.
     *
     * The free is deferred by a couple of frames: the frame that last drew the
     * bitmap may still be in flight on the render thread, and freeing the pixel
     * data underneath it is a use-after-free even when the app itself no longer
     * references the bitmap.
     */
    private fun recycleIfUnreferenced(bitmap: Bitmap) {
        if (!refs.isUnreferenced(bitmap)) return
        pendingRecycle.add(bitmap)
        if (recycleScheduled) return
        recycleScheduled = true
        framesToWait = RECYCLE_DELAY_FRAMES
        scheduleRecycleFlush()
    }

    private fun scheduleRecycleFlush() {
        val handler = mainHandler
        if (handler == null) {
            recycleScheduled = false
            flushPendingRecycle()
            return
        }
        handler.post {
            Choreographer.getInstance().postFrameCallback {
                if (framesToWait > 0) {
                    framesToWait--
                    scheduleRecycleFlush()
                    return@postFrameCallback
                }
                recycleScheduled = false
                flushPendingRecycle()
            }
        }
    }

    private fun flushPendingRecycle() {
        synchronized(lru) {
            val iterator = pendingRecycle.iterator()
            while (iterator.hasNext()) {
                val bitmap = iterator.next()
                // Re-check: the bitmap may have been re-referenced in between.
                // Drop it from the queue either way — if it is referenced again
                // it gets queued anew when that claim is released.
                if (!refs.isUnreferenced(bitmap)) {
                    iterator.remove()
                    continue
                }
                iterator.remove()
                refs.forget(bitmap)
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                    recycled++
                }
            }
        }
    }

    private companion object {
        /**
         * Frames to wait before freeing a bitmap. The frame that last drew it
         * may still be queued on the render thread.
         */
        const val RECYCLE_DELAY_FRAMES = 2
    }
}
