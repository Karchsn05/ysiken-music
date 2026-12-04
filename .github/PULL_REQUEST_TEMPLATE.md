## Değişiklik
<!-- Kısa açıklama -->

## Testler
- [ ] `./gradlew testDebugUnitTest --rerun --offline`
- [ ] `./gradlew assembleDebug --offline`
- [ ] `cd rust-core && cargo test --locked`

## Kontrol
- [ ] Katman sınırları korundu (domain/data → ui importu yok)
- [ ] Yeni ağ host'u `NetworkHostPolicy` allowlist'inde
- [ ] Hassas veri log'lanmıyor
- [ ] Release imzası/debug anahtarı değişmedi
