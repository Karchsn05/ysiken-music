package com.ysiken.music.ui.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.ysiken.music.ui.components.keyedSongRows
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Sistem listeleri (İndirilenler / Geçmiş / Beğenilenler) regresyon testi.
 *
 * LibraryScreen.kt `SpecialListView` eskiden `items(count = filteredSongs.size,
 * key = { rowKeys[it] })` kullanıyordu. Sayfalama/silme listeyi küçültünce
 * Compose key lambda'sını eski indeksle çağırıp IndexOutOfBoundsException
 * atıyordu. Bu test, gerçek LazyColumn ile listeyi küçültüp çökme olmadığını
 * doğrular.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = RobolectricDeviceQualifiers.Pixel7)
class SystemListScrollTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun rows(count: Int, duplicateEvery: Int = 0) = (1..count).map { i ->
        mapOf("videoId" to if (duplicateEvery > 0 && i % duplicateEvery == 0) "vid1" else "vid$i")
    }

    @Test
    fun `300 satirlik sistem listesi 60 a dusunce cokme yok`() {
        var shrink: () -> Unit = {}
        composeRule.setContent {
            var items by remember { mutableStateOf(rows(300)) }
            shrink = { items = items.take(60) }
            val keyed = remember(items) { keyedSongRows(items) { it["videoId"] } }
            LazyColumn(modifier = Modifier.height(360.dp)) {
                items(items = keyed, key = { it.key }) { row ->
                    Box(Modifier.fillMaxWidth().height(48.dp)) {
                        Text(row.item["videoId"].orEmpty())
                    }
                }
            }
        }

        // Sayfa sonuna kadar kaydır (eski kodda eski indeks burada patlıyordu).
        composeRule.onNode(hasScrollAction()).performScrollToIndex(299)
        composeRule.waitForIdle()

        // Room invalidasyonu / silme: liste küçülür.
        composeRule.runOnIdle { shrink() }
        composeRule.waitForIdle()

        composeRule.onNode(hasScrollAction()).performScrollToIndex(59)
        composeRule.onNodeWithText("vid60").assertExists()
    }

    @Test
    fun `ayni videoId tekrarli gecmis listesi cokme yapmaz`() {
        composeRule.setContent {
            val items = remember { rows(300, duplicateEvery = 2) }
            val keyed = remember(items) { keyedSongRows(items) { it["videoId"] } }
            LazyColumn(modifier = Modifier.height(360.dp)) {
                items(items = keyed, key = { it.key }) { row ->
                    Box(Modifier.fillMaxWidth().height(48.dp)) {
                        Text(row.item["videoId"].orEmpty())
                    }
                }
            }
        }

        composeRule.onNode(hasScrollAction()).performScrollToIndex(299)
        composeRule.waitForIdle()
    }
}
