package com.redraft.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class PageSizeFetchPolicyTest {

    @Test
    fun newDocumentWithoutSize_fetches() {
        // sizeGeneration = -1 (no cached size), documentGeneration = 0, no size, no override
        assertEquals(true, shouldFetchPageSize(-1, 0, false, false))
    }

    @Test
    fun sameGenerationWithSize_noFetch() {
        // sizeGeneration = 5, documentGeneration = 5, has size, no override
        assertEquals(false, shouldFetchPageSize(5, 5, true, false))
    }

    @Test
    fun editedPageOverride_noFetch() {
        // override present, regardless of other fields
        assertEquals(false, shouldFetchPageSize(-1, 0, false, true))
        assertEquals(false, shouldFetchPageSize(5, 10, false, true))
        assertEquals(false, shouldFetchPageSize(5, 5, true, true))
    }

    @Test
    fun generationChanged_fetches() {
        // sizeGeneration = 5, documentGeneration = 6 (new document), has size, no override
        assertEquals(true, shouldFetchPageSize(5, 6, true, false))
        // sizeGeneration = 5, documentGeneration = 10, has size, no override
        assertEquals(true, shouldFetchPageSize(5, 10, true, false))
    }
}