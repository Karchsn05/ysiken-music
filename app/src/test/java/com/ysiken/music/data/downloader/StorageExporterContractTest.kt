package com.ysiken.music.data.downloader

import android.app.Application
import android.os.Environment
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class StorageExporterContractTest {

    @Test
    fun `MediaStore publish must update an existing row`() {
        checkMediaStoreUpdateSucceeded(1, "publish failed")

        try {
            checkMediaStoreUpdateSucceeded(0, "publish failed")
            fail("A zero-row publish update must fail")
        } catch (expected: IllegalStateException) {
            assertEquals("publish failed", expected.message)
        }
    }

    @Test
    fun `duplicate lookup is scoped to the export name and destination`() {
        val audioLookup = mediaStoreExportLookup("Artist - Title.m4a", false, 29)
        assertEquals(
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND " +
                "(${MediaStore.MediaColumns.RELATIVE_PATH}=? OR ${MediaStore.MediaColumns.RELATIVE_PATH}=?)",
            audioLookup.first,
        )
        assertEquals(
            listOf("Artist - Title.m4a", Environment.DIRECTORY_MUSIC, "${Environment.DIRECTORY_MUSIC}/"),
            audioLookup.second.toList(),
        )

        val archiveLookup = mediaStoreExportLookup("Artist - Album.zip", true, 29)
        assertEquals(
            listOf("Artist - Album.zip", Environment.DIRECTORY_DOWNLOADS, "${Environment.DIRECTORY_DOWNLOADS}/"),
            archiveLookup.second.toList(),
        )

        val legacyLookup = mediaStoreExportLookup("Artist - Title.m4a", false, 28)
        assertEquals("${MediaStore.MediaColumns.DISPLAY_NAME}=?", legacyLookup.first)
        assertEquals(listOf("Artist - Title.m4a"), legacyLookup.second.toList())
    }
}
