package com.ysiken.music.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * VK oturum çerezini (remixsid…) Android Keystore içindeki AES-256-GCM
 * anahtarıyla şifreleyerek saklar — `SecureYouTubeSessionStorage` deseninin
 * VK muadili (P1-2, release-readiness).
 *
 * - Anahtar `AndroidKeyStore` içinde üretilir, cihazdan çıkmaz; YouTube
 *   anahtarından AYRI bir alias kullanır (biri sızsın öteki etkilenmesin).
 * - Her yazımda rastgele 12 baytlık IV ve 128-bit GCM tag kullanılır.
 * - Blob, `ysiken_settings` yerine AYRI bir prefs dosyasında tutulur
 *   (`ysiken_vk_secure`) ki yedek/aktarım kuralları hedeflenebilsin.
 * - Çözme başarısız olursa blob temizlenir; VK oturumu düşer, kullanıcı
 *   yeniden giriş yapar ("misafir moduna dön" doktrini — YouTube hattıyla
 *   uyumlu).
 *
 * [save] başarısızlıkta istisna ATMAZ, `false` döner: çağıran
 * (`SettingsRepository`) plaintext'i geri yazmamalı; token yalnız
 * oturum-içi yaşar. Bu davranış YouTube hattının IOException fırlatan
 * sözleşmesinden bilinçli olarak farklıdır — ayarlar akışı Keystore
 * arızasında çökmemelidir.
 */
class SecureVkTokenStorage(
    context: Context,
    private val crypto: VkTokenCrypto = KeystoreAesGcmVkCrypto(),
) {

    private val prefs =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * Token'ı şifreleyip güvenli depoya yazar.
     * @return true = şifreli blob diske yazıldı; false = şifreleme/commit
     *         başarısız (çağıran token'ı yalnız oturum-içi tutmalı,
     *         plaintext'i ASLA geri yazmamalı).
     */
    @Synchronized
    fun save(token: String): Boolean {
        val encrypted = runCatching { crypto.encrypt(token) }.getOrElse { error ->
            Log.w(TAG, "VK token şifrelenemedi; kalıcı yazma yapılmadı", error)
            return false
        }
        return prefs.edit().putString(KEY_TOKEN, encrypted).commit()
    }

    /** Şifreli token'ı çözer; blob yoksa/bozuksa null döner (blob silinir). */
    @Synchronized
    fun load(): String? {
        val blob = prefs.getString(KEY_TOKEN, null) ?: return null
        return runCatching { crypto.decrypt(blob) }.getOrElse { error ->
            Log.w(TAG, "VK token blob'u çözülemedi; güvenli şekilde temizleniyor", error)
            prefs.edit().remove(KEY_TOKEN).commit()
            null
        }
    }

    /** Güvenli depodaki token'ı siler (logout). Silme commit edilemezse
     *  yalnız uyarı loglanır — logout akışı engellenmez. */
    @Synchronized
    fun clear() {
        if (!prefs.edit().remove(KEY_TOKEN).commit()) {
            Log.w(TAG, "VK güvenli depodan silme commit edilemedi")
        }
    }

    private companion object {
        const val TAG = "SecureVkTokenStorage"

        /** Yedek/aktarım kurallarının hedefleyeceği ayrı prefs dosyası.
         *  (backup_rules.xml / data_extraction_rules.xml dışlayıcıları
         *  worker-ui'ye raporlanmıştır — `ysiken_vk_secure.xml`.) */
        const val PREFS_NAME = "ysiken_vk_secure"
        const val KEY_TOKEN = "vk_token_v1"
    }
}

/**
 * AES-GCM blob şifreleme soyutlaması. Robolectric JVM'inde `AndroidKeyStore`
 * sağlayıcısı bulunmadığı için birim testleri JVM dostu bir gerçekleştirme
 * geçebilir ([VkTokenCrypto] — gerçek Cipher, yalnız anahtar kaynağı farklı);
 * üretimde Android Keystore kullanılır.
 */
interface VkTokenCrypto {
    fun encrypt(plaintext: String): String
    fun decrypt(encoded: String): String
}

/**
 * Android Keystore AES-256-GCM gerçekleştirmesi — YouTube hattındaki
 * `KeystoreAesGcmCrypto`nun bağımsız VK muadili. Her işlemde yeni `Cipher`
 * örneği kullanılır; `Cipher` thread-safe değildir.
 */
private class KeystoreAesGcmVkCrypto : VkTokenCrypto {

    @Synchronized
    override fun encrypt(plaintext: String): String {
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
    override fun decrypt(encoded: String): String {
        val payload = Base64.getDecoder().decode(encoded)
        require(payload.size > VERSION_BYTES + IV_BYTES + GCM_TAG_BITS / 8) {
            "Şifreli VK blob'u çok kısa"
        }
        require(payload[0] == VERSION) { "Bilinmeyen VK blob sürümü" }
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

        /** YouTube anahtarından AYRI alias — izolasyon. */
        const val KEY_ALIAS = "ysiken_music_vk_token_aes_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val GCM_TAG_BITS = 128
        const val IV_BYTES = 12
        const val VERSION_BYTES = 1
        val VERSION: Byte = 1
    }
}
