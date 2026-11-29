package com.ysiken.music.ui.library

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySearchSnapshotTest {

    @Test
    fun `only the latest active snapshot request may publish`() {
        assertTrue(shouldApplyLibrarySearchSnapshot(active = true, requestGeneration = 4, currentGeneration = 4))
        assertFalse(shouldApplyLibrarySearchSnapshot(active = true, requestGeneration = 3, currentGeneration = 4))
        assertFalse(shouldApplyLibrarySearchSnapshot(active = false, requestGeneration = 4, currentGeneration = 4))
    }
}
