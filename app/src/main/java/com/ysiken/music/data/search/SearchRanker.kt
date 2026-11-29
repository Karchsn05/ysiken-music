package com.ysiken.music.data.search

import com.ysiken.music.domain.model.Song
import kotlin.math.log10

/**
 * Akıllı Arama Sıralama ve Puanlama Motoru (REV12 — Görev A / P1).
 *
 * Hedef: RiMusic / InnerTune kalitesinde, resmi stüdyo kayıtlarını ve Topic
 * kanallarını %100 en tepeye sıralayan, alakasız amatör cover/loop/konserleri
 * eleyen jilet gibi bir sıralama motoru.
 *
 * Puanlama Kuralları:
 * 1. Topic Kanalı & Sanatçı Önceliği:
 *    - Topic kanalı (" - Topic" ile biten artist/author) veya resmi rozet: +100 puan.
 *    - Resmi stüdyo albüm kaydı (MPREb albumId veya albumName mevcut): +100 puan.
 *    - Resmi sanatçı kanalı (UC ile başlayan artistBrowseId): +30 puan.
 *    - Resmi katalog türü ("Şarkı" / "Song"): +80 puan.
 * 2. Süre Filtresi:
 *    - 60 saniyeden kısa (shorts/teaser/snippet): -500 puan (ele / en alta it).
 *    - 12 dakikadan (720 sn) uzun (canlı konser/set/podcast/1-saat loop): -500 puan.
 *    - Normal şarkı süresi (60..720 sn): +30 puan.
 * 3. Tam İsim & Alaka Eşleşmesi (Title & Artist Match):
 *    - Tam başlık veya "Sanatçı Başlık" / "Başlık Sanatçı" birebir örtüşmesi: +150 puan.
 *    - Başlık sorguyla başlıyor veya sorguyu içeriyor: +80 puan.
 *    - Tüm sorgu kelimeleri başlık veya sanatçıda mevcut: +100 puan.
 *    - Kısmi kelime örtüşmesi: orantılı +50 puana kadar.
 * 4. İstenmeyen Gürültü Cezası (Sorguda özellikle istenmedikçe):
 *    - "cover" sorgulanmamışken başlıkta cover: -250 puan.
 *    - "karaoke" sorgulanmamışken başlıkta karaoke/playback: -250 puan.
 *    - "loop" / "saat" sorgulanmamışken 1 saatlik loop / loop: -400 puan.
 *    - "remix" sorgulanmamışken remix / bass boosted: -100 puan.
 *    - "canlı" / "live" sorgulanmamışken canlı konser: -150 puan.
 * 5. Dinlenme Sayısı Desteği:
 *    - Kanıtlanmış popülerlik için logaritmik hafif destek (en fazla +35 puan).
 */
object SearchRanker {

    /**
     * Verilen sorguya göre şarkıları puanlar, ağır gürültüyü eler,
     * puana göre azalan sıralar ve videoId bazında tekilleştirir.
     */
    fun rank(query: String, songs: List<Song>): List<Song> {
        if (songs.isEmpty()) return emptyList()
        if (com.ysiken.music.core.native.NativeBridge.isNativeAvailable) {
            return com.ysiken.music.core.native.NativeBridge.rankSongs(query, songs)
        }
        return rankFallback(query, songs)
    }

    fun rankFallback(query: String, songs: List<Song>): List<Song> {
        if (songs.isEmpty()) return emptyList()
        val distinctSongs = songs.distinctBy { it.videoId }
        val cleanQuery = normalize(query)
        if (cleanQuery.isBlank()) return distinctSongs

        val relevantSongs = distinctSongs.filter { hasQueryRelevance(cleanQuery, it) }
        if (relevantSongs.isEmpty()) return emptyList()

        val scored = relevantSongs.map { song ->
            song to score(cleanQuery, song)
        }

        val hasQualitySongs = scored.any { it.second > 50 }
        val filtered = if (hasQualitySongs) {
            // Kaliteli stüdyo/şarkı sonuçları varsa bariz gürültüyü (< -150) eler.
            // Ancak aranan kelimelerle eşleşen niş/bağımsız şarkılar asla elenmez.
            scored.filter { (song, s) -> s >= -150 || matchesQuery(cleanQuery, song) }
        } else {
            scored
        }

        return filtered.sortedByDescending { it.second }.map { it.first }
    }

