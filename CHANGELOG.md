# Changelog

## v1.0.3 — 2026-12-04

### Güvenlik
- **Jam devre dışı:** v1 protokolü (public broker, oda kodu = token, şifresiz retained kitaplık) güvenlik nedeniyle kapatıldı; v2 (HKDF + AEAD + Ed25519) v1.1.0'a bırakıldı.
- **Release imzası fail-closed:** `keystore.properties` yoksa release/bundle derlemesi hata verir; debug anahtarıyla yayın imzalanamaz.
  - **Geçiş:** v1.0.2 herkese açık debug anahtarıyla imzalıydı. v1.0.3, `scripts/sign_release.ps1` ile eski debug anahtarı → yeni release anahtarı **v3 lineage** kullanılarak imzalanır. Böylece Android 8+ cihazlarda veri kaybı olmadan yerinde güncelleme yapılır. Android 9+ yeni anahtarı pinler; eski anahtar yalnız Android 8.x v2 uyumluluğu için taşınır.
- **Uzak yapılandırma host allowlist:** InnerTube `baseUrl` yalnız YouTube/Google host'larına işaret edebilir; oturum çerezleri allowlist dışına gönderilmez (yönlendirmeler dahil).
- **Shazam:** konum verisi gönderimi kaldırıldı; yalnız parmak izi, örnek süresi ve saat dilimi iletilir.
- **Updater:** APK uygulamaya özel dizine iner; SHA-256 ve imza sertifikası doğrulanmadan kurulum açılmaz.
- **VK:** JavaScript köprüsü kaldırıldı; token yalnız doğrulanmış `oauth.vk.com`/`oauth.vk.ru` `blank.html` yönlendirmesinden alınır.
- **WebView** verileri yedek/cihaz aktarımı dışında; medya oturumu özel komutları yalnız kendi pakete açık; hassas loglar R8 ile sökülür.

### Kalite
- `.cargo/config.toml` izlenir; testler `c:/ysiken` sabit yolundan kurtarıldı.
- HiFi tipleri domain katmanına taşındı (domain/data → ui importu kaldırıldı).
- Rust'ta kullanılmayan `nativeStore*` export'ları kaldırıldı; SIMD backend raporu dürüstleştirildi.
- Android CI workflow'u eklendi (Kotlin testleri + Rust testleri + debug build).
- README/THIRD_PARTY_NOTICES sürümleri ve gizlilik bölümü güncellendi; Inter OFL atfı eklendi.
