# ==============================================================================
# Ysiken Music — v1.0.2 (debug imzalı) → v1.0.3 geçiş imzası
#
# Android, imza anahtarı değişince normalde güncellemeyi reddeder. v1.0.2
# herkese açık Android debug anahtarıyla imzalı olduğu için v1.0.3'ü yalnız
# yeni anahtarla imzalamak veri kaybına yol açar. Bu script:
#   - eski debug anahtarı → yeni release anahtarı için v3 lineage üretir,
#   - APK'ları eski anahtar (v2, API 26-27) + yeni anahtar (v3, API 28+)
#     ve lineage ile imzalar,
#   - SHA256SUMS.txt üretir.
#
# GÜVENLİK NOTU: debug anahtarı herkese açıktır. Bu yalnız tek seferlik
# geçiş içindir; Android 9+ yeni anahtarı pinler. Sonraki sürümlerde eski
# anahtar yalnız Android 8.x uyumluluğu için tutulmalı, 9+ için kullanılmamalı.
# ==============================================================================

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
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

    if (-not (Test-Path $lineage)) {
        & $apksigner rotate `
            --out $lineage `
            --old-signer --ks $oldKs --ks-key-alias androiddebugkey --ks-pass pass:android `
            --new-signer --ks $newKs --ks-key-alias $props.keyAlias --ks-pass "file:$passFile"
        if ($LASTEXITCODE -ne 0) { throw "apksigner rotate failed ($LASTEXITCODE)" }
        Write-Host "Lineage üretildi: $lineage"
    }

    $map = @(
        @{ In = "app-arm64-v8a-release.apk"; Out = "ysiken-music-1.0.3-arm64-v8a.apk" },
        @{ In = "app-universal-release.apk"; Out = "ysiken-music-1.0.3-universal.apk" },
        @{ In = "app-x86_64-release.apk"; Out = "ysiken-music-1.0.3-x86_64.apk" }
    )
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

    $lines = foreach ($f in Get-ChildItem $outDir -Filter "ysiken-music-1.0.3-*.apk" | Sort-Object Name) {
        $h = (Get-FileHash $f.FullName -Algorithm SHA256).Hash.ToLower()
        "$h  $($f.Name)"
    }
    Set-Content -Path (Join-Path $outDir "SHA256SUMS.txt") -Value $lines -Encoding ASCII
    Write-Host "SHA256SUMS.txt yazıldı."
} finally {
    Remove-Item $passFile -Force -ErrorAction SilentlyContinue
}
