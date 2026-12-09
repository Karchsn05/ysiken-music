package com.ysiken.music.data.recognition

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.os.Build
import com.ysiken.music.core.network.InnertubeClient
import com.ysiken.music.data.recognition.shazam.ShazamFingerprint
import com.ysiken.music.data.settings.SettingsRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SESLE ŞARKI BULMA (gerçek parmak izi — Shazam protokolü):
 * mikrofondan ~10 sn mono 16 kHz PCM kayıt → cihaz üstünde Shazam imzası
 * ([ShazamFingerprint], SongRec algoritması) → amp.shazam.com discovery/v5
 * ([ShazamRecognitionClient], anahtar/hesap/kota yok) → başlık + sanatçı + kapak.
 *
 * Eski Google Cloud Speech-to-Text transkript yolu KALDIRILDI (kullanıcı kararı
 * 2026-10-05): transkript yolu söylenen sözü arıyordu, bu yol ÇALAN şarkıyı
 * tanır. Sunucuya yalnızca birkaç KB'lık ses imzası gider, sesin kendisi değil.
 *
 * RIZA KAPISI: Ses imzası amp.shazam.com'a ağ ile gönderilir; açık kullanıcı
 * rızası (SettingsRepository.shazamConsent, varsayılan KAPALI) olmadan
 * [recognize] istemciye hiç gitmez ve kayıt aşamasında bile gönderim noktası
 * ([tryRecognizeBytes]) aynı kapıyı ikinci kez uygular.
 */
