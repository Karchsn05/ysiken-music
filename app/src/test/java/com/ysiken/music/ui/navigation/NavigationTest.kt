package com.ysiken.music.ui.navigation

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NavigationTest {

    @Test
    fun nestedRoutesKeepTheirOwningBottomTabSelected() {
        assertEquals(BottomTab.Discover, selectedBottomTab(Routes.HOME_SETTINGS))
        assertEquals(BottomTab.Discover, selectedBottomTab(Routes.homeBrowse("artist")))
        assertEquals(BottomTab.Search, selectedBottomTab(Routes.SEARCH_CACHE))
        assertEquals(BottomTab.Library, selectedBottomTab(Routes.libraryPlaylist(42)))
    }

    @Test
    fun unknownAndNullRoutesDoNotSelectATab() {
        assertNull(selectedBottomTab(null))
        assertNull(selectedBottomTab("homebrew/settings"))
    }

    @Test
    fun `route argument sanitization encodes slashes for artists like AC_DC`() {
        // Feature 28: Slashes in artist names e.g. "AC/DC" must be URL-encoded to avoid breaking Compose route segments
        val artistWithSlash = "AC/DC"
        val homeRoute = Routes.homeBrowse(artistWithSlash)
        val searchRoute = Routes.searchBrowse(artistWithSlash)
        val libraryRoute = Routes.libraryBrowse(artistWithSlash)

        // Route must NOT contain raw unencoded slash in the argument segment
        val segments = homeRoute.split('/')
        assertEquals(3, segments.size) // ["home", "browse", "AC%2FDC"]
        assertEquals("home", segments[0])
        assertEquals("browse", segments[1])
        assertEquals("AC%2FDC", segments[2])

        assertEquals("search/browse/AC%2FDC", searchRoute)
        assertEquals("library/browse/AC%2FDC", libraryRoute)

        // browseIn helper must also encode
        assertEquals("home/browse/AC%2FDC", Routes.browseIn(Routes.HOME_GRAPH, artistWithSlash))
        assertEquals("search/browse/AC%2FDC", Routes.browseIn(Routes.SEARCH_GRAPH, artistWithSlash))
        assertEquals("library/browse/AC%2FDC", Routes.browseIn(Routes.LIBRARY_GRAPH, artistWithSlash))
    }

    @Test
    fun `route argument decode restores original artist name with slashes`() {
        // Feature 28: Decoding in destination ViewModel restores the exact original identifier
        val testNames = listOf(
            "AC/DC",
            "artist:123/456",
            "Slash/Dash",
            "Normal Artist",
            "Artist with spaces and symbols: !@#$"
        )

        for (name in testNames) {
            val encodedRoute = Routes.homeBrowse(name)
            val rawParam = encodedRoute.substringAfter("home/browse/")
            val decoded = Uri.decode(rawParam)
            assertEquals(name, decoded)
        }

        // Test SavedStateHandle extraction matching BrowseViewModel
        val handle = androidx.lifecycle.SavedStateHandle(mapOf("browseId" to Routes.homeBrowse("AC/DC").substringAfter("home/browse/")))
        val decodedFromHandle = Uri.decode(handle.get<String>("browseId").orEmpty())
        assertEquals("AC/DC", decodedFromHandle)
    }

    @Test
    fun `tab isolation invariant routes map to correct tab roots`() {
        // Feature 29: Each tab must have an unambiguous root route and graph route
        assertEquals("home", BottomTab.Discover.route)
        assertEquals("search", BottomTab.Search.route)
        assertEquals("library", BottomTab.Library.route)

        assertEquals(Routes.HOME_GRAPH, BottomTab.Discover.graphRoute)
        assertEquals(Routes.SEARCH_GRAPH, BottomTab.Search.graphRoute)
        assertEquals(Routes.LIBRARY_GRAPH, BottomTab.Library.graphRoute)

        // Selected bottom tab for root routes
        assertEquals(BottomTab.Discover, selectedBottomTab(Routes.HOME))
        assertEquals(BottomTab.Search, selectedBottomTab(Routes.SEARCH))
        assertEquals(BottomTab.Library, selectedBottomTab(Routes.LIBRARY))

        // Selected bottom tab for sub-routes
        assertEquals(BottomTab.Discover, selectedBottomTab(Routes.homeBrowse("AC/DC")))
        assertEquals(BottomTab.Search, selectedBottomTab(Routes.searchBrowse("AC/DC")))
        assertEquals(BottomTab.Library, selectedBottomTab(Routes.libraryBrowse("AC/DC")))
    }
}
