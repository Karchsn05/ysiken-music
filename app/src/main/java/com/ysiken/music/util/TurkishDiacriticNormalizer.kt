package com.ysiken.music.util

import java.text.Normalizer
import java.util.Locale

/**
 * Turkish diacritic normalizer and case-folding utility for local search and MediaStore comparisons.
 *
 * Problem: Under the Turkish locale, "I".lowercase(Locale("tr", "TR")) produces 'ı' (dotless i),
 * and "i".uppercase(Locale("tr", "TR")) produces 'İ' (dotted I). Standard Java lowercase()/uppercase()
 * or simple ASCII folding fails for Turkish music titles and artists (e.g., "Işık", "Barış", "İsmail",
 * "Gülşen", "Özgür", "Çetin").
 *
 * This normalizer:
 * 1. Folds case using Locale("tr", "TR") so dotted 'İ' -> 'i' and dotless 'I' -> 'ı'.
 * 2. Unifies dotted/dotless variants: 'ı' and 'İ' both fold to 'i'.
 * 3. Folds Turkish diacritics to their base Latin equivalents:
 *    - 'ç' / 'Ç' -> 'c'
 *    - 'ğ' / 'Ğ' -> 'g'
 *    - 'ı' / 'İ' / 'i' -> 'i'
 *    - 'ö' / 'Ö' -> 'o'
 *    - 'ş' / 'Ş' -> 's'
 *    - 'ü' / 'Ü' -> 'u'
 *    - Loanword circumflexes: 'â' -> 'a', 'î' -> 'i', 'û' -> 'u'
 * 4. Strips remaining decomposed diacritical marks via Normalizer.Form.NFD.
 */
object TurkishDiacriticNormalizer {

    val TR_LOCALE: Locale = Locale("tr", "TR")

    private val COMBINING_MARKS_REGEX = Regex("""\p{M}+""")

    /**
     * Normalizes and folds Turkish and Latin diacritics in the input text using [TR_LOCALE].
     *
     * Both uppercase and lowercase variants of dotted/dotless I ('İ', 'I', 'ı', 'i') map to 'i'.
     * Turkish special characters ('ç', 'ğ', 'ö', 'ş', 'ü') map to their ASCII equivalents ('c', 'g', 'o', 's', 'u').
     */
    fun normalize(text: String?, locale: Locale = TR_LOCALE): String {
        if (text.isNullOrEmpty()) return ""

        // Case fold using the specified Turkish locale
        val lower = text.lowercase(locale)
        val sb = StringBuilder(lower.length)

        for (ch in lower) {
            when (ch) {
                'ı', 'i', '\u0131', '\u0130' -> sb.append('i')
                'ç', 'Ç' -> sb.append('c')
                'ğ', 'Ğ' -> sb.append('g')
                'ö', 'Ö' -> sb.append('o')
                'ş', 'Ş' -> sb.append('s')
                'ü', 'Ü' -> sb.append('u')
                'â', 'Â' -> sb.append('a')
                'î', 'Î' -> sb.append('i')
                'û', 'Û' -> sb.append('u')
                else -> sb.append(ch)
            }
        }

        val folded = sb.toString()
        // Strip any remaining decomposed combining marks (e.g., accents on loanwords)
        return if (folded.any { it.code > 127 }) {
            Normalizer.normalize(folded, Normalizer.Form.NFD).replace(COMBINING_MARKS_REGEX, "")
        } else {
            folded
        }
    }

    /**
     * Checks if [source] contains [query] after Turkish diacritic normalization on both strings.
     * Returns true if normalized [source] contains normalized [query].
     */
    fun matches(source: String?, query: String?, locale: Locale = TR_LOCALE): Boolean {
        if (source.isNullOrEmpty() || query.isNullOrEmpty()) return false
        val normSource = normalize(source, locale)
        val normQuery = normalize(query, locale)
        return normSource.contains(normQuery)
    }
}
