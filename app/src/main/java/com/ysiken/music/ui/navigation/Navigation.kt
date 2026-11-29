package com.ysiken.music.ui.navigation

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ysiken.music.R

import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import com.ysiken.music.ui.components.GlassColors
import android.net.Uri

enum class BottomTab(
    val route: String,
    val graphRoute: String,
    val labelRes: Int,
    val iconRes: Int,
) {
    Discover("home", Routes.HOME_GRAPH, R.string.tab_discover, R.drawable.ic_brand_explore),
    Search("search", Routes.SEARCH_GRAPH, R.string.tab_search, R.drawable.ic_brand_search),
    Library("library", Routes.LIBRARY_GRAPH, R.string.tab_library, R.drawable.ic_brand_library),
}

/**
 * Navigasyon düzeni: her alt sekmenin (Keşfet/Arama/Kitaplık) KENDİ nav graph'ı
 * (multi-backstack deseni) vardır; Ayarlar/Cache/Browse/HiFi/Playlist gibi üst
 * yüzeyler ait oldukları sekmenin grafiğinde ayrı route olarak yaşar. Böylece
 * alt bar seçimi yalnızca geçerli sekmenin yığınına dokunur ve Keşfet'e dokunmak
 * HER ZAMAN Keşfet'i açar (restore'da Ayarlar öne çıkamaz).
 */
object Routes {
    // ——— Sekme grafik kökleri (BottomTab.graphRoute; alt bar seçimi bunlara yapılır) ———
    const val HOME_GRAPH = "home_graph"
    const val SEARCH_GRAPH = "search_graph"
    const val LIBRARY_GRAPH = "library_graph"

    // ——— Sekme kökleri (grafiklerin start destination'ları; BottomTab.route ile aynı) ———
    const val HOME = "home"
    const val SEARCH = "search"
    const val LIBRARY = "library"

    // ——— Üst yüzeyler: her sekme grafiğinin KENDİ route'u (aynı composable'a bağlanır) ———
    const val HOME_SETTINGS = "home/settings"
    const val HOME_CACHE = "home/cache"
    const val HOME_HIFI = "home/hifi"
    const val HOME_EQ = "home/eq"
    const val HOME_BROWSE = "home/browse/{browseId}"

    const val SEARCH_SETTINGS = "search/settings"
    const val SEARCH_CACHE = "search/cache"
    const val SEARCH_HIFI = "search/hifi"
    const val SEARCH_EQ = "search/eq"
    const val SEARCH_BROWSE = "search/browse/{browseId}"

    const val LIBRARY_SETTINGS = "library/settings"
    const val LIBRARY_CACHE = "library/cache"
    const val LIBRARY_HIFI = "library/hifi"
    const val LIBRARY_EQ = "library/eq"
    const val LIBRARY_BROWSE = "library/browse/{browseId}"
    const val LIBRARY_PLAYLIST = "library/playlist/{playlistId}"

    // Sekme grafiklerinin tamamı (geçerli sekmenin grafiğini bulmak için)
    val TAB_GRAPHS: Set<String> = setOf(HOME_GRAPH, SEARCH_GRAPH, LIBRARY_GRAPH)

    // Argümanlı route üreticileri (Feature 28: sanitize slashes in artist names like AC/DC)
    fun homeBrowse(browseId: String) = "home/browse/${Uri.encode(browseId)}"
    fun searchBrowse(browseId: String) = "search/browse/${Uri.encode(browseId)}"
    fun libraryBrowse(browseId: String) = "library/browse/${Uri.encode(browseId)}"
    fun libraryPlaylist(id: Long) = "library/playlist/$id"

    // OptionsSheet gibi global yüzeyler için: verilen sekme grafiğine ait route
    fun browseIn(graph: String, browseId: String): String = when (graph) {
        SEARCH_GRAPH -> searchBrowse(browseId)
        LIBRARY_GRAPH -> libraryBrowse(browseId)
        else -> homeBrowse(browseId)
    }

    fun hifiIn(graph: String): String = when (graph) {
        SEARCH_GRAPH -> SEARCH_HIFI
        LIBRARY_GRAPH -> LIBRARY_HIFI
        else -> HOME_HIFI
    }

    fun eqIn(graph: String): String = when (graph) {
        SEARCH_GRAPH -> SEARCH_EQ
        LIBRARY_GRAPH -> LIBRARY_EQ
        else -> HOME_EQ
    }
}

internal fun selectedBottomTab(currentRoute: String?): BottomTab? =
    BottomTab.entries.firstOrNull { tab ->
        currentRoute == tab.route || currentRoute?.startsWith("${tab.route}/") == true
    }

@Composable
fun BottomNavBar(
    currentRoute: String?,
    onTabSelect: (BottomTab) -> Unit,
) {
    NavigationBar(
        modifier = Modifier.height(64.dp),
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        windowInsets = WindowInsets(0, 0, 0, 0),
    ) {
        val selectedTab = selectedBottomTab(currentRoute)
        BottomTab.entries.forEach { tab ->
            val isSelected = selectedTab == tab
            NavigationBarItem(
                selected = isSelected,
                onClick = { onTabSelect(tab) },
                icon = {
                    Icon(
                        painter = painterResource(tab.iconRes),
                        contentDescription = stringResource(tab.labelRes),
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else GlassColors.White55,
                        modifier = Modifier.size(24.dp),
                    )
                },
                label = { Text(stringResource(tab.labelRes)) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = Color.Transparent, // Seçildiğinde arkada siyah leke/kutu oluşmasını engeller
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    unselectedTextColor = GlassColors.White55,
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    unselectedIconColor = GlassColors.White55,
                ),
            )
        }
    }
}
