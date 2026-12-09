package com.ysiken.music.data.jam

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence

internal class JamConnectionLifecycle<T> {
    private var generation = 0L
    private var resource: T? = null

    @Synchronized
    fun begin(): Pair<Long, T?> {
        generation++
        val previous = resource
        resource = null
        return generation to previous
    }

    @Synchronized
    fun invalidate(): T? {
        generation++
        val previous = resource
        resource = null
        return previous
    }

    @Synchronized
    fun installIfCurrent(expectedGeneration: Long, value: T): Boolean {
        if (generation != expectedGeneration) return false
        resource = value
        return true
    }

    @Synchronized
    fun current(): T? = resource

    @Synchronized
    fun isCurrent(expectedGeneration: Long): Boolean = generation == expectedGeneration
}

internal suspend fun retryJamPublish(
    attempts: Int = 15,
    initialBackoffMs: Long = 200L,
    attempt: suspend (Int) -> Boolean,
    onFailure: (Int, Throwable) -> Unit = { _, _ -> },
): Boolean {
    var backoffMs = initialBackoffMs
    for (attemptNumber in 1..attempts) {
        val published = try {
            attempt(attemptNumber)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            onFailure(attemptNumber, failure)
            false
        }
        if (published) return true
        if (attemptNumber < attempts) {
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(1600L)
        }
    }
    return false
}

/**
 * Jam İNTERNET MODU:
 * Tek MQTT istemcisi üzerinden hem /state hem de /cmd akışlarını yönetir.
 * MqttCallbackExtended ile bağlantı kopsa dahi otomatik yeniden bağlanmada
 * abonelikler (subscriptions) kaybolmaz, anında yenilenir.
 * Komutlar (istekler, devir, kuyruk) QoS 1 ile garantili iletilir.
 *
 * 2026-10-03 optimizasyonları:
 *  - Yedekli broker + TLS: P1-4 (release-readiness) sonrası bağlantı
 *    YALNIZCA TLS uçlarından kurulur: ssl://broker.emqx.io:8883 →
 *    ssl://broker.hivemq.com:8883. Cleartext tcp:// yedekler kaldırıldı
 *    (targetSdk≥28 ağ politikası zaten cleartext'i reddediyordu; çalışsaydı
 *    Jam oda token'ı dinlenebilirdi).
 *  - State mesajları RETAINED: yeni katılan misafir, abone olur olmaz son
 *    durumu anında alır (boş bekleme yok, kopya state kaybı yok).
 *  - client lifecycle generation ile senkronize korunur; stale connect kurulamaz.
 */
