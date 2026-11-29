package com.ysiken.music.data.auth

import java.security.MessageDigest

/**
 * YouTube Music web çerezlerini InnerTube isteklerinde kullanılacak biçime
 * çevirir.
 *
 * InnerTube'un web istemcisi, oturum açmış kullanıcıyı `Cookie` başlığındaki
 * `SAPISID` (veya `__Secure-3PAPISID`) çereziyle tanır. Her istekte bu
 * çerezden türetilen `SAPISIDHASH <timestamp>_<sha1>` başlığı da gönderilir.
 * Bu, resmi OAuth Bearer akışından tamamen farklıdır.
 */
object YouTubeCookie {

    const val ORIGIN: String = "https://music.youtube.com"

    /** `a=1; b=2` biçimindeki çerez başlığını ada göre ayrıştırır. */
    fun parse(header: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (part in header.split(';', '\n', '\r')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val separator = trimmed.indexOf('=')
            if (separator <= 0) continue
            val name = trimmed.substring(0, separator).trim()
            val value = trimmed.substring(separator + 1).trim()
            if (name.isNotEmpty() && value.isNotEmpty()) {
                result[name] = value
            }
        }
        return result
    }

    /** Aynı ada sahip yinelenen çerezleri tekilleştirir. */
    fun normalize(raw: String): String {
        val seen = LinkedHashSet<String>()
        val parts = ArrayList<String>()
        for (part in raw.split(';', '\n', '\r')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val separator = trimmed.indexOf('=')
            if (separator <= 0) continue
            val name = trimmed.substring(0, separator).trim()
            if (name.isEmpty() || !seen.add(name)) continue
            parts += trimmed
        }
        return parts.joinToString("; ")
    }

    fun hasSapisid(cookie: String): Boolean = !sapisid(cookie).isNullOrBlank()

    /**
     * Öncelik `SAPISID`'dir; yoksa `__Secure-3PAPISID` kullanılır. Her iki
     * çerez de aynı hesabın oturumunu temsil eder.
     */
    fun sapisid(cookie: String): String? {
        val values = parse(cookie)
        return values["SAPISID"]?.takeIf { it.isNotBlank() }
            ?: values["__Secure-3PAPISID"]?.takeIf { it.isNotBlank() }
    }

    /**
     * InnerTube `Authorization` başlığı. Örnek:
     * `SAPISIDHASH 1729000000_ab12...`
     */
    fun authorization(
        cookie: String,
        origin: String = ORIGIN,
        timestampSeconds: Long = System.currentTimeMillis() / 1000L,
    ): String? {
        val sapisid = sapisid(cookie) ?: return null
        val hash = sha1Hex("$timestampSeconds $sapisid $origin")
        return "SAPISIDHASH ${timestampSeconds}_$hash"
    }

    internal fun sha1Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
            .digest(value.toByteArray(Charsets.UTF_8))
        val out = CharArray(digest.size * 2)
        val hex = "0123456789abcdef"
        for (i in digest.indices) {
            val b = digest[i].toInt() and 0xff
            out[i * 2] = hex[b ushr 4]
            out[i * 2 + 1] = hex[b and 0x0f]
        }
        return String(out)
    }
}
