package com.ysiken.music.domain.model

/**
 * Next (radyo/kuyruk) sayfa sonucu.
 *
 * Domain katmanı ağ parser tipine bağımlı olmaz: parser ve veri katmanı bu
 * domain tipini üretir/tüketir.
 */
data class QueuePage(
    val songs: List<Song>,
    val continuation: String?,
)