    private fun hasQueryRelevance(cleanQuery: String, song: Song): Boolean {
        val normTitle = normalize(song.title)
        val normArtist = normalize(song.artist)
        if (normTitle.contains(cleanQuery) || normArtist.contains(cleanQuery)) return true

        val queryTokens = cleanQuery.split(" ").filter { it.length > 1 }
        val matchingInBoth = if (queryTokens.isNotEmpty()) {
            queryTokens.count { token -> normTitle.contains(token) || normArtist.contains(token) }
        } else {
            0
        }
        if (matchingInBoth > 0 || matchesQuery(cleanQuery, song)) return true

        val fuzzyTokens = queryTokens.filter { it.length >= 3 }
        if (fuzzyTokens.isEmpty()) return false

        val candidateWords = buildList {
            normTitle.split(" ").forEach { if (it.length >= 3) add(it) }
            normArtist.split(" ").forEach { if (it.length >= 3) add(it) }
            if (fuzzyTokens.size == 1 && cleanQuery.length >= 5) {
                val compactTitle = normTitle.replace(" ", "")
                if (compactTitle.length >= 5) add(compactTitle)
                val compactArtist = normArtist.replace(" ", "")
                if (compactArtist.length >= 5) add(compactArtist)
            }
        }
        return fuzzyTokens.any { token ->
            candidateWords.any { word -> isFuzzyWordMatch(token, word) }
        }
    }

    private fun isFuzzyWordMatch(queryToken: String, candidateWord: String): Boolean {
        if (queryToken.length < 3 || candidateWord.length < 3) return false
        if (queryToken == candidateWord) return true

        val maxDistance = if (queryToken.length >= 7) 2 else 1
        if (kotlin.math.abs(queryToken.length - candidateWord.length) <= maxDistance &&
            damerauLevenshteinWithin(queryToken, candidateWord, maxDistance)
        ) {
            return true
        }

        // Compact subsequence fallback (e.g. "trkn" -> "tarkan", "ylnzlk" -> "yalnizlik")
        return queryToken.length >= 4 &&
            queryToken[0] == candidateWord[0] &&
            queryToken.length < candidateWord.length &&
            queryToken.length * 3 >= candidateWord.length * 2 &&
            isSubsequence(queryToken, candidateWord)
    }

