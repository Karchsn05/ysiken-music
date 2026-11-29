package com.ysiken.music.service

import com.ysiken.music.data.recognition.RecognizedTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Yüzen tanıma katmanının TEK paylaşılan durumu (Görev K): baloncuk servisi
 * yazar; QS Tile (ve Ayarlar) okur. Process-içi tekil — TileService her
 * bağlanışında Hilt'ten aynı örneği görür.
 *
 * - serviceRunning: baloncuk servisi YAŞIYOR mu (tile rengi bunu izler).
 * - state: baloncuğun görünüm fazı (IDLE / LISTENING / RESULT / ERROR) +
 *   sonuç kartının içeriği. Overlay görünümü servisin kendi View'larıdır;
 *   bu akış UI taşıyan taraf değil, durumun doğrudur kaynağıdır.
 */
@Singleton
class RecognitionSession @Inject constructor() {

    enum class Phase { IDLE, LISTENING, RESULT, ERROR, HEADPHONE_PROMPT }

    data class BubbleState(
        val phase: Phase = Phase.IDLE,
        val title: String? = null,
        val artist: String? = null,
        val artworkUrl: String? = null,
        /** ERROR veya HEADPHONE_PROMPT fazında kullanıcıya gösterilecek TÜRKÇE mesaj. */
        val message: String? = null,
    )

    private val _state = MutableStateFlow(BubbleState())
    val state: StateFlow<BubbleState> = _state.asStateFlow()

    val serviceRunning = MutableStateFlow(false)

    fun setIdle() {
        _state.value = BubbleState(phase = Phase.IDLE)
    }

    fun setListening() {
        _state.value = BubbleState(phase = Phase.LISTENING)
    }

    fun setResult(track: RecognizedTrack) {
        _state.value = BubbleState(
            phase = Phase.RESULT,
            title = track.title,
            artist = track.artist,
            artworkUrl = track.artworkUrl,
        )
    }

    fun setError(message: String) {
        _state.value = BubbleState(phase = Phase.ERROR, message = message)
    }

    fun setHeadphonePrompt() {
        _state.value = BubbleState(
            phase = Phase.HEADPHONE_PROMPT,
            title = "Şarkı bulunamadı",
            message = "Kulaklık takıyorsanız bir de böyle deneyelim mi? (Dokun)",
        )
    }
}
