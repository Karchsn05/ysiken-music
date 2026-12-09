package com.ysiken.music.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Katman sınırı bekçisi (WP-08).
 *
 * Seçilen ihlaller SIFIR olmalıdır; henüz düzeltilmemiş ihlaller aşağıdaki
 * "bilinen" listelerde birebir kayıtlıdır. Yeni bir ihlal eklenirse VEYA
 * bilinen bir ihlal sessizce düzeltilirse test kırılır ve listeyi güncellemeye
 * zorlar (regresyon ve bayat kayıt koruması).
 *
 * Kaynak taramasıdır; Android/Robolectric gerektirmez.
 */
class ArchitectureRulesTest {

    private val packageRoot: File = sequenceOf(
        File("src/main/java/com/ysiken/music"),
        File("app/src/main/java/com/ysiken/music"),
    ).firstOrNull { it.isDirectory }
        ?: error("Kotlin kaynak kökü bulunamadı (cwd=${File(".").absolutePath})")

    private fun ktFiles(relativeDir: String): List<File> =
        File(packageRoot, relativeDir).walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .toList()

    private fun importsOf(file: File): List<String> =
        file.readLines()
            .mapNotNull { line ->
                IMPORT_REGEX.find(line.trim())?.groupValues?.get(1)
            }

    private fun violations(relativeDir: String, predicate: (String) -> Boolean): Set<String> =
        ktFiles(relativeDir)
            .flatMap { file ->
                val path = file.relativeTo(packageRoot).invariantSeparatorsPath
                importsOf(file)
                    .filter(predicate)
                    .map { importPath -> "$path|$importPath" }
            }
            .toSet()

    @Test
    fun `data layer does not depend on ui`() {
        val found = violations("data") { it.startsWith("com.ysiken.music.ui.") }
        assertTrue("data→ui ihlali: $found", found.isEmpty())
    }

    @Test
    fun `domain layer does not depend on ui or network parser`() {
        val toUi = violations("domain") { it.startsWith("com.ysiken.music.ui.") }
        val toNetwork = violations("domain") { it.startsWith("com.ysiken.music.core.network") }
        val toData = violations("domain") { it.startsWith("com.ysiken.music.data.") }
        assertTrue("domain→ui ihlali: $toUi", toUi.isEmpty())
        assertTrue("domain→core.network ihlali: $toNetwork", toNetwork.isEmpty())
        assertTrue("domain→data ihlali: $toData", toData.isEmpty())
    }

    @Test
    fun `services do not depend on ui theme`() {
        val found = violations("service") { it.startsWith("com.ysiken.music.ui.theme") }
        assertTrue("service→ui.theme ihlali: $found", found.isEmpty())
    }

    @Test
    fun `playback service depends on domain library interface not the data implementation`() {
        val found = violations("core/player") {
            it == "com.ysiken.music.data.repository.LibraryRepositoryImpl"
        }
        assertTrue("core/player→LibraryRepositoryImpl ihlali: $found", found.isEmpty())
    }

    @Test
    fun `known core to data dependencies are exactly the documented ones`() {
        val actual = violations("core") { it.startsWith("com.ysiken.music.data.") }
        assertEquals(KNOWN_CORE_TO_DATA, actual)
    }

    @Test
    fun `known domain to room entity dependencies are exactly the documented ones`() {
        val actual = violations("domain") { it.startsWith("com.ysiken.music.core.database.") }
        assertEquals(KNOWN_DOMAIN_TO_ROOM, actual)
    }

    companion object {
        private val IMPORT_REGEX = Regex("""^import\s+([A-Za-z0-9_.]+)""")

        /**
         * Bilinen core→data bağımlılıkları (v1.0.4). Her biri ayrı bir birimde
         * çözülecek; burada yalnız kayda geçirilir.
         */
        private val KNOWN_CORE_TO_DATA = setOf(
            "core/common/Mappers.kt|com.ysiken.music.data.local.DeviceAudioMediaId",
            "core/network/ConnectivityPolicy.kt|com.ysiken.music.data.settings.ConnectivityMode",
            "core/network/ConnectivityPolicy.kt|com.ysiken.music.data.settings.SettingsRepository",
            "core/network/config/RemoteConfigSources.kt|com.ysiken.music.data.updater.UpdateConfig",
            "core/player/OfflineRadioEngine.kt|com.ysiken.music.data.repository.FeedbackRepository",
            "core/player/PlaybackService.kt|com.ysiken.music.data.local.DeviceAudioMediaId",
            "core/player/PlaybackService.kt|com.ysiken.music.data.settings.SettingsRepository",
            "core/player/PlayerConnection.kt|com.ysiken.music.data.local.DeviceAudioMediaId",
        )

        /** Bilinen domain→Room-entity bağımlılıkları (arayüz modelleri henüz domain tipi değil). */
        private val KNOWN_DOMAIN_TO_ROOM = setOf(
            "domain/repository/LibraryRepository.kt|com.ysiken.music.core.database.LocalCoverUpdate",
            "domain/repository/LibraryRepository.kt|com.ysiken.music.core.database.PlaylistCoverSongTuple",
            "domain/repository/LibraryRepository.kt|com.ysiken.music.core.database.PlaylistEntity",
            "domain/repository/LibraryRepository.kt|com.ysiken.music.core.database.SearchHistoryEntity",
            "domain/repository/LibraryRepository.kt|com.ysiken.music.core.database.SongEntity",
        )
    }
}