@Singleton
class SongRecognitionManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val innertubeClient: InnertubeClient,
    private val shazamClient: ShazamRecognitionClient,
    private val settingsRepository: SettingsRepository,
) {

    /**
     * Birim testleri için ağ istemcisi dikişi (mevcut `internal var` test
     * dikişi desenine uyumlu): null ise gerçek [ShazamRecognitionClient]
     * çağrılır; testler sayan sahte bir lambda vererek rıza kapısının
     * istemciye hiç gidilmediğini doğrular. Üretimde her zaman null'dır.
     */
    internal var shazamRecognizerOverride:
        (suspend (signatureUri: String, sampleMs: Long) -> Result<RecognizedTrack>)? = null

    /**
     * Shazam ağ rızası kapısı: rıza yoksa kullanıcıya gösterilebilir
     * [SongRecognitionException] döner; rıza varsa null (yol açık).
     */
    internal fun shazamConsentGateError(): SongRecognitionException? =
        if (settingsRepository.settings.value.shazamConsent) {
            null
        } else {
            SongRecognitionException(Errors.CONSENT_REQUIRED)
        }

    @Volatile
    private var cancelled: Boolean = false
    private val activeRecorder = ActiveCaptureResource<AudioRecord>(::releaseAudioRecord)

    /** Kaydı erkenden kes (yüzen katmandaki "iptal dokunuşu" çağırır). */
    fun cancelRecording() {
        cancelled = true
        activeRecorder.cancel()
        activeMediaProjection?.let { projection ->
            runCatching { projection.stop() }
            setMediaProjection(null)
        }
        RecognitionCaptureService.stop(context)
    }

    /**
     * Kaydet + parmak iziyle tanı. Başarısızlıkta mesaj daima kullanıcıya
     * gösterilebilir TÜRKÇE'dir; iptal, [SongRecognitionException.isCancellation]
     * ile işaretlenir (UI hata kartı göstermemeli). Tüm iş Dispatchers.IO'da;
     * ana thread'e ağ/IO sızmaz.
     *
     * [preferHeadphoneCapture]: true ise kulaklık içi ses yakalama (AudioPlaybackCapture)
     * için MediaProjection'ın hazır olmasını bekler; false ise doğrudan ortam mikrofonu dinlenir.
     *
     * Shazam rızası yoksa ([SettingsRepository] `shazamConsent == false`) kayıt
     * başlatılmadan, ağ istemcisine hiç gidilmeden rıza hatasıyla dönülür.
     */
    suspend fun recognize(preferHeadphoneCapture: Boolean = false): Result<RecognizedTrack> {
        shazamConsentGateError()?.let { return Result.failure(it) }
        return withContext(Dispatchers.IO) {
          activeRecorder.reset()
          cancelled = false
          try {
            if (cancelled) throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
            if (preferHeadphoneCapture) {
                // Projection may expire between the permission activity and capture. In
                // that case keep recognition useful by falling back to the microphone.
                awaitMediaProjection(3000L)
            } else {
                setMediaProjection(null)
            }
            try {
                recordAndRecognize()
            } catch (e: PlaybackCaptureUnavailableException) {
                if (cancelled) throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
                currentCoroutineContext().ensureActive()
                setMediaProjection(null)
                recordAndRecognize()
            }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            if (cancelled) Result.failure(SongRecognitionException(Errors.CANCELLED, isCancellation = true))
            else if (t is SongRecognitionException) Result.failure(t)
            else Result.failure(SongRecognitionException(Errors.FAILED, t))
          } finally {
            activeMediaProjection?.let { projection ->
                runCatching { projection.stop() }
                setMediaProjection(null)
            }
            RecognitionCaptureService.stop(context)
          }
        }
    }

    /** Kulaklık veya harici ses çıkışı bağlı mı? */
    fun isHeadphoneConnected(): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
                device.type in listOf(
                    AudioDeviceInfo.TYPE_WIRED_HEADSET,
                    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                    AudioDeviceInfo.TYPE_USB_HEADSET,
                    AudioDeviceInfo.TYPE_USB_DEVICE,
                    AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_BLE_SPEAKER,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            audioManager.isWiredHeadsetOn || audioManager.isBluetoothA2dpOn || audioManager.isBluetoothScoOn
        }
    }

    private data class AudioCaptureSession(
        val record: AudioRecord,
        val sampleRate: Int,
        val channelCount: Int,
        val isPlaybackCapture: Boolean,
    )

    @android.annotation.SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioCaptureSession {
        val projection = activeMediaProjection
        if (projection != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // AudioPlaybackCaptureConfiguration adayları: Donanım ses mikseri (48 kHz / 44.1 kHz Stereo)
            // adayları önceliklidir; StatefulMono16kResampler ile 16 kHz mono PCM'e indirgenir.
            val captureCandidates = listOf(
                Triple(48_000, AudioFormat.CHANNEL_IN_STEREO, 2),
                Triple(44_100, AudioFormat.CHANNEL_IN_STEREO, 2),
                Triple(SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, 1),
            )
            for ((rate, channelMask, channelCount) in captureCandidates) {
                try {
                    val minBuf = AudioRecord.getMinBufferSize(rate, channelMask, AudioFormat.ENCODING_PCM_16BIT)
                    if (minBuf <= 0) continue
                    val bufferSize = minBuf.coerceAtLeast(rate * channelCount * 2)
                    val playbackConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build()
                    val record = AudioRecord.Builder()
                        .setAudioPlaybackCaptureConfig(playbackConfig)
                        .setAudioFormat(
                            AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(rate)
                                .setChannelMask(channelMask)
                                .build(),
                        )
                        .setBufferSizeInBytes(bufferSize)
                        .build()
                    if (record.state == AudioRecord.STATE_INITIALIZED) {
                        return AudioCaptureSession(record, rate, channelCount, isPlaybackCapture = true)
                    }
                    record.release()
                } catch (_: Throwable) {
                }
            }
        }

        val minBuf = try {
            AudioRecord.getMinBufferSize(SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        } catch (_: Throwable) {
            -1
        }
        val bufferSize = if (minBuf > 0) minBuf.coerceAtLeast(SAMPLE_RATE_HZ * 2) else SAMPLE_RATE_HZ * 2

        // Standart ortam mikrofonu: Bluetooth bağlı olsa dahi Bluetooth SCO zorlanmaz
        // (SCO 8 kHz narrowband boğuk ses verir ve başlatılmadan sessizlik yazar).
        // Cihazın yerel yüksek kaliteli mikrofonu kullanılır.
        // Standart ortam mikrofonu: Samsung/Android donanım yankı iptalini (AEC) ve gürültü engellemeyi (NS)
        // bypass eden UNPROCESSED ve CAMCORDER kaynakları önceliklidir; böylece cihaz hoparlöründen çalan
        // Instagram/TikTok sesleri yankı sanılarak filtrelenmez / boğulmaz.
        val sources = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            listOf(
                MediaRecorder.AudioSource.UNPROCESSED,
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC,
            )
        } else {
            listOf(
                MediaRecorder.AudioSource.CAMCORDER,
                MediaRecorder.AudioSource.MIC,
            )
        }

        for (source in sources) {
            try {
                val record = AudioRecord(
                    source,
                    SAMPLE_RATE_HZ,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferSize,
                )
                if (record.state == AudioRecord.STATE_INITIALIZED) {
                    // Donanım AEC ve NS efektlerini doğrudan ses oturumu üzerinde de devre dışı bırak
                    runCatching {
                        if (android.media.audiofx.AcousticEchoCanceler.isAvailable()) {
                            android.media.audiofx.AcousticEchoCanceler.create(record.audioSessionId)?.apply {
                                enabled = false
                                release()
                            }
                        }
                    }
                    runCatching {
                        if (android.media.audiofx.NoiseSuppressor.isAvailable()) {
                            android.media.audiofx.NoiseSuppressor.create(record.audioSessionId)?.apply {
                                enabled = false
                                release()
                            }
                        }
                    }
                    return AudioCaptureSession(record, SAMPLE_RATE_HZ, 1, isPlaybackCapture = false)
                }
                record.release()
            } catch (_: Throwable) {
                // Sıradaki ses kaynağı adayına geç
            }
        }
        throw SongRecognitionException(Errors.RECORD_FAILED)
    }

    /**
     * Düşük ses seviyeli Instagram/ortam kayıtlarını parmak izi tepe tespit eşiğine ulaştırmak için
     * dijital normalizasyon uygular (aşırı yükseltme ve kırpılma olmadan en fazla 4 kat artış).
     */
    private fun normalizePcm(samples: ShortArray): ShortArray {
        var maxAmp = 0
        for (s in samples) {
            val a = kotlin.math.abs(s.toInt())
            if (a > maxAmp) maxAmp = a
        }
        if (maxAmp in 400..16_000) {
            val multiplier = (24_000f / maxAmp).coerceAtMost(4.0f)
            val boosted = ShortArray(samples.size)
            for (i in samples.indices) {
                val v = (samples[i] * multiplier).toInt()
                boosted[i] = v.coerceIn(-32768, 32767).toShort()
            }
            return boosted
        }
        return samples
    }

    /**
     * İki aşamalı akıllı tanıma:
     * 1. Aşama (~4. saniye): Instagram/Reels döngüye girmeden ve kullanıcıyı bekletmeden
     *    ilk 4 saniyelik PCM ile hızlı tanıma denenir. Eşleşirse kayıt anında durdurulur ve dönülür (<5 sn).
     * 2. Aşama (~8. saniye): Şarkı girişindeyse veya gürültülü ortamdaysa kayıt kesintisiz devam eder,
     *    8 saniyelik tam numuneyle kesin sonuç alınır.
     */
    private suspend fun recordAndRecognize(): Result<RecognizedTrack> {
        var playbackCaptureUsed = false
        val result = withTimeoutOrNull(11_000L) {
            val session = try {
                createAudioRecord()
            } catch (e: SongRecognitionException) {
                throw e
            } catch (e: SecurityException) {
                throw SongRecognitionException(Errors.RECORD_FAILED, e)
            } catch (e: IllegalArgumentException) {
                throw SongRecognitionException(Errors.RECORD_FAILED, e)
            }
            playbackCaptureUsed = session.isPlaybackCapture
            val record = session.record
            if (!activeRecorder.install(record)) {
                throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
            }
            val out = ByteArrayOutputStream(TARGET_BYTES)
            val resampler = if (session.sampleRate != SAMPLE_RATE_HZ || session.channelCount != 1) {
                StatefulMono16kResampler(session.sampleRate, session.channelCount)
            } else null

            var stage1Attempted = false
            var stage1SuccessTrack: RecognizedTrack? = null

            try {
                try {
                    record.startRecording()
                } catch (t: Throwable) {
                    if (session.isPlaybackCapture) throw PlaybackCaptureUnavailableException(t)
                    throw t
                }
                if (resampler == null) {
                    val chunk = ByteArray(SAMPLE_RATE_HZ / 10 * 2) // ~100 ms'lik okuma
                    while (out.size() < TARGET_BYTES) {
                        if (cancelled) throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
                        currentCoroutineContext().ensureActive()
                        val read = record.read(chunk, 0, chunk.size)
                        if (read < 0) {
                            if (session.isPlaybackCapture) throw PlaybackCaptureUnavailableException()
                            throw SongRecognitionException(Errors.RECORD_FAILED)
                        }
                        if (read == 0) {
                            delay(10L)
                            continue
                        }
                        val needed = TARGET_BYTES - out.size()
                        out.write(chunk, 0, minOf(read, needed))

                        // 1. Aşama Erken Tanıma (4. saniye)
                        if (!stage1Attempted && out.size() >= STAGE1_BYTES) {
                            stage1Attempted = true
                            val snapshot = out.toByteArray().copyOf(STAGE1_BYTES)
                            val track = tryRecognizeBytes(snapshot)
                            if (track != null) {
                                stage1SuccessTrack = track
                                break
                            }
                        }
                    }
                } else {
                    val rawBuf = ShortArray(session.sampleRate / 10 * session.channelCount)
                    while (out.size() < TARGET_BYTES) {
                        if (cancelled) throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
                        currentCoroutineContext().ensureActive()
                        val readShorts = record.read(rawBuf, 0, rawBuf.size)
                        if (readShorts < 0) {
                            if (session.isPlaybackCapture) throw PlaybackCaptureUnavailableException()
                            throw SongRecognitionException(Errors.RECORD_FAILED)
                        }
                        if (readShorts == 0) {
                            delay(10L)
                            continue
                        }
                        resampler.process(rawBuf, readShorts, out, TARGET_BYTES)

                        // 1. Aşama Erken Tanıma (4. saniye)
                        if (!stage1Attempted && out.size() >= STAGE1_BYTES) {
                            stage1Attempted = true
                            val snapshot = out.toByteArray().copyOf(STAGE1_BYTES)
                            val track = tryRecognizeBytes(snapshot)
                            if (track != null) {
                                stage1SuccessTrack = track
                                break
                            }
                        }
                    }
                }
            } finally {
                releaseRecorder(record)
                activeMediaProjection?.let { projection ->
                    runCatching { projection.stop() }
                    setMediaProjection(null)
                }
                RecognitionCaptureService.stop(context)
            }

            if (stage1SuccessTrack != null) {
                android.util.Log.d("SongRecognition", "Stage 1 early recognition MATCH: ${stage1SuccessTrack.title} by ${stage1SuccessTrack.artist}")
                return@withTimeoutOrNull Result.success(stage1SuccessTrack)
            }

            android.util.Log.d("SongRecognition", "Stage 1 did not match, proceeding to Stage 2 with full 8s sample...")
            val fullBytes = out.toByteArray()
            if (fullBytes.size < STAGE1_BYTES) {
                throw SongRecognitionException(Errors.RECORD_FAILED)
            }
            val finalTrack = tryRecognizeBytes(fullBytes)
                ?: throw SongRecognitionException(Errors.NO_MATCH)
            android.util.Log.d("SongRecognition", "Stage 2 recognition MATCH: ${finalTrack.title} by ${finalTrack.artist}")
            Result.success(finalTrack)
        }
        return result ?: if (cancelled) {
            throw SongRecognitionException(Errors.CANCELLED, isCancellation = true)
        } else if (shouldRetryWithMicrophone(playbackCaptureUsed, cancelled)) {
            throw PlaybackCaptureUnavailableException()
        } else throw SongRecognitionException(Errors.RECORD_FAILED)
    }

    private fun releaseRecorder(record: AudioRecord) {
        activeRecorder.release(record)
    }

    private fun releaseAudioRecord(record: AudioRecord) {
        runCatching { record.stop() }
        runCatching { record.release() }
    }

    internal suspend fun tryRecognizeBytes(pcm: ByteArray): RecognizedTrack? {
        // Gönderim noktası kapısı: rıza kayıt sırasında geri alınmış olsa bile
        // amp.shazam.com çağrısı rızasız yapılamaz.
        shazamConsentGateError()?.let { throw it }
        val recordEndTime = android.os.SystemClock.uptimeMillis()
        val rawSamples = ShortArray(pcm.size / 2)
        ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(rawSamples)
        val normalizedSamples = normalizePcm(rawSamples)
        val sampleMs = normalizedSamples.size * 1000L / ShazamFingerprint.SAMPLE_RATE_HZ
        android.util.Log.d("SongRecognition", "tryRecognizeBytes: sampleMs=$sampleMs, rawSamples=${rawSamples.size}")
        val uri = ShazamFingerprint.generateUri(normalizedSamples)
        val result = shazamRecognizerOverride?.invoke(uri, sampleMs)
            ?: shazamClient.recognize(uri, sampleMs)
        return result.getOrNull()?.let { track ->
            track.copy(
                // Shazam's match offset is already the matched position in the song,
                // not an offset within our recorded sample.
                matchOffsetMs = track.matchOffsetMs,
                recordEndTimeUptime = recordEndTime,
            )
        }
    }

    private class PlaybackCaptureUnavailableException(cause: Throwable? = null) : Exception(cause)

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val STAGE1_SECONDS = 4
        const val STAGE1_BYTES = SAMPLE_RATE_HZ * 2 * STAGE1_SECONDS // mono 16-bit PCM ~4 sn
        const val RECORD_SECONDS = 8
        const val TARGET_BYTES = SAMPLE_RATE_HZ * 2 * RECORD_SECONDS // mono 16-bit PCM ~8 sn

        @Volatile
        var activeMediaProjection: MediaProjection? = null
            private set

        private val _projectionFlow = MutableStateFlow<MediaProjection?>(null)
        val projectionFlow: StateFlow<MediaProjection?> = _projectionFlow

        fun setMediaProjection(projection: MediaProjection?) {
            activeMediaProjection = projection
            _projectionFlow.value = projection
        }

        suspend fun awaitMediaProjection(timeoutMs: Long = 3000L): MediaProjection? {
            val current = activeMediaProjection
            if (current != null) return current
            return try {
                withTimeoutOrNull(timeoutMs) {
                    _projectionFlow.first { it != null }
                }
            // WP-09 (sınıf 1): gerçek iptal yutulmaz; zaman aşımı/diğer hatalarda mevcut projeksiyon fallback'i korunur.
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                activeMediaProjection
            }
        }
    }
}

