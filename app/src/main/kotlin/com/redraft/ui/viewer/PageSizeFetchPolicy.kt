package com.redraft.ui.viewer

import com.redraft.pdfcore.PdfPageGeometry

/**
 * Policy for deciding whether a page item must fetch geometry from the
 * rendering document. Pure function — no Android dependencies — so it can be
 * unit-tested on the JVM and reasoned about in isolation.
 *
 * Returns true when a JNI call to [DocumentHandle.pageSize] is required.
 *
 * - [sizeGeneration]: the document generation this page's cached size belongs to
 *   (-1 means no cached size yet).
 * - [documentGeneration]: the current document's generation (increments on each
 *   successful open/reopen).
 * - [hasPageSize]: whether the page item already has a non-null [pageSize] state.
 * - [hasEditedPageOverride]: whether the ViewModel has published a fresh
 *   geometry for this page (from the edited page during reopen).
 *
 * Rules:
 * 1. If there is an edited-page override, use it instead of fetching (false).
 * 2. If we have no cached size, we must fetch (true).
 * 3. If the document generation has changed since we cached the size, we must
 *   fetch (true).
 * 4. Otherwise, keep the cached size (false).
 */
fun shouldFetchPageSize(
    sizeGeneration: Int,
    documentGeneration: Int,
    hasPageSize: Boolean,
    hasEditedPageOverride: Boolean,
): Boolean {
    if (hasEditedPageOverride) return false
    if (!hasPageSize) return true
    return sizeGeneration != documentGeneration
}