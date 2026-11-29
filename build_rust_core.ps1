# ==============================================================================
# Ysiken Music - Rust Native Core Automated Build Script
# Targets: aarch64-linux-android (Physical Devices / S23 Ultra) & x86_64-linux-android (Emulators)
# ==============================================================================

$ErrorActionPreference = "Stop"

$ndkPath = "$env:LOCALAPPDATA\Android\Sdk\ndk\27.3.13750724"
if (-not (Test-Path $ndkPath)) {
    Write-Error "Android NDK not found at $ndkPath"
}

$env:ANDROID_NDK_HOME = $ndkPath
$env:NDK_HOME = $ndkPath
$stripTool = "$ndkPath\toolchains\llvm\prebuilt\windows-x86_64\bin\llvm-strip.exe"

Set-Location "$PSScriptRoot\rust-core"

$abiMap = @(
    @{ RustTarget = "aarch64-linux-android"; Abi = "arm64-v8a" },
    @{ RustTarget = "x86_64-linux-android"; Abi = "x86_64" }
)

foreach ($item in $abiMap) {
    $rustTarget = $item.RustTarget
    $abi = $item.Abi

    Write-Host "==> Building rust-core for $rustTarget (Release)..." -ForegroundColor Cyan
    cargo build --release --target $rustTarget

    $builtSo = "$PSScriptRoot\rust-core\target\$rustTarget\release\libysiken_core.so"
    $targetDir = "$PSScriptRoot\app\src\main\jniLibs\$abi"
    $targetSo = "$targetDir\libysiken_core.so"

    if (-not (Test-Path $targetDir)) {
        New-Item -ItemType Directory -Path $targetDir -Force | Out-Null
    }

    if (Test-Path $stripTool) {
        Write-Host "==> Stripping binary with NDK llvm-strip ($abi)..." -ForegroundColor Cyan
        & $stripTool --strip-all $builtSo
    }

    Write-Host "==> Copying libysiken_core.so to app jniLibs/$abi..." -ForegroundColor Cyan
    Copy-Item -Path $builtSo -Destination $targetSo -Force

    $hash = (Get-FileHash $targetSo).Hash
    $size = (Get-Item $targetSo).Length
    Write-Host "==> SUCCESS! Built $abi libysiken_core.so ($([math]::Round($size / 1024, 2)) KB) [SHA256: $hash]" -ForegroundColor Green
}

Set-Location "$PSScriptRoot"

