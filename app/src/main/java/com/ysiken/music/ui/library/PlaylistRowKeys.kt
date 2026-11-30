package com.ysiken.music.ui.library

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
internal data class KeyedSongRow<T>(
    val item: T,
    val key: String,
    val index: Int,
)

/**
 * Saf anahtar üreticisi (unit test kontratı: PlaylistRowKeysTest).
 *
 * - `idOf` null/boş dönerse satır yine de benzersiz anahtar alır.
 * - Aynı id iki kez gelse bile sıra eki (`#index`) çakışmayı önler.
 * - Üretilen anahtar sayısı daima `items.size` kadardır ve hepsi benzersizdir.
 */
internal fun <T> keyedSongRows(
    items: List<T>,
    idOf: (T) -> String?,
): List<KeyedSongRow<T>> = items.mapIndexed { index, item ->
    val id = idOf(item)
    val prefix = if (id.isNullOrBlank()) "row" else id
    KeyedSongRow(item = item, key = "$prefix#$index", index = index)
}
