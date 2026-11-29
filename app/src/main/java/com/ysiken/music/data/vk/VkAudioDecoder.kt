package com.ysiken.music.data.vk

/**
 * VK Audio URL decoder. Handles modern direct audio streams (.mp3 / .m3u8),
 * direct VK CDN links, and unmasks reverse-engineered audio hashes if present.
 * Implements the standard canonical algorithm (compatible with python273/vk_api).
 */
object VkAudioDecoder {

    private const val VK_STR = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMN0PQRSTUVWXYZO123456789+/="

    /**
     * Decodes and cleans VK audio URLs. If the URL is already an unmasked direct
     * HTTP(S) stream, it returns immediately without alterations.
     */
    fun decode(url: String, userId: Long = 0L): String {
        if (url.isBlank()) return ""
        val clean = url.trim()
        if (!clean.contains("extra=") && !clean.contains("audio_api_unavailable")) {
            return clean
        }

        return runCatching {
            val parts = clean.split("?extra=")
            if (parts.size < 2) return clean
            val queryParts = parts[1].split("#")
            val val1 = queryParts.getOrNull(0).orEmpty()
            val val2 = queryParts.getOrNull(1).orEmpty()
            if (val1.isBlank()) return clean

            var tstr = vkO(val1)
            val opsList = vkO(val2).split('\t').reversed()

            for (opData in opsList) {
                if (opData.isBlank()) continue
                val splitOp = opData.split('\u000b')
                val cmd = splitOp[0]
                val arg = splitOp.getOrNull(1)

                when (cmd) {
                    "v" -> tstr = tstr.reversed()
                    "r" -> arg?.toIntOrNull()?.let { tstr = vkR(tstr, it) }
                    "x" -> if (!arg.isNullOrEmpty()) { tstr = vkXor(tstr, arg[0]) }
                    "s" -> arg?.toIntOrNull()?.let { tstr = vkS(tstr, it) }
                    "i" -> arg?.toIntOrNull()?.let { tstr = vkI(tstr, it, userId) }
                }
            }

            if (tstr.startsWith("http://") || tstr.startsWith("https://")) {
                tstr
            } else {
                parts[0] + (if (tstr.isNotBlank()) "?$tstr" else "")
            }
        }.getOrDefault(clean)
    }

    private fun vkO(str: String): String {
        val result = StringBuilder()
        var index2 = 0
        var i = 0

        for (s in str) {
            val symIndex = VK_STR.indexOf(s)
            if (symIndex != -1) {
                if (index2 % 4 != 0) {
                    index2++
                    i = (i shl 6) + symIndex
                    val shift = (-2 * index2) and 6
                    val charCode = 0xFF and (i ushr shift)
                    result.append(charCode.toChar())
                } else {
                    i = symIndex
                    index2++
                }
            }
        }
        return result.toString()
    }

    private fun vkR(str: String, i: Int): String {
        val vkStr2 = VK_STR + VK_STR
        val vkStr2Len = vkStr2.length
        val result = StringBuilder()

        for (s in str) {
            val index = vkStr2.indexOf(s)
            if (index != -1) {
                var offset = index - i
                if (offset < 0) {
                    offset += vkStr2Len
                }
                result.append(vkStr2[offset])
            } else {
                result.append(s)
            }
        }
        return result.toString()
    }

    private fun vkXor(str: String, xorChar: Char): String {
        val xorVal = xorChar.code
        val result = StringBuilder()
        for (s in str) {
            result.append((s.code xor xorVal).toChar())
        }
        return result.toString()
    }

    private fun vkSChild(t: String, eInit: Int): List<Int> {
        val i = t.length
        if (i == 0) return emptyList()

        val o = mutableListOf<Int>()
        var e = eInit
        for (a in (i - 1) downTo 0) {
            e = ((i * (a + 1)) xor (e + a)) % i
            if (e < 0) e += i
            o.add(e)
        }
        return o.reversed()
    }

    private fun vkS(t: String, e: Int): String {
        val i = t.length
        if (i == 0) return t

        val o = vkSChild(t, e)
        val chars = t.toCharArray()

        for (a in 1 until i) {
            val spliceIndex = o[i - 1 - a]
            if (spliceIndex in chars.indices) {
                val tmp = chars[a]
                chars[a] = chars[spliceIndex]
                chars[spliceIndex] = tmp
            }
        }
        return String(chars)
    }

    private fun vkI(t: String, e: Int, userId: Long): String {
        return vkS(t, (e xor userId.toInt()))
    }
}
