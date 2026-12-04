# Third-Party Notices and Open-Source Attributions

This document records the open-source libraries, tools, and upstream reference algorithms used or adapted in `com.ysiken.music` (including both the Android/Kotlin application and the `rust-core` native library).

---

## 1. Referenced & Adapted Open-Source Projects / Algorithms

| Project | Upstream Repository / Author | License | Usage Area in `ysiken` |
|---|---|---|---|
| **SongRec** | `marin-m/SongRec` | GPL-3.0 | Shazam audio fingerprinting algorithm (2048-sample Hanning window, radix-2 FFT, frequency/temporal peak spreading, 48-byte signature header + CRC-32 binary format) ported in `rust-core/src/shazam/` and `app/src/main/java/com/ysiken/music/data/recognition/shazam/ShazamFingerprint.kt`. |
| **Audile** | `AudileTeam/Audile` | GPL-3.0 | Native Rust Shazam signature format reference (`reference_signature_format.rs`) in `rust-core/src/shazam/signature_format.rs` and `ShazamFingerprint.kt`. |
| **ReVanced / RVX (ReVanced Extended)** | `ReVanced` / `inotia00` | GPL-3.0 | InnerTube client selection order (`ANDROID_NO_SDK`), `timeZone` / `utcOffsetMinutes` request context fields, and `visitorData` refresh / stream fallback patterns in `core/network/Innertube.kt` and `core/network/InnertubeClient.kt`. |
| **yt-dlp** | `yt-dlp/yt-dlp` | The Unlicense | YouTube client PO-token behavior tables, signature deciphering, and `n`-parameter transformation patterns referenced in `core/network/Innertube.kt`, `core/network/InnertubeClient.kt`, and `rust-core/src/cipher/`. |
| **InnerTune / RiMusic / Metrolist** | `z-huang/InnerTune`, `fast4x/RiMusic`, `mostafaalagamy/Metrolist` | GPL-3.0 | YouTube Music search ranking heuristics (Topic channels, studio album prioritization) and WebView cookie / `visitorData` session extraction patterns in `data/search/SearchRanker.kt` and `ui/settings/YouTubeLoginDialog.kt`. |

---

## 2. Android / JVM Dependencies (`gradle/libs.versions.toml`)

| Library | Artifact / Coordinate | Version | License | Usage Area |
|---|---|---|---|---|
| **AndroidX Media3 (ExoPlayer)** | `androidx.media3:media3-{exoplayer,session,datasource,datasource-okhttp,ui}` | `1.9.4` | Apache-2.0 | Media playback engine, `MediaSessionService`, `SimpleCache`, `CacheDataSource`, and OkHttp data sources (`core/player/**`, `data/downloader/DownloadEngine.kt`). |
| **AndroidX Room** | `androidx.room:room-{runtime,ktx,compiler}` | `2.7.2` | Apache-2.0 | Local SQLite database, DAOs, and migrations (`core/database/**`). |
| **AndroidX Jetpack Compose** | `androidx.compose.*` (`compose-bom` `2025.10.01`, `compose-ui` `1.9.5`) | `1.9.5` | Apache-2.0 | Declarative UI screens, animations, and material components (`ui/**`, `MainActivity.kt`). |
| **AndroidX Core / Lifecycle / Activity / Navigation / Palette / ExifInterface / ProfileInstaller / Splashscreen** | `androidx.core:core-ktx`, `androidx.lifecycle:*`, `androidx.activity:activity-compose`, `androidx.navigation:navigation-compose`, `androidx.palette:palette-ktx`, `androidx.exifinterface:exifinterface`, `androidx.profileinstaller:profileinstaller`, `androidx.core:core-splashscreen` | See `libs.versions.toml` | Apache-2.0 | App lifecycle, navigation graph, artwork color extraction fallback, EXIF handling, baseline profile installation, and splash screen. |
| **Dagger Hilt** | `com.google.dagger:hilt-android`, `androidx.hilt:hilt-navigation-compose` | `2.59.2` / `1.2.0` | Apache-2.0 | Dependency injection across repositories, services, and ViewModels (`di/**`). |
| **Kotlin & Kotlinx (Coroutines, Serialization)** | `org.jetbrains.kotlin:*`, `org.jetbrains.kotlinx:kotlinx-coroutines-{android,guava}`, `org.jetbrains.kotlinx:kotlinx-serialization-json` | `2.2.10` / `1.9.0` / `1.7.3` | Apache-2.0 | Language runtime, structured concurrency, and JSON serialization (`core/network/**`, `data/**`). |
| **OkHttp** | `com.squareup.okhttp3:okhttp` | `4.12.0` | Apache-2.0 | HTTP networking, multi-segment downloads, InnerTube & sync requests (`core/network/**`, `data/downloader/**`, `data/sync/**`). |
| **Coil Compose** | `io.coil-kt:coil-compose` | `2.7.0` | Apache-2.0 | Asynchronous album art and thumbnail loading in Compose UI (`ui/**`). |
| **Kyant0 Backdrop** | `io.github.kyant0:backdrop` | `1.0.0` | Apache-2.0 | Real-time liquid-glass backdrop blur and refraction UI effects (`ui/**`). |
| **Eclipse Paho MQTT** | `org.eclipse.paho:org.eclipse.paho.client.mqttv3` | `1.2.5` | EPL-2.0 / EDL-1.0 | MQTT v3 transport for Jam remote listening sessions (`data/jam/JamInternetLink.kt`). |
| **JAudioTagger** | `net.jthink:jaudiotagger` | `3.0.1` | LGPL-2.1-or-later | Metadata and cover artwork tagging for downloaded `.m4a`, `.mp3`, `.flac`, `.ogg`/`.opus` files (`data/downloader/AudioTagger.kt`). |

