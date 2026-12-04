# Katkı Rehberi

## Geliştirme ortamı
- JDK 17, Android SDK 37 (build-tools 37.0.0), NDK 27.3.13750724.
- Rust stable + `aarch64-linux-android`, `x86_64-linux-android` hedefleri.
- Windows'ta `powershell -File build_rust_core.ps1`; diğer platformlarda eşdeğer NDK linker ortam değişkenlerini kullanın.

## Zorunlu kontroller
```bash
./gradlew testDebugUnitTest --rerun --offline
./gradlew assembleDebug --offline
cd rust-core && cargo test --locked
```
Tüm testler geçmeden PR açılmaz. Release derlemesi için `keystore.properties` zorunludur; debug anahtarıyla release imzalanamaz.

## Kod kuralları
- Katman sınırları: `domain` → `ui` importu yasak; `data` → `ui` importu yasak.
- Yeni ağ host'ları `NetworkHostPolicy` allowlist'ine eklenmeden kullanılmaz.
- Hassas veri (oda kodu, token, arama sorgusu) log'lanmaz.
- Yeni özellikler için birim testi ve mümkünse adversarial test zorunludur.

## Commit / PR
- Tek konu, açıklayıcı mesaj.
- PR açıklamasında test komutları ve sonuçları yer alır.
- Güvenlik açıkları için `SECURITY.md` izlenir.
