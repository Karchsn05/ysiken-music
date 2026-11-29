package com.ysiken.music.data.settings

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * P1-2 (release-readiness) — SecureVkTokenStorage sözleşmesi.
 *
 * Robolectric JVM'inde `AndroidKeyStore` sağlayıcısı YOK; bu yüzden
 * testler [VkTokenCrypto] soyutlamasına JVM dostu GERÇEK bir AES-GCM
 * gerçekleştirmesi geçirir (gerçek Cipher, yalnız anahtar kaynağı Keystore
 * değil — şifreleme formatı üretimdekiyle bayt uyumlu: v1 + IV(12) + tag(128)).
 */
@ConscryptMode(ConscryptMode.Mode.OFF)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SecureVkTokenStorageTest {

    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Before
    fun clearPreferences() {
        context.getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)
            .edit().clear().commit()
        context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }

    @Test
    fun `save and load round-trip across instances uses only the secure prefs file`() {
        val token = "remixsid=abc123; remixsidhw_secret=xyz"
        assertTrue(SecureVkTokenStorage(context, JvmAesGcmCrypto()).save(token))

        // Yeni instance (aynı prefs + aynı anahtar) token'ı geri okur.
        val reloaded = SecureVkTokenStorage(context, JvmAesGcmCrypto()).load()
        assertEquals(token, reloaded)

        // Token plaintext olarak ysiken_settings'e ASLA yazılmamalı.
        val settingsPrefs = context.getSharedPreferences("ysiken_settings", Context.MODE_PRIVATE)
        assertNull(settingsPrefs.getString("vk_token", null))

        // Diskte yalnız şifreli blob var; GCM ciphertext'i plaintext'i
        // içermez (belirleyici savunma — rastgele eşleşme riski yok).
        val rawBlob = context
            .getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)
            .getString("vk_token_v1", null)
        assertNotNull(rawBlob)
        assertFalse(rawBlob!!.contains(token))
    }

    @Test
    fun `load returns null when secure prefs are empty`() {
        assertNull(SecureVkTokenStorage(context, JvmAesGcmCrypto()).load())
    }

    @Test
    fun `corrupted blob is cleaned up and load returns null`() {
        val securePrefs = context.getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)
        securePrefs.edit().putString("vk_token_v1", "not-a-valid-blob!!").commit()

        assertNull(SecureVkTokenStorage(context, JvmAesGcmCrypto()).load())
        assertNull(securePrefs.getString("vk_token_v1", null))
    }

    @Test
    fun `clear removes the stored token`() {
        val store = SecureVkTokenStorage(context, JvmAesGcmCrypto())
        assertTrue(store.save("remixsid=tok"))
        store.clear()
        assertNull(SecureVkTokenStorage(context, JvmAesGcmCrypto()).load())
    }

    @Test
    fun `save fails closed when crypto cannot encrypt and nothing reaches the disk`() {
        val store = SecureVkTokenStorage(context, ThrowingCrypto())

        assertFalse(store.save("remixsid=tok"))

        val securePrefs = context.getSharedPreferences("ysiken_vk_secure", Context.MODE_PRIVATE)
        assertNull(securePrefs.getString("vk_token_v1", null))
    }

    /** Üretim formatıyla uyumlu JVM AES-256-GCM (v1 + IV(12) + tag(128)).
     *  Anahtar sınıf düzeyinde TEK — üretimdeki kalıcı Keystore alias'ının
     *  karşılığı: instance'lar arası (process restart) aynı anahtar. */
    private class JvmAesGcmCrypto : VkTokenCrypto {
        private val key = SHARED_TEST_KEY

        override fun encrypt(plaintext: String): String {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val ciphertext = cipher.doFinal(plaintext.toByteArray(StandardCharsets.UTF_8))
            val payload = ByteBuffer.allocate(1 + iv.size + ciphertext.size)
                .put(VERSION)
                .put(iv)
                .put(ciphertext)
                .array()
            return Base64.getEncoder().encodeToString(payload)
        }

        override fun decrypt(encoded: String): String {
            val payload = Base64.getDecoder().decode(encoded)
            require(payload.size > 1 + IV_BYTES + GCM_TAG_BITS / 8) { "blob kısa" }
            require(payload[0] == VERSION) { "bilinmeyen sürüm" }
            val iv = payload.copyOfRange(1, 1 + IV_BYTES)
            val ciphertext = payload.copyOfRange(1 + IV_BYTES, payload.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            return String(cipher.doFinal(ciphertext), StandardCharsets.UTF_8)
        }

        companion object {
            /** Test sınıfı boyunca kararlı anahtar — Keystore alias kalıcılığı. */
            private val SHARED_TEST_KEY: javax.crypto.SecretKey by lazy {
                KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
            }

            private const val GCM_TAG_BITS = 128
            private const val IV_BYTES = 12
            private val VERSION: Byte = 1
        }
    }

    /** Keystore'un tamamen erişilemez olduğu senaryo (Robolectric'teki gerçek durum). */
    private class ThrowingCrypto : VkTokenCrypto {
        override fun encrypt(plaintext: String): String = error("AndroidKeyStore yok (test)")
        override fun decrypt(encoded: String): String = error("AndroidKeyStore yok (test)")
    }
}