### Test-Only JVM Dependencies
| Library | Artifact / Coordinate | Version | License | Usage Area |
|---|---|---|---|---|
| **JUnit 4** | `junit:junit` | `4.13.2` | EPL-1.0 | Unit test runner (`app/src/test/**`). |
| **Robolectric** | `org.robolectric:robolectric` | `4.18.1` | MIT | Android framework unit testing without emulator (`app/src/test/**`). |
| **OkHttp MockWebServer** | `com.squareup.okhttp3:mockwebserver` | `4.12.0` | Apache-2.0 | Local HTTP stubbing for network & pagination tests. |
| **Roborazzi** | `io.github.takahirom.roborazzi:roborazzi*` | `1.80.0` | Apache-2.0 | Compose UI screenshot regression tests. |

---

## 2b. Fonts

| Font | Version | License | Usage |
|---|---|---|---|
| **Inter** | `app/src/main/res/font/inter_{regular,medium,semibold,bold}.ttf` | SIL Open Font License 1.1 (OFL-1.1) | Application UI typography. |

### SIL Open Font License 1.1 — Inter

Copyright (c) 2016 The Inter Project Authors (https://github.com/rsms/inter).

This Font Software is licensed under the SIL Open Font License, Version 1.1.
The full license text is in [`LICENSES/OFL-1.1.txt`](LICENSES/OFL-1.1.txt).
This license is available with a FAQ at: https://openfontlicense.org.
The Font Software may be used, studied, modified and redistributed freely as
long as it is not sold by itself. The reserved font name "Inter" may not be
used for modified versions without permission.

---

## 3. Rust Native Core Dependencies (`rust-core/Cargo.toml`)

| Crate | Version | License | Usage Area |
|---|---|---|---|
| **jni** (`jni-rs`) | `0.21.1` | MIT / Apache-2.0 | JNI bridge between Kotlin (`NativeBridge.kt`) and Rust (`rust-core/src/lib.rs`, `rust-core/src/jni_guard.rs`). |
| **nucleo-matcher** | `0.3.1` | MPL-2.0 | High-performance fuzzy text matching in `rust-core/src/search/matcher.rs`. |
| **parking_lot** | `0.12.3` | MIT / Apache-2.0 | Compact mutex/rwlock synchronization primitives in `rust-core`. |
| **byteorder** | `1.5.0` | The Unlicense / MIT | Little-endian / big-endian binary buffer parsing and encoding. |
| **log** | `0.4.21` | MIT / Apache-2.0 | Logging facade across Rust modules. |
| **android_logger** | `0.14.0` | MIT / Apache-2.0 | Android Logcat backend for `log` (`#[cfg(target_os = "android")]`). |
| **memchr** | `2.7` | The Unlicense / MIT | SIMD-accelerated byte/substring search. |
| **crc32fast** | `1.4` | MIT / Apache-2.0 | IEEE CRC-32 checksums for Shazam signature binary packing (`rust-core/src/shazam/signature_format.rs`). |
| **base64** | `0.22` | MIT / Apache-2.0 | Base64 encoding/decoding for Shazam `data:audio/vnd.shazam.sig;base64,...` URIs. |
