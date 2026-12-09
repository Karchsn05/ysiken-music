# ==============================================================================
# Ysiken Music - cihaz smoke testi (adb)
#
# Kullanım:
#   pwsh scripts/device_smoke_test.ps1
#   pwsh scripts/device_smoke_test.ps1 -Apk app\build\outputs\apk\release\app-arm64-v8a-release.apk -Events 200
#
# Yaptığı: bağlı cihazı doğrular, APK'yı veriyi koruyarak kurar, logcat'i temizler,
# uygulamayı başlatır, `monkey` ile rastgele UI olayları üretir, ardından
# logcat'te FATAL EXCEPTION / ANR / uygulama çökmesi arar. Çıkış kodu 0 = temiz.
#
# Not: `monkey` olayları rastgeledir; bu bir duman testidir, davranış testi değil.
# ==============================================================================

param(
    [string]$Apk = "app\build\outputs\apk\release\app-arm64-v8a-release.apk",
    [int]$Events = 200,
    [string]$Package = "com.ysiken.music"
)

$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
$apkPath = if ([System.IO.Path]::IsPathRooted($Apk)) { $Apk } else { Join-Path $root $Apk }

if (-not (Test-Path $apkPath)) { throw "APK bulunamadi: $apkPath" }

# adb/monkey gibi native komutlar stderr'e normal bilgi yazabilir; PowerShell 5.1
# bunu hata kaydi gibi gösterir. Hata karari her zaman $LASTEXITCODE ile verilir.
function Invoke-Adb([scriptblock]$block) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try { & $block 2>&1 | Out-Host } finally { $ErrorActionPreference = $prev }
}

$devices = (& adb devices | Select-Object -Skip 1 | Where-Object { $_ -match '\sdevice$' })
if (-not $devices) { throw "Bagli adb cihazi yok." }
Write-Host "Cihaz: $($devices -join ', ')"

Write-Host "1) Kurulum (veri korunarak): $apkPath"
Invoke-Adb { adb install -r $apkPath }
if ($LASTEXITCODE -ne 0) { throw "adb install basarisiz ($LASTEXITCODE)" }

Write-Host "2) Logcat temizligi + uygulama durdurma"
Invoke-Adb { adb logcat -c }
Invoke-Adb { adb shell am force-stop $Package }

Write-Host "3) $Events rastgele UI olayi"
Invoke-Adb { adb shell monkey -p $Package -c android.intent.category.LAUNCHER --throttle 250 -v $Events }

Start-Sleep -Seconds 3

Write-Host "4) Süreç ve logcat tarama"
$prevEap = $ErrorActionPreference
$ErrorActionPreference = "Continue" # adb stderr bilgi satirlari hata sayilmasin
$pidText = (& adb shell pidof $Package) -join ""
$log = (& adb logcat -d) -join "`n"
$ErrorActionPreference = $prevEap
$crashes = ($log -split "`n") | Where-Object {
    $_ -match "FATAL EXCEPTION" -or
    $_ -match "ANR in $([regex]::Escape($Package))" -or
    ($_ -match "Process: $([regex]::Escape($Package))" -and $_ -match "AndroidRuntime")
}

if ($pidText.Trim()) { Write-Host "Süreç canli: PID $($pidText.Trim())" } else { Write-Host "UYARI: süreç bulunamadi (uygulama kapanmis olabilir)" }

if ($crashes) {
    Write-Host "SONUC: FAIL - logcat'te cokme/ANR izleri:"
    $crashes | Select-Object -First 30 | ForEach-Object { Write-Host "  $_" }
    exit 1
}
if (-not $pidText.Trim()) {
    Write-Host "SONUC: FAIL - uygulama süreci yok"
    exit 1
}

Write-Host "SONUC: PASS - cokme/ANR yok, süreç canli"
exit 0
