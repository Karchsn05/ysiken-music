package com.ysiken.music.data.jam

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Jam v1 paketleri — DURUM: MQTT v1 üretimde KAPALI/devre dışıdır
 * ([JamAvailability.enabled] varsayılanı `false`; v1.0.3 güvenlik
 * kill-switch'i). v2 protokolü (HKDF + AEAD + Ed25519 host imzası) hazır
 * olmadan v1 yeniden açılmaz; bu dosyadaki paket şemaları ve senkron
 * matematiği v2'ye taşınmak üzere saklanır, davranış kodu değiştirmez.
 *
 * Gerçek taşıma katmanı LAN/HTTP değildir: paketler
 * [JamInternetLink] üzerinden MQTT ile taşınır — host anlık durumu
 * ([JamStatePacket]) retained `state` topic'ine, misafir istekleri
 * ([JamCommand]; token doğrulanır) `cmd` topic'ine (QoS 1) gider.
 * Kimlik doğrulama: host başlarken rastgele token üretir; davet linkinde
 * taşınır, misafir her komutta gönderir. Bayrak kapalıyken link hiç
 * kurulmaz ve yayın yapılmaz.
 */

@Serializable
data class JamPlayback(
    val videoId: String = "",
    val title: String = "",
    val artist: String = "",
    val thumbnail: String = "",
    val durationSec: Long = 0,
    val positionMs: Long = 0,
    val isPlaying: Boolean = false,
    val startEpochMs: Long = 0L,
)

@Serializable
data class JamQueueItem(
    val videoId: String = "",
    val title: String = "",
    val artist: String = "",
    val thumbnail: String = "",
    val durationSec: Long = 0,
)

@Serializable
@Immutable
data class JamSongItem(
    val videoId: String = "",
    val title: String = "",
    val artist: String = "",
    val thumbnail: String = "",
    val durationSec: Long = 0,
)

@Serializable
@Immutable
data class JamPlaylistItem(
    val id: String = "",
    val name: String = "",
    val songCount: Int = 0,
    val songs: List<JamSongItem> = emptyList(),
)

@Serializable
data class JamStatePacket(
    val ok: Boolean = true,
    val hostName: String = "",
    val playback: JamPlayback = JamPlayback(),
    /** true dönerse misafir kendini host'a yükseltir (ev sahibi devri). */
    val takeOver: Boolean = false,
    /** Hedefli devir (2026-10-03 yarış fix): yalnız adı eşleşen misafir host
     *  olur. null/boş = eski broadcast davranışı (ilk gelen yükselir).
     *  UX gösterimi içindir; GÜVENİLİR eşleşme takeOverTargetClientId'dir
     *  (display-name spoof'lanabilir / aynı Build.MODEL karışabilir). */
    val takeOverTarget: String? = null,
    /** Hedefli devir — oturum-başına benzersiz istemci kimliği (devir spoof
     *  fix, 2026-10-05): alan doluysa eşleşme BUNUNLA yapılır, display-name
     *  yalnız eski sürüm host'lara karşı yedektir. null/boş = geriye uyumlu
     *  eski davranış (isim eşleşmesi / broadcast). */
    val takeOverTargetClientId: String? = null,
    /** Host kaybı bildirimi (LWT / leave cleanup): "host_lost". Retained
     *  state topic'ine küçük bir paket olarak yayılır; taze misafir boş
     *  odanın hostu olmaz. Eski sürüm misafir bu alanı tanımaz,
     *  ignoreUnknownKeys sayesinde yok sayar (geriye uyumlu). */
    val note: String? = null,
    val themeMode: String = "RED",
    val queue: List<JamQueueItem> = emptyList(),
    val hostPlaylists: List<JamPlaylistItem> = emptyList(),
    val hostRecentSongs: List<JamSongItem> = emptyList(),
    val hostLikedSongs: List<JamSongItem> = emptyList(),
)

@Serializable
data class JamCommand(
    val token: String = "",
    // GÜVENLİK (2026-10-05): "play | pause | seek | next | previous" doğrudan
    // oynatma komutları KALDIRILDI — tokenlı her istemci host'un oynatıcısını
    // sessizce sürebiliyordu. Misafir kontrolü yalnız istek-temelli akıştan
    // gider: REQUEST_PLAY | REQUEST_TAKEOVER | ADD_QUEUE | ping | pong.
    val action: String,
    val positionMs: Long = 0,
    val videoId: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val thumbnail: String? = null,
    val durationSec: Long = 0,
    val requesterName: String? = null,
    /** Gönderenin oturum-başına benzersiz kimliği (devir spoof fix): host,
     *  REQUEST_TAKEOVER hedefini display-name yerine BU ile eşleştirir.
     *  Eski payload'da alan yoktur → null → isim-uyumu yedeği devreye girer. */
    val senderClientId: String? = null,
    val startEpochMs: Long = 0L,
    val clientEpochMs: Long = 0L,
    val hostEpochMs: Long = 0L,
)

object JamPackets {
    /** Retained "host kaybı" bildirimi (JamStatePacket.note). */
    const val NOTE_HOST_LOST = "host_lost"

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encodeState(packet: JamStatePacket): String = json.encodeToString(JamStatePacket.serializer(), packet)
    fun decodeState(raw: String): JamStatePacket? =
        runCatching { json.decodeFromString(JamStatePacket.serializer(), raw) }.getOrNull()

    fun encodeCommand(command: JamCommand): String = json.encodeToString(JamCommand.serializer(), command)
    fun decodeCommand(raw: String): JamCommand? =
        runCatching { json.decodeFromString(JamCommand.serializer(), raw) }.getOrNull()
}

/**
 * Saf senkron matematiği (birim test edilebilir; 2026-10-03 drift fix):
 * Host "startEpochMs anında positionMs'deydi" bildirir; misafir kendi saatinde
 * o anı clockOffset ile hesaplayıp geçen süreyi POZİSYONA EKSTEKRAPOL EDER.
 * Eskiden ham pb.positionMs karşılaştırılıyordu — snapshot 1 sn gecikmeli
 * olduğu için misafir sürekli ~1-1.5 sn geriden geliyordu.
 */
object JamSyncMath {

    /** A paused snapshot must prepare its media without scheduling playback. */
    fun shouldPreparePaused(playback: JamPlayback): Boolean = !playback.isPlaying

    /** Host'un oynatma başlangıcının misafir saatindeki karşılığı (epoch ms). */
    fun localTargetEpochMs(pb: JamPlayback, clockOffset: Long): Long =
        if (pb.startEpochMs > 0) pb.startEpochMs - clockOffset else 0L

    /** Şu an (localNowEpochMs) host'un olması beklenen pozisyon. */
    fun expectedPositionMs(pb: JamPlayback, localNowEpochMs: Long, clockOffset: Long): Long {
        val targetEpoch = localTargetEpochMs(pb, clockOffset)
        if (targetEpoch <= 0 || !pb.isPlaying) return pb.positionMs
        val elapsed = (localNowEpochMs - targetEpoch).coerceAtLeast(0L)
        return pb.positionMs + elapsed
    }
}

/** Authorization policy for commands received by the room host. */
object JamCommandAuthorization {
    fun isAuthorized(
        expectedToken: String,
        roomCode: String,
        linkTokenPublished: Boolean,
        candidateToken: String,
    ): Boolean {
        if (candidateToken.isBlank() || expectedToken.isBlank()) return false
        val cand = candidateToken.trim()
        val exp = expectedToken.trim()
        val room = roomCode.trim()
        return cand.equals(exp, ignoreCase = true) ||
            (!linkTokenPublished && cand.equals(room, ignoreCase = true))
    }
}

/** 6 haneli, karışıklık yaratmayan (0, O, 1, I hariç) büyük harf/rakam Jam oda kodu üreteci. */
object JamCodeGenerator {
    private const val ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"
    private val random = java.security.SecureRandom()

    fun generate(length: Int = 6): String {
        val sb = StringBuilder(length)
        repeat(length) {
            val idx = random.nextInt(ALPHABET.length)
            sb.append(ALPHABET[idx])
        }
        return sb.toString()
    }
}

/**
 * Tracks guests independently so one guest leaving or timing out does not
 * mark the whole room empty. Commands from older clients share one legacy key.
 */
internal class JamGuestPresence {
    private val lastSeenByGuest = mutableMapOf<String, Long>()

    fun isConnected(): Boolean = lastSeenByGuest.isNotEmpty()

    fun markSeen(clientId: String?, nowMs: Long) {
        lastSeenByGuest[clientId?.takeIf { it.isNotBlank() } ?: LEGACY_GUEST_KEY] = nowMs
    }

    fun markLeft(clientId: String?) {
        lastSeenByGuest.remove(clientId?.takeIf { it.isNotBlank() } ?: LEGACY_GUEST_KEY)
    }

    fun removeStale(nowMs: Long, staleAfterMs: Long) {
        lastSeenByGuest.entries.removeAll { nowMs - it.value > staleAfterMs }
    }

    fun clear() {
        lastSeenByGuest.clear()
    }

    private companion object {
        const val LEGACY_GUEST_KEY = "\u0000legacy"
    }
}
