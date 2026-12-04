# Ysiken Music

<p align="center">
  <img src="ic_logo.png" width="128" height="128" alt="Ysiken Music Logosu" />
</p>

<p align="center">
  <strong>Güçlü, Reklamsız ve Akıcı Android Müzik İstemcisi</strong>
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026--37)-brightgreen" alt="Android Desteği" />
  <img src="https://img.shields.io/badge/Kotlin-2.2.10-blue" alt="Kotlin 2.2.10" />
  <img src="https://img.shields.io/badge/Jetpack%20Compose-BOM%202025.10.01-purple" alt="Jetpack Compose" />
  <img src="https://img.shields.io/badge/Media3%20ExoPlayer-1.9.4-orange" alt="Media3" />
  <img src="https://img.shields.io/badge/Lisans-GNU%20GPL%20v3.0-blue.svg" alt="GPL v3.0" />
</p>

---

## Genel Bakış

**Ysiken Music**, modern Android standartları (Jetpack Compose, Media3 ExoPlayer) ve yerel Rust çekirdeği üzerine inşa edilmiş, hafif ve gizlilik odaklı bir müzik istemcisidir.

Ağır üçüncü parti kütüphanelerden arındırılmış sade mimarisi sayesinde düşük depolama alanı kaplar, batarya dostudur ve minimum kaynakla çalışır.

---

## Öne Çıkan Yetenekler

- **Akıcı Oynatıcı**: Media3 ExoPlayer motoru ile kesintisiz arka plan oynatma ve kilit ekranı kontrolleri.
- **Akıllı Arama & Keşfet**: YouTube Music tabanlı geniş içerik arama, şarkı, albüm ve çalma listesi desteği.
- **Rust Çekirdeği**: Shazam FFT ve dalga formunda NEON hızlandırma; bulanık arama ve renk paleti skaler Rust yolunda çalışır (elle yazılmış AVX2 yolu yoktur).
- **Senkronize Şarkı Sözleri**: LRCLIB zaman damgalı sözler, çevrimdışı önbellek ve yüzen söz penceresi desteği.
- **Jam (Birlikte Dinleme)**: v1.0.3'te güvenlik nedeniyle **devre dışıdır**; şifreli v2 protokolü v1.1.0 için hazırlanmaktadır.
- **Şarkı Tanıma**: Ses parmak izi cihazda üretilir; eşleştirme Shazam sunucusunda yapılır. Konum verisi gönderilmez; yalnız parmak izi, örnek süresi ve saat dilimi iletilir.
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
> YouTube ve YouTube Music, Google LLC'nin; Shazam, Apple Inc.'in; VKontakte, VK Company'nin; Spotify, Spotify AB'nin; Deezer, Deezer SA'nın; Apple Music, Apple Inc.'in tescilli ticari markalarıdır. Archive.org Internet Archive'a aittir.
> Bu projenin adı geçen şirketler veya bağlı kuruluşlarıyla hiçbir ticari veya resmi bağı yoktur. Resmi olmayan istemci/API yolları her an değişebilir; kullanım koşulları kullanıcının sorumluluğundadır.

---

## Gizlilik

- **YouTube/Google**: Arama, akış ve (giriş yapıldıysa) hesap eşitleme istekleri Google uçlarına gider. Oturum çerezleri yalnız Google/YouTube host'larına eklenir.
- **Shazam**: Şarkı tanıma sırasında yalnız ses parmak izi, örnek süresi ve saat dilimi `amp.shazam.com`'a gönderilir; konum gönderilmez. Bu özellik isteğe bağlıdır.
- **LRCLIB**: Söz aramaları `lrclib.net` üzerinden yapılır.
- **VK / Archive.org**: HiFi arama yalnız kullanıcı bu kaynakları seçtiğinde çalışır.
- **GitHub**: Güncelleme denetimi ve uzaktan yapılandırma GitHub/jsDelivr üzerinden yapılır; güncelleme APK'sı SHA-256 ve imza sertifikası doğrulanmadan kurulmaz.
- **Jam**: v1.0.3'te kapalıdır; hiçbir MQTT bağlantısı kurulmaz.
- Uygulamada analitik/reklam SDK'sı yoktur.

---

## Derleme

Gereksinimler: **JDK 17**, Android SDK 37 (build-tools 37.0.0), Android NDK 27.3.13750724 (native core için), Rust + `aarch64-linux-android` / `x86_64-linux-android` hedefleri.

```bash
# Debug APK
./gradlew assembleDebug

# Release (imzalı; keystore.properties ZORUNLU — yoksa build fail-closed durur)
./gradlew assembleRelease

# Rust native core (Windows)
powershell -File build_rust_core.ps1
```

İmzalama: repo kökünde `keystore.properties` (gitignore'lu) **zorunludur**. Anahtar yoksa release/bundle derlemesi debug anahtarına düşmez; açık hatayla durur. Debug anahtarıyla yayın imzalamak desteklenmez.

> [!IMPORTANT]
> v1.0.2 APK'ları herkese açık Android debug anahtarıyla imzalanmıştı. v1.0.3, eski debug anahtarından yeni release anahtarına **v3 key rotation (lineage)** ile imzalanır: Android 8+ cihazlarda veri kaybı olmadan yerinde güncelleme yapılır. Android 9+ yeni anahtarı pinler. Release imzası için `scripts/sign_release.ps1` kullanılır; geçiş tamamlandıktan sonra eski debug anahtarı yalnız Android 8.x uyumluluğu için taşınmalıdır.

```properties
storeFile=release.keystore
storePassword=...
keyAlias=...
keyPassword=...
```

---

## Lisans

Bu proje [GNU General Public License v3.0](LICENSE) kapsamında lisanslanmıştır.
