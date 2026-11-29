package com.ysiken.music.data.auth

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.inject.Inject
import javax.inject.Singleton

/**
 * YouTube Music web oturumunu Android Keystore içindeki AES-256-GCM
 * anahtarıyla şifreleyerek saklar.
 *
 * - Anahtar `AndroidKeyStore` içinde üretilir, cihazdan çıkmaz.
 * - Her yazımda rastgele 12 baytlık IV ve 128-bit GCM tag kullanılır.
 * - Çözme başarısız olursa blob temizlenir; uygulama misafir moduna döner.
 * - `ysiken_auth_secure` prefs dosyası E12 gereği bulut yedeğinden ve cihaz
 *   aktarımından hariç tutulur (backup_rules.xml / data_extraction_rules.xml).
 */
@Singleton
class SecureYouTubeSessionStorage @Inject constructor(
    @ApplicationContext context: Context,
) : YouTubeSessionStore {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val crypto = KeystoreAesGcmCrypto()

    init {
        // Eski resmî OAuth sürümünden kalan şifreli blob'ları açılışta
        // temizle; artık hiçbir kod bunları okumuyor.
        prefs.edit()
            .remove(LEGACY_KEY_TOKENS)
            .remove(LEGACY_KEY_PENDING)
            .apply()
    }

    @Synchronized
    override fun load(): YouTubeSession? {
        val blob = prefs.getString(KEY_SESSION, null) ?: return null
        val decrypted = runCatching { crypto.decrypt(blob) }.getOrElse { error ->
            Log.w(TAG, "YouTube oturum blob'u çözülemedi; güvenli şekilde temizleniyor", error)
            prefs.edit().remove(KEY_SESSION).commit()
            return null
        }
        val session = runCatching {
            json.decodeFromString<YouTubeSession>(decrypted)
        }.getOrElse { error ->
            Log.w(TAG, "YouTube oturum JSON'u bozuk; temizleniyor", error)
            prefs.edit().remove(KEY_SESSION).commit()
            return null
        }
        if (!session.isLoggedIn) {
            prefs.edit().remove(KEY_SESSION).commit()
            return null
        }
        return session
    }

    @Synchronized
    override fun save(session: YouTubeSession) {
        require(session.isLoggedIn) { "Geçerli SAPISID çerezi olmadan oturum kaydedilemez" }
        val encrypted = crypto.encrypt(
            json.encodeToString(YouTubeSession.serializer(), session),
        )
        if (!prefs.edit().putString(KEY_SESSION, encrypted).commit()) {
            throw IOException("YouTube oturumu güvenli depoya yazılamadı")
        }
    }

    @Synchronized
    override fun clear() {
        if (!prefs.edit()
            .remove(KEY_SESSION)
            // Eski resmi OAuth sürümünden kalan blob'lar artık kullanılmıyor.
            .remove(LEGACY_KEY_TOKENS)
            .remove(LEGACY_KEY_PENDING)
            .commit()
        ) {
            throw IOException("YouTube oturumu güvenli depodan silinemedi")
        }
    }

    private companion object {
        const val TAG = "SecureYouTubeSessionStorage"
        const val PREFS_NAME = "ysiken_auth_secure"
        const val KEY_SESSION = "youtube_session_v1"
        const val LEGACY_KEY_TOKENS = "oauth_tokens_v1"
        const val LEGACY_KEY_PENDING = "oauth_pending_v1"
    }
}

/**
 * Android Keystore AES/GCM yardımcı sınıfı. Her işlemde yeni `Cipher`
 * örneği kullanılır; `Cipher` thread-safe değildir.
 */
private class KeystoreAesGcmCrypto {

    @Synchronized
    fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
        val payload = ByteBuffer.allocate(VERSION_BYTES + iv.size + ciphertext.size)
            .put(VERSION)
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.getEncoder().encodeToString(payload)
    }

    @Synchronized
    fun decrypt(encoded: String): String {
        val payload = Base64.getDecoder().decode(encoded)
        require(payload.size > VERSION_BYTES + IV_BYTES + GCM_TAG_BITS / 8) {
            "Şifreli oturum blob'u çok kısa"
        }
        require(payload[0] == VERSION) { "Bilinmeyen oturum blob sürümü" }
        val iv = payload.copyOfRange(VERSION_BYTES, VERSION_BYTES + IV_BYTES)
        val ciphertext = payload.copyOfRange(VERSION_BYTES + IV_BYTES, payload.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            getOrCreateKey(),
            GCMParameterSpec(GCM_TAG_BITS, iv),
        )
        return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
    }

    @Synchronized
    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build(),
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "ysiken_music_youtube_session_aes_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val IV_BYTES = 12
        const val VERSION_BYTES = 1
        val VERSION: Byte = 1
    }
}
