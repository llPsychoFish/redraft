package com.redraft

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        // The package name is the manifest applicationId (com.rhemnik.redraft),
        // which is allowed to differ from the namespace (com.redraft). Compare
        // against BuildConfig so the test tracks the manifest.
        assertEquals(BuildConfig.APPLICATION_ID, appContext.packageName)
    }
}