class JamInternetLink(
    val room: String,
    val isHost: Boolean,
    private val onState: ((JamStatePacket) -> Unit)? = null,
    private val onCommand: ((JamCommand) -> Unit)? = null,
    var onConnected: ((reconnect: Boolean) -> Unit)? = null,
    var isInteractive: Boolean = true,
) {
    private val lifecycle = JamConnectionLifecycle<MqttClient>()

    val stateTopic get() = "ysiken/jam/${room.trim().lowercase()}/state"
    val cmdTopic get() = "ysiken/jam/${room.trim().lowercase()}/cmd"

    companion object {
        const val KEEPALIVE_INTERACTIVE = 120
        const val KEEPALIVE_NON_INTERACTIVE = 180

        /** Kamu brokerlar — P1-4: YALNIZCA TLS. Cleartext tcp:// fallback'ler
         *  kaldırıldı; yedeklilik TLS uçlarıyla korunur (hata toleransı
         *  catch bloğunda değişmedi). */
        private val BROKER_URIS = listOf(
            "ssl://broker.emqx.io:8883",
            "ssl://broker.hivemq.com:8883",
        )
    }

    suspend fun connect() = withContext(Dispatchers.IO) {
        if (!JamAvailability.enabled) return@withContext
        val (myGen, previousClient) = lifecycle.begin()
        runCatching { previousClient?.disconnect(500) }
        runCatching { previousClient?.close() }
        val clientId = "ysiken_" + java.util.UUID.randomUUID().toString().take(12)
        val options = MqttConnectOptions().apply {
            isCleanSession = true
            connectionTimeout = 8
            keepAliveInterval = if (isInteractive) KEEPALIVE_INTERACTIVE else KEEPALIVE_NON_INTERACTIVE
            isAutomaticReconnect = true
            if (isHost) {
                // GHOST-HOST FIX (2026-10-05): Last Will — host çökerse/bağlantı
                // koparsa broker bizim adımıza state topic'ine KÜÇÜK bir retained
                // host_lost paketi yayınlar; retained takeOver/state paketi public
                // broker'da kalıp taze misafiri boş odanın hostu yapmaz.
                // NOT: Yalnız HOST'a LWT verilir — misafirin çökmesi odanın
                // retained state'ini ezmemeli. Graceful leave için ayrıca
                // publishHostLost() (disconnect LWT'yi TETİKLEMEZ).
                setWill(
                    stateTopic,
                    JamPackets.encodeState(
                        JamStatePacket(note = JamPackets.NOTE_HOST_LOST),
                    ).toByteArray(),
                    1,
                    true,
                )
            }
        }

        var lastError: Throwable? = null
        var connected: MqttClient? = null
        for (uri in BROKER_URIS) {
            var mqtt: MqttClient? = null
            try {
                val candidate = MqttClient(uri, clientId, MemoryPersistence())
                mqtt = candidate
                candidate.setCallback(object : MqttCallbackExtended {
                    override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                        Log.i("JamLink", "MQTT connectComplete uri=$serverURI (reconnect=$reconnect, isHost=$isHost)")
                        runCatching { subscribeTopics(mqtt) }
                            .onFailure { Log.e("JamLink", "Failed to re-subscribe topics on reconnect", it) }
                        runCatching { onConnected?.invoke(reconnect) }
                    }

                    override fun connectionLost(cause: Throwable?) {
                        Log.w("JamLink", "MQTT connectionLost", cause)
                    }

                    override fun messageArrived(topic: String?, message: MqttMessage?) {
                        val payload = message?.payload ?: return
                        val text = String(payload)
                        if (topic == stateTopic) {
                            runCatching {
                                JamPackets.decodeState(text)?.let { onState?.invoke(it) }
                            }.onFailure { Log.e("JamLink", "Failed to decode state", it) }
                        } else if (topic == cmdTopic) {
                            runCatching {
                                JamPackets.decodeCommand(text)?.let { onCommand?.invoke(it) }
                            }.onFailure { Log.e("JamLink", "Failed to decode command", it) }
                        }
                    }

                    override fun deliveryComplete(token: IMqttDeliveryToken?) {}
                })
                candidate.connect(options)
                subscribeTopics(candidate)
                Log.i("JamLink", "MQTT connected to $uri")
                connected = candidate
                break
            } catch (t: Throwable) {
                runCatching { mqtt?.close() }
                // WP-09 (sınıf 1): iptal broker hatası sayılmaz (temizlik üstte yapıldı).
                if (t is CancellationException) throw t
                Log.w("JamLink", "Broker $uri failed: ${t.message}")
                lastError = t
                if (!lifecycle.isCurrent(myGen)) break
            }
        }

        val mqtt = connected
        if (mqtt == null) {
            if (!lifecycle.isCurrent(myGen)) return@withContext
            throw (lastError ?: IllegalStateException("Hiçbir broker'a bağlanılamadı"))
        }
        if (!lifecycle.installIfCurrent(myGen, mqtt)) {
            // Bu connect buharlaştı: kurulurken disconnect()/yeni connect geldi.
            // Kurulan client'ı hemen kapat — broker'da kalıcı sızıntı olmasın.
            Log.w("JamLink", "connect() superseded (gen mismatch) — stale client closed")
            runCatching { mqtt.disconnect() }
            runCatching { mqtt.close() }
            return@withContext
        }
    }

    // WP-09 (sınıf 2): abonelik hatası yutulmaz — ilk bağlantıda broker hata
    // yoluna (sonraki broker / bağlanılamadı) düşer, reconnect callback'inde
    // çağıranın runCatching'i loglar. Aksi halde istemci bağlı görünüp hiç
    // paket almayan sahte-başarı durumunda kalıyordu.
    private fun subscribeTopics(mqtt: MqttClient) {
        if (isHost) {
            // Host: misafirlerden gelen komutları dinler (QoS 1)
            mqtt.subscribe(cmdTopic, 1)
            Log.i("JamLink", "Host subscribed to $cmdTopic (QoS 1)")
        } else {
            // Misafir: host'un state paketini dinler (QoS 1 — devir/state kaybı
            // olmasın) ve cmd yanıtlarını dinler (QoS 1)
            mqtt.subscribe(stateTopic, 1)
            mqtt.subscribe(cmdTopic, 1)
            Log.i("JamLink", "Guest subscribed to $stateTopic (QoS 1) and $cmdTopic (QoS 1)")
        }
    }

    /** State yayını: retained — yeni abone son durumu anında alır.
     *  Yalnız nabız tikinde (1 sn döngü) kullanın — retry'sız, sessiz düşer. */
    fun publishState(packet: JamStatePacket, qos: Int = 0) {
        if (!JamAvailability.enabled) return
        val mqtt = lifecycle.current() ?: return
        if (!mqtt.isConnected) return
        runCatching {
            val json = JamPackets.encodeState(packet)
            mqtt.publish(
                stateTopic,
                MqttMessage(json.toByteArray()).apply {
                    this.qos = qos
                    isRetained = true
                },
            )
        }.onFailure { Log.e("JamLink", "Failed to publish state", it) }
    }

    /**
     * ÖNEMLİ geçiş state yayını (retry'lı — 2026-10-05): isPlaying değişimi,
     * seek, takeOver ve TAM kitaplık snapshot'ı için. Bağlantı yoksa/ koparsa
     * publishCommand'teki gibi ~3 sn'ye kadar yeniden dener (retained olduğu
     * için geçiş kaybolmaz). NABIZ TİKİNDE KULLANILMAZ — 1 sn'lik döngüde
     * retry patlaması yaratır; nabız için publishState() kullanın.
     */
    suspend fun publishStateImportant(packet: JamStatePacket, qos: Int = 1): Boolean =
        withContext(Dispatchers.IO) {
            if (!JamAvailability.enabled) return@withContext false
            val json = JamPackets.encodeState(packet)
            retryJamPublish(
                attempt = { _ ->
                    val mqtt = lifecycle.current()
                    if (mqtt == null || !mqtt.isConnected) {
                        false
                    } else {
                        mqtt.publish(
                            stateTopic,
                            MqttMessage(json.toByteArray()).apply {
                                this.qos = qos
                                isRetained = true
                            },
                        )
                        true
                    }
                },
                onFailure = { attempt, failure ->
                    Log.w("JamLink", "Important state publish attempt $attempt failed", failure)
                },
            ).also {
                if (!it) Log.w("JamLink", "Important state publish dropped: client disconnected or publish timed out")
            }
        }

    /**
     * HOST AYRILIŞI (ghost-host fix, 2026-10-05): bağlantı hâlâ açıksa retained
     * oda state'ini küçük bir host_lost paketiyle ezer ve kendi aboneliğini
     * düşürür. Graceful leave bunu çağırır (graceful disconnect LWT'yi
     * tetiklemez); çökme anını bağlantı seçeneklerindeki LWT karşılar.
     */
    fun publishHostLost() {
        if (!JamAvailability.enabled) return
        val mqtt = lifecycle.current() ?: return
        if (!isHost) return
        if (!mqtt.isConnected) return
        runCatching {
            val json = JamPackets.encodeState(
                JamStatePacket(note = JamPackets.NOTE_HOST_LOST),
            )
            mqtt.publish(
                stateTopic,
                MqttMessage(json.toByteArray()).apply {
                    qos = 1
                    isRetained = true
                },
            )
            Log.i("JamLink", "host_lost retained state published — room cleared")
        }.onFailure { Log.e("JamLink", "Failed to publish host_lost", it) }
        runCatching { mqtt.unsubscribe(cmdTopic) }
            .onFailure { Log.w("JamLink", "host_lost unsubscribe failed: ${it.message}") }
    }

    suspend fun publishCommand(cmd: JamCommand): Boolean = withContext(Dispatchers.IO) {
        if (!JamAvailability.enabled) return@withContext false
        val json = JamPackets.encodeCommand(cmd)
        retryJamPublish(
            attempt = { attempt ->
                val mqtt = lifecycle.current()
                if (mqtt == null || !mqtt.isConnected) {
                    false
                } else {
                    mqtt.publish(cmdTopic, MqttMessage(json.toByteArray()).apply { qos = 1 })
                    Log.i("JamLink", "Command published (action=${cmd.action}, attempt=$attempt, qos=1)")
                    true
                }
            },
            onFailure = { attempt, failure ->
                Log.w("JamLink", "Publish attempt $attempt failed", failure)
            },
        ).also {
            if (!it) Log.e("JamLink", "Could not send command: ${cmd.action}, client disconnected timeout")
        }
    }

    fun disconnect() {
        val previousClient = lifecycle.invalidate()
        runCatching { previousClient?.disconnect(500) }
        runCatching { previousClient?.close() }
    }
}
