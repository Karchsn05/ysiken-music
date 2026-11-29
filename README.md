# Ysiken Music

<p align="center">
  <img src="ic_logo.png" width="128" height="128" alt="Ysiken Music Logosu" />
</p>

<p align="center">
  <strong>Güçlü, Reklamsız ve Akıcı Android Müzik İstemcisi</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026--36)-brightgreen" alt="Android Desteği" />
  <img src="https://img.shields.io/badge/Kotlin-2.1.20-blue" alt="Kotlin 2.1.20" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-BOM%202025.10.01-purple" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Media3%20ExoPlayer-1.4.1-orange" alt="Media3" />
  <img src="https://img.shields.io/badge/Lisans-GNU%20GPL%20v3.0-blue.svg" alt="GPL v3.0" />
</p>

---

## Genel Bakış

**Ysiken Music**, modern Android standartları (Jetpack Compose, Media3 ExoPlayer) ve yerel Rust SIMD çekirdeği üzerine inşa edilmiş, hafif ve gizlilik odaklı bir müzik istemcisidir.

Ağır üçüncü parti kütüphanelerden arındırılmış sade mimarisi sayesinde düşük depolama alanı kaplar, batarya dostudur ve minimum kaynakla çalışır.

---

## Öne Çıkan Yetenekler

- **Akıcı Oynatıcı**: Media3 ExoPlayer motoru ile kesintisiz arka plan oynatma ve kilit ekranı kontrolleri.
- **Akıllı Arama & Keşfet**: YouTube Music tabanlı geniş içerik arama, şarkı, albüm ve çalma listesi desteği.
- **Rust SIMD Çekirdeği**: NEON/AVX2 hızlandırmalı bulanık arama, akıllı renk paleti çıkarımı ve çevrimdışı ses parmak izi algoritması.
- **Senkronize Şarkı Sözleri**: LRCLIB ve YouTube kaynaklı zaman damgalı sözler, çevrimdışı önbellek ve yüzen söz penceresi desteği.
- **Jam (Birlikte Dinleme)**: MQTT protokolü üzerinden oda koduyla arkadaşlarınızla eşzamanlı müzik dinleme.
- **Şarkı Tanıma**: Çevrede çalan müziği mikrofon üzerinden yerel algoritmayla tanıma.
- **Çalma Listesi İçe Aktarma**: Farklı platformlardaki listeleri eşleştirerek kitaplığa taşıma.
- **Modern ve Akıcı Tasarım**: Compose tabanlı akıcı arayüz, cam efektleri ve malzeme temaları.

---

## Deneysel Özellikler

Aşağıdaki özellikler **deneysel** aşamadadır. Davranışları, arayüzleri ve performansları sürümden sürüme değişebilir; bazı cihazlarda veya ağ koşullarında kararsızlık görülebilir:

- **HiFi ses** (yüksek çözünürlüklü/arşiv kaynakları),
- **Jam** (birlikte dinleme odaları),
- **Önbellekten şarkı çekme/kaydetme**,
- **Şarkı bulma (mikrofonla tanıma)**.

Proje aktif olarak geliştirilmeye devam etmektedir; bu özellikler zamanla olgunlaşacaktır. Geri bildirim ve hata bildirimleri memnuniyetle karşılanır.

---

## Sorumluluk Reddi (Disclaimer)

> [!NOTE]
> Bu proje yalnızca **eğitim, araştırma ve kişisel kullanım** amacıyla geliştirilmiş açık kaynaklı bir çalışmadır.
> YouTube ve YouTube Music, Google LLC'nin tescilli ticari markalarıdır. Bu projenin Google LLC veya bağlı kuruluşları ile hiçbir ticari veya resmi bağı yoktur.

---

## Derleme

Gereksinimler: **JDK 17**, Android SDK 36, Android NDK (native core için), Rust + Android hedefleri.

```bash
# Debug APK
./gradlew assembleDebug

# Release (imzalı; keystore.properties gerekir)
./gradlew bundleRelease

# Rust native core (Windows)
powershell -File build_rust_core.ps1
```

İmzalama: repo kökünde `keystore.properties` (gitignore'lu) beklenir:

```properties
storeFile=release.keystore
storePassword=...
keyAlias=...
keyPassword=...
```

---

## Lisans

Bu proje [GNU General Public License v3.0](LICENSE) kapsamında lisanslanmıştır.
