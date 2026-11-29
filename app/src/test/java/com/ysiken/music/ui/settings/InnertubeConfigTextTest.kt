package com.ysiken.music.ui.settings

import com.ysiken.music.core.network.config.ConfigTier
import com.ysiken.music.core.network.config.InnertubeConfigResolution
import org.junit.Assert.assertEquals
import org.junit.Test

/** Faz 4a — Innertube tier/source satır metinlerinin saf eşleme testleri. */
class InnertubeConfigTextTest {

    @Test
    fun `no resolution shows guidance`() {
        assertEquals(
            "Henüz yüklenmedi • Yenile ile getir",
            innertubeConfigSubtitle(null),
        )
    }

    @Test
    fun `resolution shows source and tier label`() {
        val resolution = InnertubeConfigResolution(
            tier = ConfigTier.DISK_LKG,
            config = null,
            source = "disk-fresh",
            appliedClients = emptySet(),
        )

        assertEquals(
            "Kaynak: disk-fresh • Kademe: Disk önbelleği",
            innertubeConfigSubtitle(resolution),
        )
    }

    @Test
    fun `every tier has a user facing label`() {
        assertEquals("CDN", innertubeTierLabel(ConfigTier.REMOTE_CDN))
        assertEquals("Disk önbelleği", innertubeTierLabel(ConfigTier.DISK_LKG))
        assertEquals("APK içi temel", innertubeTierLabel(ConfigTier.BASELINE_ASSET))
        assertEquals("Yok", innertubeTierLabel(ConfigTier.NONE))
    }
}
