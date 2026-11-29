package com.ysiken.music.data.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticVersionTest {

    @Test
    fun testParseStandardVersion() {
        val v = SemanticVersion.parse("1.2.3")
        assertNotNull(v)
        assertEquals(1, v!!.major)
        assertEquals(2, v.minor)
        assertEquals(3, v.patch)
        assertFalse(v.isPreRelease)
    }

    @Test
    fun testParseWithVPrefix() {
        val v = SemanticVersion.parse("v2.0.1")
        assertNotNull(v)
        assertEquals(2, v!!.major)
        assertEquals(0, v.minor)
        assertEquals(1, v.patch)
        assertFalse(v.isPreRelease)
    }

    @Test
    fun testParseMajorMinorOnly() {
        val v = SemanticVersion.parse("v1.5")
        assertNotNull(v)
        assertEquals(1, v!!.major)
        assertEquals(5, v.minor)
        assertEquals(0, v.patch)
    }

    @Test
    fun testVersionComparison() {
        val v100 = SemanticVersion.parse("1.0.0")!!
        val v101 = SemanticVersion.parse("1.0.1")!!
        val v110 = SemanticVersion.parse("1.1.0")!!
        val v200 = SemanticVersion.parse("2.0.0")!!

        assertTrue(v101 > v100)
        assertTrue(v110 > v101)
        assertTrue(v200 > v110)
        assertEquals(0, v100.compareTo(SemanticVersion.parse("v1.0.0")!!))
    }

    @Test
    fun testPreReleaseComparison() {
        val stable = SemanticVersion.parse("1.0.0")!!
        val rc = SemanticVersion.parse("1.0.0-rc1")!!

        // Kararlı sürüm pre-release'den büyüktür
        assertTrue(stable > rc)
    }

    @Test
    fun buildMetadataIsParsedButDoesNotChangePrecedence() {
        val version = SemanticVersion.parse("v1.2.3+build.12.sha")!!
        assertEquals("build.12.sha", version.buildMetadata)
        assertEquals(0, version.compareTo(SemanticVersion.parse("1.2.3+build.13")!!))
    }

    @Test
    fun standardPrereleaseIdentifiersUseSemverOrdering() {
        val alpha = SemanticVersion.parse("1.0.0-alpha.2")!!
        val numericLater = SemanticVersion.parse("1.0.0-alpha.10")!!
        val releaseCandidate = SemanticVersion.parse("1.0.0-rc.1")!!

        assertTrue(alpha < numericLater)
        assertTrue(numericLater < releaseCandidate)
    }

    @Test
    fun parserRejectsTrailingGarbageAndInvalidNumericPrerelease() {
        assertEquals(null, SemanticVersion.parse("1.2.3+metadata trailing"))
        assertEquals(null, SemanticVersion.parse("1.2.3-alpha.01"))
    }

    @Test
    fun ignoredTagNormalizationRemovesOptionalPrefixAndWhitespace() {
        assertEquals(normalizeVersionTag("  V1.2.3 "), normalizeVersionTag("1.2.3"))
    }
}
