# Güvenlik Politikası

## Bildirim
Güvenlik açıklarını herkese açık issue olarak açmayın. E-posta: `hasank2005karaca@gmail.com`.
Bildirimde etkilenen sürüm, yeniden üretim adımları ve mümkünse kanıt (log/ekran görüntüsü) bulunmalıdır.
Yanıt hedefi: 72 saat içinde ilk değerlendirme.

## Desteklenen sürümler
Yalnız en son yayınlanan `1.0.x` sürümü güvenlik düzeltmeleri alır.

## Imza ve anahtarlar
- Release APK'ları yalnız projeye ait release anahtarıyla imzalanır; debug anahtarıyla yayın imzalamak build tarafından reddedilir.
- `keystore.properties` ve anahtar dosyaları repoya **girmez**.
- Yayınlanan her APK'nın sertifika SHA-256 parmak izi sürüm notlarında yayımlanır.

## Kapsam
- Android uygulaması (`app/`) ve Rust çekirdeği (`rust-core/`).
- Üçüncü taraf hizmetlerin (YouTube, Shazam, VK, Archive.org, GitHub) kendi altyapıları kapsam dışıdır; yine de uygulama tarafındaki veri sızması bildirime dahildir.
