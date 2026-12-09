# ==============================================================================
# Ysiken Music — release imzalama (sürümden bağımsız)
#
# Kullanım:
#   pwsh scripts/sign_release.ps1 -Version 1.0.4
#   (parametre verilmezse app/build.gradle.kts içindeki versionName okunur)
#
# Bağlam: v1.0.2 herkese açık Android debug anahtarıyla imzalıydı. v1.0.3'ten
# itibaren yeni release anahtarı kullanılır; eski cihazlar (API 26-27) eski
# anahtarı (v2), API 28+ yeni anahtarı (v3) ve v3 lineage zincirini doğrular.
# Bu script:
#   - lineage.bin yoksa üretir, varsa kullanır (apksigner geçersizse zaten hata verir),
#   - APK'ları eski debug anahtarı (v2) + yeni release anahtarı (v3) ile imzalar,
#   - dist/release altında sürüm adlı APK'ları ve SHA256SUMS.txt üretir.
#
# CI EŞDEĞERİ (secret tabanlı; değerler ASLA repoya/commit'e yazılmaz):
#   - GitHub Actions secret'ları: RELEASE_KEYSTORE_BASE64, RELEASE_STORE_PASSWORD,
#     RELEASE_KEY_ALIAS, ve Android 8.x için DEBUG_KEYSTORE_BASE64 (opsiyonel).
#   - Job adımları: base64 secret'ı geçici dosyaya çöz → keystore.properties üret
#     (storeFile/storePassword/keyAlias) → aynı script'i `-Version $TAG` ile çağır →
#     dist/release çıktısını release asset'i olarak yükle.
#   - Parola yalnız geçici dosyada tutulur ve script sonunda silinir.
#
# GÜVENLİK NOTU: debug anahtarı herkese açıktır; yalnız Android 8.x uyumluluğu
# için tutulur, Android 9+ yeni anahtarı pinler.
# ==============================================================================

param(
    [string]$Version = ""
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

# Sürüm çözümleme: parametre > app/build.gradle.kts versionName
if ([string]::IsNullOrWhiteSpace($Version)) {
    $gradleFile = Join-Path $root "app\build.gradle.kts"
    if (-not (Test-Path $gradleFile)) { throw "build.gradle.kts bulunamadı: $gradleFile" }
    $m = [regex]::Match((Get-Content $gradleFile -Raw), 'versionName\s*=\s*"([^"]+)"')
    if (-not $m.Success) { throw "versionName app/build.gradle.kts içinde bulunamadı." }
    $Version = $m.Groups[1].Value
}
if ($Version -notmatch '^\d+\.\d+\.\d+$') {
    throw "Geçersiz sürüm '$Version' (beklenen biçim: x.y.z)."
}
Write-Host "Sürüm: $Version"

$bt = Join-Path $env:LOCALAPPDATA "Android\Sdk\build-tools\37.0.0"
$apksigner = Join-Path $bt "apksigner.bat"
if (-not (Test-Path $apksigner)) { throw "apksigner bulunamadı: $apksigner" }

$propsFile = Join-Path $root "keystore.properties"
if (-not (Test-Path $propsFile)) { throw "keystore.properties yok; release anahtarı gerekli." }
$props = Get-Content $propsFile | ConvertFrom-StringData
$newKs = $props.storeFile -replace '/', '\'
if (-not [System.IO.Path]::IsPathRooted($newKs)) { $newKs = Join-Path $root $newKs }
if (-not (Test-Path $newKs)) { throw "Release keystore bulunamadı: $newKs" }

$oldKs = Join-Path $env:USERPROFILE ".android\debug.keystore"
if (-not (Test-Path $oldKs)) { throw "Geçiş için eski debug keystore gerekli: $oldKs" }

$signingDir = Join-Path $root "dist\signing"
$outDir = Join-Path $root "dist\release"
$lineage = Join-Path $signingDir "lineage.bin"
New-Item -ItemType Directory -Force -Path $signingDir, $outDir | Out-Null

$passFile = Join-Path $env:TEMP ("ysiken_sign_" + [guid]::NewGuid().ToString("N") + ".txt")
try {
    Set-Content -Path $passFile -Value $props.storePassword -NoNewline -Encoding ASCII

    if (Test-Path $lineage) {
        if ((Get-Item $lineage).Length -le 0) { throw "lineage.bin boş/bozuk: $lineage (silip yeniden üretin)" }
        Write-Host "Mevcut lineage kullanılacak: $lineage"
    } else {
        & $apksigner rotate `
            --out $lineage `
            --old-signer --ks $oldKs --ks-key-alias androiddebugkey --ks-pass pass:android `
            --new-signer --ks $newKs --ks-key-alias $props.keyAlias --ks-pass "file:$passFile"
        if ($LASTEXITCODE -ne 0) { throw "apksigner rotate failed ($LASTEXITCODE)" }
        Write-Host "Lineage üretildi: $lineage"
    }

    $map = @(
        @{ In = "app-arm64-v8a-release.apk"; Out = "ysiken-music-$Version-arm64-v8a.apk" },
        @{ In = "app-universal-release.apk"; Out = "ysiken-music-$Version-universal.apk" },
        @{ In = "app-x86_64-release.apk"; Out = "ysiken-music-$Version-x86_64.apk" }
    )
    # Aynı sürümün eski çıktıları kalmasın (SHA256SUMS yanlış dosyayı toplamasın).
    Get-ChildItem $outDir -Filter "ysiken-music-$Version-*.apk" -ErrorAction SilentlyContinue | Remove-Item -Force
    foreach ($item in $map) {
        $inApk = Join-Path $root "app\build\outputs\apk\release\$($item.In)"
        $outApk = Join-Path $outDir $item.Out
        if (-not (Test-Path $inApk)) { throw "APK bulunamadı: $inApk" }
        & $apksigner sign `
            --ks $oldKs --ks-key-alias androiddebugkey --ks-pass pass:android `
            --next-signer --ks $newKs --ks-key-alias $props.keyAlias --ks-pass "file:$passFile" `
            --lineage $lineage --rotation-min-sdk-version 28 `
            --out $outApk $inApk
        if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed: $($item.Out) ($LASTEXITCODE)" }
        Write-Host "İmzalandı: $($item.Out)"
    }

    $lines = foreach ($f in Get-ChildItem $outDir -Filter "ysiken-music-$Version-*.apk" | Sort-Object Name) {
        $h = (Get-FileHash $f.FullName -Algorithm SHA256).Hash.ToLower()
        "$h  $($f.Name)"
    }
    Set-Content -Path (Join-Path $outDir "SHA256SUMS.txt") -Value $lines -Encoding ASCII
    Write-Host "SHA256SUMS.txt yazıldı."
} finally {
    Remove-Item $passFile -Force -ErrorAction SilentlyContinue
}
