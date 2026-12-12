package com.owlex.ai.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {

    @Test
    fun newerPatchIsNewer() {
        assertTrue(UpdateChecker.compareVersions("1.0.12", "1.0.9") > 0)
    }

    @Test
    fun equalVersionsCompareEqual() {
        assertEquals(0, UpdateChecker.compareVersions("1.0.3", "1.0.3"))
    }

    @Test
    fun suffixIsIgnored() {
        assertEquals(0, UpdateChecker.compareVersions("1.0.3-dev", "1.0.3"))
    }

    @Test
    fun missingSegmentsCountAsZero() {
        assertEquals(0, UpdateChecker.compareVersions("1.0", "1.0.0"))
    }

    @Test
    fun releaseApkIsPreferred() {
        assertEquals(
            "owlexai-1.0.4.apk",
            UpdateChecker.selectAsset(listOf("other.apk", "owlexai-1.0.4.apk"))
        )
    }

    @Test
    fun noApkMeansNoAsset() {
        assertNull(UpdateChecker.selectAsset(emptyList()))
    }
}
