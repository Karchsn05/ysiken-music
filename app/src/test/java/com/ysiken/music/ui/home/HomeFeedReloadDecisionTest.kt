package com.ysiken.music.ui.home

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keşfet ağ durum makinesi kararı: `prev == null` ilk emisyonun yutulması
 * (açılışta çevrimdışı başlayıp hemen çevrimiçiye geçen cihazda feed'in hiç
 * tetiklenmemesi) regresyonuna karşı kontrol.
 */
class HomeFeedReloadDecisionTest {

    @Test
    fun `first emission matching startup state does not trigger reload`() {
        assertFalse(
            connectivityShouldTriggerReload(
                previous = null,
                current = false,
                loadedOffline = false,
            ),
        )
        assertFalse(
            connectivityShouldTriggerReload(
                previous = null,
                current = true,
                loadedOffline = true,
            ),
        )
    }

    @Test
    fun `first emission differing from startup state triggers reload`() {
        // Açılış yüklemesi çevrimdışı karar verdi ama ilk akış çevrimiçi dedi.
        assertTrue(
            connectivityShouldTriggerReload(
                previous = null,
                current = false,
                loadedOffline = true,
            ),
        )
        // Açılış yüklemesi çevrimiçi karar verdi ama ağ callback'i çevrimdışı dedi.
        assertTrue(
            connectivityShouldTriggerReload(
                previous = null,
                current = true,
                loadedOffline = false,
            ),
        )
    }

    @Test
    fun `subsequent identical emissions do not trigger reload`() {
        assertFalse(
            connectivityShouldTriggerReload(
                previous = true,
                current = true,
                loadedOffline = true,
            ),
        )
        assertFalse(
            connectivityShouldTriggerReload(
                previous = false,
                current = false,
                loadedOffline = false,
            ),
        )
    }

    @Test
    fun `subsequent online offline transitions trigger reload`() {
        assertTrue(
            connectivityShouldTriggerReload(
                previous = false,
                current = true,
                loadedOffline = false,
            ),
        )
        assertTrue(
            connectivityShouldTriggerReload(
                previous = true,
                current = false,
                loadedOffline = true,
            ),
        )
    }
}
