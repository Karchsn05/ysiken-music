# ==============================================================================
# Ysiken Music - Rust Native Core Automated Build Script
# Targets: aarch64-linux-android (Physical Devices / S23 Ultra) & x86_64-linux-android (Emulators)
# ==============================================================================

$ErrorActionPreference = "Stop"

$defaultNdk = "$env:LOCALAPPDATA\Android\Sdk\ndk\27.3.13750724"
if ($env:ANDROID_NDK_HOME -and (Test-Path $env:ANDROID_NDK_HOME)) {
    $ndkPath = $env:ANDROID_NDK_HOME
} else {
    $ndkPath = $defaultNdk
}
if (-not (Test-Path $ndkPath)) {
    Write-Error "Android NDK not found at $ndkPath"
}

$env:ANDROID_NDK_HOME = $ndkPath
$env:NDK_HOME = $ndkPath
$llvmBin = "$ndkPath\toolchains\llvm\prebuilt\windows-x86_64\bin"
$stripTool = "$llvmBin\llvm-strip.exe"

# Dynamically resolve NDK LLVM toolchain paths for cargo (portable; no hardcoded paths).
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_AR = "$llvmBin\llvm-ar.exe"
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = "$llvmBin\clang.exe"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_AR = "$llvmBin\llvm-ar.exe"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER = "$llvmBin\clang.exe"

# Remove stale per-crate target dir left over from pre-workspace builds.
$staleTarget = "$PSScriptRoot\rust-core\target"
if (Test-Path $staleTarget) {
    Write-Host "==> Removing stale rust-core\target..." -ForegroundColor Yellow
    Remove-Item -Path $staleTarget -Recurse -Force
}

Set-Location "$PSScriptRoot\rust-core"

# B1: workspace olan/olmayan checkout'larda doğru target dizinini çöz.
$metadataJson = cargo metadata --format-version 1 --no-deps
if ($LASTEXITCODE -ne 0) { throw "cargo metadata failed (exit $LASTEXITCODE)" }
$cargoTargetDir = ($metadataJson | ConvertFrom-Json).target_directory
if (-not $cargoTargetDir) { throw "cargo target_directory could not be resolved" }

$abiMap = @(
    @{ RustTarget = "aarch64-linux-android"; Abi = "arm64-v8a" },
    @{ RustTarget = "x86_64-linux-android"; Abi = "x86_64" }
)

foreach ($item in $abiMap) {
    $rustTarget = $item.RustTarget
    $abi = $item.Abi

    Write-Host "==> Building rust-core for $rustTarget (Release)..." -ForegroundColor Cyan
    # O8: geliştirici yolu/source path gömülmesin. RUSTFLAGS, .cargo config'teki
    # target rustflags'i EZER; bu yüzden Android target link argümanlarını da
    # burada açıkça veriyoruz.
    $remap = "--remap-path-prefix=$($env:USERPROFILE -replace '\\','/')=~ " +
        "--remap-path-prefix=$($PSScriptRoot -replace '\\','/')=."
    $androidFlags = "-C link-arg=--target=$rustTarget`26 " +
        "-C link-arg=-Wl,-z,max-page-size=16384"
    $env:RUSTFLAGS = "$remap $androidFlags"
    cargo build --release --target $rustTarget
    if ($LASTEXITCODE -ne 0) {
        throw "cargo build failed for $rustTarget (exit $LASTEXITCODE)"
    }

    $builtSo = Join-Path $cargoTargetDir "$rustTarget\release\libysiken_core.so"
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