/** Tanıma sonucu: Shazam eşleşmesinin kullanıcıya gösterilecek üçlüsü. */
data class RecognizedTrack(
    val title: String,
    val artist: String,
    val artworkUrl: String? = null,
    /** Shazam's position in the matched song; not an offset within the captured sample. */
    val matchOffsetMs: Long = 0L,
    val recordEndTimeUptime: Long = 0L,
)

internal fun matchPositionAtResult(matchOffsetMs: Long, elapsedSinceCaptureMs: Long): Long =
    matchOffsetMs + elapsedSinceCaptureMs.coerceAtLeast(0L)

internal fun shouldRetryWithMicrophone(playbackCaptureUsed: Boolean, cancelled: Boolean): Boolean =
    playbackCaptureUsed && !cancelled

internal class ActiveCaptureResource<T : Any>(private val close: (T) -> Unit) {
    private val lock = Any()
    private var resource: T? = null
    private var cancelled = false

    fun reset() {
        synchronized(lock) {
            resource = null
            cancelled = false
        }
    }

    fun install(value: T): Boolean {
        val installed = synchronized(lock) {
            if (cancelled) false else {
                resource = value
                true
            }
        }
        if (!installed) close(value)
        return installed
    }

    fun release(value: T) {
        val shouldClose = synchronized(lock) {
            if (resource === value) {
                resource = null
                true
            } else false
        }
        if (shouldClose) close(value)
    }

