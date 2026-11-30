package com.ysiken.music.ui.components

/**
 * LazyColumn satırı için anahtar + sıra taşıyan model.
 *
 * Neden: `items(count = list.size, key = { list[it].id })` deseni, liste
 * küçüldüğünde (sayfalama / Room invalidasyonu / silme) Compose'un `key`
 * lambda'sını eski indeksle çağırmasına ve `IndexOutOfBoundsException`'a,
 * aynı id iki kez varsa da `IllegalArgumentException: Key ... was already used`
 * hatasına yol açar. Satırlar bu modelle beslendiğinde `key` ve içerik AYNI
 * nesneden okunur; dış listeye indeksle erişim kalmaz.
 */
data class KeyedSongRow<T>(
    val item: T,
    val key: String,
    val index: Int,
)

/**
 * Saf anahtar üreticisi (unit test kontratı: PlaylistRowKeysTest).
 *
 * - `idOf` null/boş dönerse satır `row#index` ile benzersiz anahtar alır.
 * - Aynı id iki kez gelse bile ikinci+ görünüm `id#n` eki alır → çakışma yok.
 * - Anahtarlar SIRA EKİ taşımaz: liste başından satır silinse bile kalan
 *   satırların anahtarı değişmez (animasyon/recompose sıçraması olmaz).
 */
fun <T> keyedSongRows(
    items: List<T>,
    idOf: (T) -> String?,
): List<KeyedSongRow<T>> {
    val occurrences = HashMap<String, Int>(items.size)
    return items.mapIndexed { index, item ->
        val id = idOf(item)
        if (id.isNullOrBlank()) {
            KeyedSongRow(item = item, key = "row#$index", index = index)
        } else {
            val seen = occurrences[id] ?: 0
            occurrences[id] = seen + 1
            KeyedSongRow(
                item = item,
                key = if (seen == 0) id else "$id#$seen",
                index = index,
            )
        }
    }
}