    private fun damerauLevenshteinWithin(a: String, b: String, maxDistance: Int): Boolean {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxDistance || n > 64 || m > 64) return false

        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in 0..n) dp[i][0] = i
        for (j in 0..m) dp[0][j] = j

        for (i in 1..n) {
            var rowMin = Int.MAX_VALUE
            val ai = a[i - 1]
            for (j in 1..m) {
                val cost = if (ai == b[j - 1]) 0 else 1
                var best = minOf(
                    dp[i - 1][j] + 1,
                    dp[i][j - 1] + 1,
                    dp[i - 1][j - 1] + cost,
                )
                if (i > 1 && j > 1 && ai == b[j - 2] && a[i - 2] == b[j - 1]) {
                    best = minOf(best, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = best
                if (best < rowMin) rowMin = best
            }
            if (rowMin > maxDistance + 1) return false
        }
        return dp[n][m] <= maxDistance
    }

    private fun isSubsequence(needle: String, haystack: String): Boolean {
        var ni = 0
        var hi = 0
        while (ni < needle.length && hi < haystack.length) {
            if (needle[ni] == haystack[hi]) ni++
            hi++
        }
        return ni == needle.length
    }

    private fun matchesQuery(cleanQuery: String, song: Song): Boolean {
        val normTitle = normalize(song.title)
        val normArtist = normalize(song.artist)
        if (normTitle.contains(cleanQuery) || (normTitle.length > 2 && cleanQuery.contains(normTitle))) return true
        val queryTokens = cleanQuery.split(" ").filter { it.length > 2 }
        if (queryTokens.isEmpty()) return false
        val matchCount = queryTokens.count { normTitle.contains(it) || normArtist.contains(it) }
        return matchCount >= (queryTokens.size + 1) / 2
    }

    /**
     * Tek bir şarkı için alaka puanı hesaplar.
     */
    fun score(normalizedQuery: String, song: Song): Int {
        var score = 0

        val normTitle = normalize(song.title)
        val normArtist = normalize(song.artist)
        val combined = "$normArtist $normTitle"
        val reverseCombined = "$normTitle $normArtist"

        val queryTokens = normalizedQuery.split(" ").filter { it.length > 1 }
        val matchingInTitle = if (queryTokens.isNotEmpty()) queryTokens.count { normTitle.contains(it) } else 0
        val matchingInBoth = if (queryTokens.isNotEmpty()) {
            queryTokens.count { token -> normTitle.contains(token) || normArtist.contains(token) }
        } else 0

        // 1. TOPIC KANALI, RESMİ STÜDYO KAYDI & SANATÇI ROZETİ (+100)
        // Yalnızca sorgu kelimeleriyle kısmen de olsa örtüşen (relevance > 0) veya genel aramada verilir.
        // Sorgudaki hiçbir kelimeyi içermeyen alakasız şarkılara resmi albüm bonusu dağıtılmaz.
        val hasRelevance = queryTokens.isEmpty() || matchingInBoth > 0 || normTitle.contains(normalizedQuery)
        if (hasRelevance) {
            val isTopic = song.artist.endsWith(" - Topic", ignoreCase = true) ||
                song.title.contains("- Topic", ignoreCase = true)
            if (isTopic) {
                score += 100
            }

            val isOfficialAlbum = song.albumId?.startsWith("MPREb") == true ||
                (!song.albumName.isNullOrBlank() && song.albumName.length > 1)
            if (isOfficialAlbum) {
                score += 100
            }

            if (song.artistBrowseId?.startsWith("UC") == true) {
                score += 30
            }

            if (song.kind.equals("Şarkı", ignoreCase = true) || song.kind.equals("Song", ignoreCase = true)) {
                score += 80
            }
        }

        // 2. SÜRE FİLTRESİ (<60 sn Shorts/teaser, >12 dk konser/loop)
        val duration = song.durationSec
        when {
            duration in 1..59 -> score -= 500
            duration > 720 -> score -= 500
            duration in 60..720 -> score += 30
        }

        // 3. TAM İSİM & KELİME EŞLEŞMESİ
        if (normTitle == normalizedQuery || combined == normalizedQuery || reverseCombined == normalizedQuery) {
            score += 150
        } else if (normArtist == normalizedQuery) {
            score += 150
        } else if (normTitle.startsWith(normalizedQuery)) {
            score += 80
        } else if (normTitle.contains(normalizedQuery)) {
            score += 50
        }

        if (queryTokens.isNotEmpty()) {
            if (matchingInBoth == queryTokens.size) {
                score += 100
            } else {
                score += (matchingInBoth.toDouble() / queryTokens.size * 50).toInt()
            }

            if (matchingInTitle == queryTokens.size) {
                score += 60
            }
        }

        // 4. İSTENMEYEN GÜRÜLTÜ CEZALARI (Sorgu bu terimleri İÇERMİYORSA)
        if (!normalizedQuery.contains("cover") && (normTitle.contains("cover") || normArtist.contains("cover"))) {
            score -= 250
        }
        if (!normalizedQuery.contains("karaoke") && !normalizedQuery.contains("playback")) {
            if (normTitle.contains("karaoke") || normTitle.contains("playback") || normTitle.contains("enstrumantal")) {
                score -= 250
            }
        }
        if (!normalizedQuery.contains("loop") && !normalizedQuery.contains("saat") && !normalizedQuery.contains("hour")) {
            if (normTitle.contains("1 saat") || normTitle.contains("1 hour") ||
                normTitle.contains("10 saat") || normTitle.contains("10 hour") ||
                normTitle.contains("loop")
            ) {
                score -= 400
            }
        }
        if (!normalizedQuery.contains("remix") && (normTitle.contains("remix") || normTitle.contains("bass boosted") || normTitle.contains("slowed"))) {
            score -= 100
        }
        if (!normalizedQuery.contains("canli") && !normalizedQuery.contains("live") && !normalizedQuery.contains("konser")) {
            val isExactTitleMatch = matchingInTitle == queryTokens.size && queryTokens.isNotEmpty()
            if (normTitle.contains("canli konser") || normTitle.contains("live at") || normTitle.contains("live in") || normTitle.contains("konseri")) {
                score -= if (isExactTitleMatch) 40 else 150
            }
        }

        // 5. DİNLENME SAYISI DESTEĞİ (logaritmik)
        if (song.playCount > 0) {
            val playCountBoost = (log10(song.playCount.toDouble().coerceAtLeast(10.0)) * 4).toInt()
            score += playCountBoost.coerceIn(0, 35)
        }

        return score
    }

    fun normalize(text: String): String {
        val out = StringBuilder(text.length)
        var prevIsSpace = true
        var i = 0
        while (i < text.length) {
            val codePoint = text.codePointAt(i)
            i += Character.charCount(codePoint)
            if (codePoint == '\''.code || codePoint == '’'.code || codePoint == '‘'.code) {
                continue // Türkçe kesme işaretlerini atlayıp kelimeyi bütün tutar (Ulaş'a -> ulasa)
            }
            val mapped = when (codePoint) {
                'I'.code, 'ı'.code, 'İ'.code, 'i'.code -> "i"
                'Ö'.code, 'ö'.code, 'ó'.code, 'ò'.code, 'ô'.code, 'õ'.code,
                'Ó'.code, 'Ò'.code, 'Ô'.code, 'Õ'.code -> "o"
                'Ü'.code, 'ü'.code -> "u"
                'Ş'.code, 'ş'.code -> "s"
                'Ç'.code, 'ç'.code -> "c"
                'Ğ'.code, 'ğ'.code -> "g"
                'Â'.code, 'â'.code, 'á'.code, 'à'.code, 'ä'.code, 'ã'.code,
                'Á'.code, 'À'.code, 'Ä'.code, 'Ã'.code -> "a"
                'Î'.code, 'î'.code, 'í'.code, 'ì'.code, 'ï'.code, 'Í'.code, 'Ì'.code, 'Ï'.code -> "i"
                'Û'.code, 'û'.code, 'ú'.code, 'ù'.code, 'Ú'.code, 'Ù'.code -> "u"
                'é'.code, 'è'.code, 'ê'.code, 'ë'.code, 'É'.code, 'È'.code, 'Ê'.code, 'Ë'.code -> "e"
                else -> {
                    val category = Character.getType(codePoint)
                    if (Character.isAlphabetic(codePoint) ||
                        category == Character.DECIMAL_DIGIT_NUMBER.toInt() ||
                        category == Character.LETTER_NUMBER.toInt() ||
                        category == Character.OTHER_NUMBER.toInt()
                    ) {
                        String(Character.toChars(codePoint)).lowercase()
                    } else {
                        " "
                    }
                }
            }
            if (mapped == " ") {
                if (!prevIsSpace) {
                    out.append(' ')
                    prevIsSpace = true
                }
            } else {
                out.append(mapped)
                prevIsSpace = false
            }
        }
        if (out.isNotEmpty() && out[out.length - 1] == ' ') {
            out.setLength(out.length - 1)
        }
        return out.toString()
    }
}