    fun cancel() {
        val current = synchronized(lock) {
            cancelled = true
            resource.also { resource = null }
        }
        current?.let(close)
    }
}

/** Tanıma hataları: UI'ya TÜRKÇE mesaj taşır; iptal, hata kartı ÜRETMEZ. */
class SongRecognitionException(
    val userMessage: String,
    cause: Throwable? = null,
    val isCancellation: Boolean = false,
) : Exception(userMessage, cause)

internal object Errors {
    const val CANCELLED = "Tanıma iptal edildi"
    const val NO_MATCH = "Çevredeki müzik tanınamadı — müziğe biraz daha yaklaştırıp tekrar dene"
    const val RECORD_FAILED = "Mikrofon başlatılamadı — mikrofon iznini kontrol et"
    const val CAPTURE_FAILED = "Kulaklık içi ses yakalanamadı — sistem ses yakalama iznini kontrol et"
    const val RATE_LIMIT = "Shazam şu an istek limitine takıldı — kısa bir süre sonra tekrar dene"
    const val SERVER = "Shazam servisi şu an yanıt vermiyor"
    const val NETWORK = "Ağ hatası — internet bağlantını kontrol et"
    const val FAILED = "Tanıma başarısız — tekrar dene"
    const val CONSENT_REQUIRED = "Shazam'a ses imzası gönderme izni kapalı — önce Ayarlar'dan izin ver"
}

