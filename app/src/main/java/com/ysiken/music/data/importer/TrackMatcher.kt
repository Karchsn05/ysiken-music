package com.ysiken.music.data.importer

import com.ysiken.music.domain.model.Song

/**
 * Scores source-platform tracks against YouTube Music search candidates using
 * title similarity, artist overlap and a duration window (±5 s preferred, per spec).
 */
object TrackMatcher {

    private const val TITLE_WEIGHT = 0.55
    private const val ARTIST_WEIGHT = 0.25
    private const val DURATION_WEIGHT = 0.20

    const val ACCEPT_THRESHOLD = 0.55

    fun score(imported: ImportedTrack, candidate: Song): Double {
        val titleSim = similarity(normalize(imported.title), normalize(candidate.title))
        val artistSim = artistSimilarity(imported.artist, candidate.artist)
        val durationSim = durationSimilarity(imported.durationMs / 1000.0, candidate.durationSec.toDouble())
        return TITLE_WEIGHT * titleSim + ARTIST_WEIGHT * artistSim + DURATION_WEIGHT * durationSim
    }

    /** Best candidate above the accept threshold, null when nothing is close enough. */
    fun best(imported: ImportedTrack, candidates: List<Song>): Song? =
        candidates.asSequence()
            .filter { it.videoId.isNotBlank() }
            .map { it to score(imported, it) }
            .filter { (song, _) ->
                val importedTitle = normalize(imported.title)
                val titleSimilarity = similarity(importedTitle, normalize(song.title))
                titleSimilarity >= MIN_TITLE_SIMILARITY &&
                    (!isShortGenericTitle(importedTitle) ||
                        artistSimilarity(imported.artist, song.artist) >= MIN_SHORT_TITLE_ARTIST_SIMILARITY)
            }
            .filter { (_, s) -> s >= ACCEPT_THRESHOLD }
            .maxByOrNull { (_, s) -> s }
            ?.first

    private fun durationSimilarity(a: Double, b: Double): Double {
        if (a <= 0.0 || b <= 0.0) return 0.5 // unknown on either side: neutral
        val diff = kotlin.math.abs(a - b)
        return when {
            diff <= 5.0 -> 1.0
            diff <= 10.0 -> 0.6
            diff <= 20.0 -> 0.3
            else -> 0.0
        }
    }

    private fun artistSimilarity(importedArtist: String, candidateArtist: String): Double {
        if (importedArtist.isBlank() || candidateArtist.isBlank()) return 0.5
        val imp = normalize(importedArtist)
        val cand = normalize(candidateArtist)
        if (imp == cand) return 1.0
        val importedTokens = meaningfulArtistTokens(imp)
        val candidateTokens = meaningfulArtistTokens(cand)
        if (importedTokens.isNotEmpty() && candidateTokens.isNotEmpty() &&
            (importedTokens.all { it in candidateTokens } || candidateTokens.all { it in importedTokens })
        ) return 0.95
        // Imported artist may lead a "A, B & C" list; require a whole, distinctive token.
        val tokenHit = importedTokens.any { it in candidateTokens }
        return if (tokenHit) 0.8 else similarity(imp, cand)
    }

    private fun meaningfulArtistTokens(value: String): Set<String> =
        value.split(' ').filter { it.length >= 3 && it !in ARTIST_STOPWORDS }.toSet()

    private fun isShortGenericTitle(title: String): Boolean =
        title.length <= 5 && ' ' !in title && title.isNotBlank()

    fun normalize(text: String): String = buildString {
        for (c in text.lowercase(java.util.Locale.forLanguageTag("tr"))) {
            when {
                c.isLetterOrDigit() -> append(c)
                c == '&' -> append(" and ")
                else -> append(' ')
            }
        }
    }.trim().replace(Regex(" +"), " ")

    /** Levenshtein-based ratio on the normalized strings with transliteration tolerance. */
    fun similarity(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val directSim = computeLevenshtein(a, b)
        val aRank = com.ysiken.music.data.search.SearchRanker.normalize(a)
        val bRank = com.ysiken.music.data.search.SearchRanker.normalize(b)
        val rankSim = if (aRank == bRank) 1.0 else computeLevenshtein(aRank, bRank)
        return maxOf(directSim, rankSim)
    }

    private fun computeLevenshtein(a: String, b: String): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        if (a == b) return 1.0
        val s = if (a.length > b.length) b else a
        val t = if (a.length > b.length) a else b
        var prev = IntArray(s.length + 1) { it }
        var curr = IntArray(s.length + 1)
        for (i in 1..t.length) {
            curr[0] = i
            for (j in 1..s.length) {
                curr[j] = minOf(
                    prev[j] + 1,
                    curr[j - 1] + 1,
                    prev[j - 1] + if (t[i - 1] == s[j - 1]) 0 else 1,
                )
            }
            val temp = prev
            prev = curr
            curr = temp
        }
        return 1.0 - prev[s.length].toDouble() / t.length
    }

    private const val MIN_TITLE_SIMILARITY = 0.5
    private const val MIN_SHORT_TITLE_ARTIST_SIMILARITY = 0.8
    private val ARTIST_STOPWORDS = setOf("the", "and", "feat", "ft", "with", "of", "de", "da", "del", "la", "el")
}
