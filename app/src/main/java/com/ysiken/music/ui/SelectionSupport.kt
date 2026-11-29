package com.ysiken.music.ui

/**
 * REV10 Görev C (K8) — Set-tabanlı toplu-seçim durumunun SAF çekirdeği.
 *
 * PlaylistCleanupRule.kt deseni: Android/Hilt bağımlılığı TAŞIMAZ; seçim
 * toggle'ı PlaylistDetailViewModel VE LibraryViewModel (İndirilenler) tarafından
 * PAYLAŞILIR — "aynı iş ikinci yerde" kopyası olmasın diye TEK doğruluk
 * kaynağı buradadır. Ev deseni (likedIds/downloadedIds emsali): ekran
 * ViewModel'inde StateFlow<Set<String>>; sayaç ayrı map { it.size } akışı;
 * satır-başına derivedStateOf izolasyonu ekranda yapılır (C raporu §5.1).
 */

/** Satır seçimini toggler: videoId kümede YOKSA ekler, VARSA çıkarır.
 *  Boş kümeden ilk toggle seçim modunu AÇAR (mod = küme boş değil); son
 *  seçim kalkınca mod kendiliğinden kapanır — K1 uzun-bas girişiyle aynı
 *  fonksiyon kullanılır. */
fun toggleSelectionId(current: Set<String>, videoId: String): Set<String> =
    current.toMutableSet().apply { if (!add(videoId)) remove(videoId) }