/**
 * FAZ 3.5: Dahili ses yakalama veya mikrofondan gelen çok kanallı / yüksek örnekleme hızlı
 * (48 kHz / 44.1 kHz) PCM ses verisini 16-tap Blackman-Sinc anti-aliasing FIR filtresi ve
 * kesintisiz faz takibi ile 16 kHz mono PCM'e dönüştüren durumlu resampler.
 */
class StatefulMono16kResampler(
    private val inSampleRate: Int,
    private val channelCount: Int,
) {
    private val taps = 16
    private val firKernel: FloatArray
    private var history = FloatArray(taps)
    private var historyCount = 0
    private var phaseRemainder = 0.0
    private val step = inSampleRate.toDouble() / 16000.0
    private val working = FloatArray(inSampleRate / 10 + taps + 2)

    init {
        // Nyquist sınırı 8 kHz, geçiş bandı 7.2 kHz
        val fc = 7200.0 / inSampleRate
        val kernel = FloatArray(taps)
        val m = taps - 1
        var sum = 0.0
        for (i in 0 until taps) {
            val n = i - m / 2.0
            val sinc = if (kotlin.math.abs(n) < 1e-6) 1.0 else kotlin.math.sin(2.0 * Math.PI * fc * n) / (Math.PI * n)
            val blackman = 0.42 - 0.5 * kotlin.math.cos(2.0 * Math.PI * i / m) + 0.08 * kotlin.math.cos(4.0 * Math.PI * i / m)
            val w = sinc * blackman
            kernel[i] = w.toFloat()
            sum += w
        }
        firKernel = FloatArray(taps) { (kernel[it] / sum).toFloat() }
    }

    fun process(rawShorts: ShortArray, readShorts: Int, out: ByteArrayOutputStream, targetBytes: Int) {
        if (readShorts <= 0) return
        val frames = readShorts / channelCount
        require(readShorts <= rawShorts.size)
        require(historyCount + frames <= working.size) {
            "Girdi bloğu 100 ms kayıt tamponundan büyük"
        }
        System.arraycopy(history, 0, working, 0, historyCount)
        for (f in 0 until frames) {
            if (channelCount == 2) {
                val l = rawShorts[f * 2].toInt()
                val r = rawShorts[f * 2 + 1].toInt()
                working[historyCount + f] = ((l + r) * 0.5f) / 32768.0f
            } else {
                working[historyCount + f] = rawShorts[f].toFloat() / 32768.0f
            }
        }

        val totalLen = historyCount + frames
        var curPos = phaseRemainder
        while (curPos + taps <= totalLen && out.size() < targetBytes) {
            val baseIdx = curPos.toInt()
            val frac = (curPos - baseIdx).toFloat()
            // 16-tap FIR filtre konvolüsyonu
            var filteredSample = 0.0f
            for (k in 0 until taps) {
                val idx = baseIdx + k
                val s0 = working[idx]
                val s1 = if (idx + 1 < totalLen) working[idx + 1] else s0
                val interp = s0 + frac * (s1 - s0)
                filteredSample += interp * firKernel[k]
            }

            val pcm16 = (filteredSample * 32767.0f).toInt().coerceIn(-32768, 32767).toShort()
            out.write(pcm16.toInt() and 0xFF)
            out.write((pcm16.toInt() shr 8) and 0xFF)

            curPos += step
        }

        // 3. Gelecek blok için geçmişi ve faz kalıntısını sakla
        val consumedSamples = curPos.toInt()
        val remainingSamples = totalLen - consumedSamples
        historyCount = kotlin.math.min(taps, remainingSamples)
        if (historyCount > 0) {
            System.arraycopy(working, totalLen - historyCount, history, 0, historyCount)
        }
        phaseRemainder = curPos - consumedSamples
    }
}
