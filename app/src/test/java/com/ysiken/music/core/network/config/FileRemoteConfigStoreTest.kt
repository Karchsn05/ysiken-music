package com.ysiken.music.core.network.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Disk LKG önbelleği: atomik yazma, bozuk dosya ve boyut sınırı sözleşmesi.
 */
class FileRemoteConfigStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun stored(
        payload: String = """{"schemaVersion":1}""",
        etag: String? = "\"etag-1\"",
        fetchedAtMillis: Long = 1_000L,
        maxAgeSeconds: Long = 300L,
        source: String = "cdn-jsdelivr",
    ) = StoredRemoteConfig(payload, etag, fetchedAtMillis, maxAgeSeconds, source)

    @Test
    fun writeThenReadRoundTrips() {
        val store = FileRemoteConfigStore(tempFolder.newFolder("cache"))

        store.write(stored())

        val read = store.read()
        assertEquals("""{"schemaVersion":1}""", read?.payload)
        assertEquals("\"etag-1\"", read?.etag)
        assertEquals(1_000L, read?.fetchedAtMillis)
        assertEquals(300L, read?.maxAgeSeconds)
        assertEquals("cdn-jsdelivr", read?.source)
    }

    @Test
    fun secondWriteAtomicallyReplacesFirst() {
        val store = FileRemoteConfigStore(tempFolder.newFolder("cache"))

        store.write(stored(payload = """{"v":1}""", etag = "\"one\""))
        store.write(stored(payload = """{"v":2}""", etag = "\"two\""))
        store.write(stored(payload = """{"v":3}""", etag = "\"three\""))

        assertEquals("""{"v":3}""", store.read()?.payload)
        assertEquals("\"three\"", store.read()?.etag)
    }

    @Test
    fun readReturnsNullWhenNothingWasWritten() {
        assertNull(FileRemoteConfigStore(tempFolder.newFolder("empty")).read())
    }

    @Test
    fun corruptMetaReturnsNull() {
        val dir = tempFolder.newFolder("corrupt")
        File(dir, "innertube_lkg.json").writeText("""{"schemaVersion":1}""")
        File(dir, "innertube_lkg.meta.json").writeText("this-is-not-json")

        assertNull(FileRemoteConfigStore(dir).read())
    }

    @Test
    fun missingMetaReturnsNull() {
        val dir = tempFolder.newFolder("no-meta")
        File(dir, "innertube_lkg.json").writeText("""{"schemaVersion":1}""")

        assertNull(FileRemoteConfigStore(dir).read())
    }

    @Test
    fun oversizedPayloadFileIsIgnored() {
        val dir = tempFolder.newFolder("oversized")
        File(dir, "innertube_lkg.json").writeText("x".repeat(MAX_INNERTUBE_CONFIG_BYTES + 1))
        File(dir, "innertube_lkg.meta.json").writeText("""{"etag":null,"fetchedAtMillis":1,"maxAgeSeconds":1,"source":"x"}""")

        assertNull(FileRemoteConfigStore(dir).read())
    }

    @Test
    fun writeCreatesMissingDirectories() {
        val nested = File(tempFolder.root, "a/b/c")
        val store = FileRemoteConfigStore(nested)

        store.write(stored(payload = """{"nested":true}"""))

        assertEquals("""{"nested":true}""", store.read()?.payload)
    }

    @Test
    fun freshnessFollowsCacheControlWindow() {
        val config = stored(fetchedAtMillis = 1_000L, maxAgeSeconds = 10L)

        assertEquals(true, config.isFresh(1_000L))
        assertEquals(true, config.isFresh(10_999L))
        assertEquals(false, config.isFresh(11_000L))
        // Saat geriye alınmışsa önbellek taze sayılmaz.
        assertEquals(false, config.isFresh(500L))
        // max-age=0 → her zaman revalidation.
        assertEquals(false, config.copy(maxAgeSeconds = 0).isFresh(1_000L))
    }
}
