param([string]$Destination = $env:MICA_JNI_DIR)
$ErrorActionPreference = 'Stop'
if (-not $Destination) { throw 'Set MICA_JNI_DIR or pass -Destination.' }
$crate = Join-Path (Split-Path -Parent $PSScriptRoot) 'third-party/kolibri'
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"
$env:CARGO_TARGET_X86_64_LINUX_ANDROID_RUSTFLAGS = "-C link-arg=-Wl,-z,max-page-size=16384"
$destinationPath = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($Destination)
Push-Location -LiteralPath $crate
try {
    & cargo ndk -t arm64-v8a -t x86_64 --platform 26 -o $destinationPath build --locked --release
    if ($LASTEXITCODE -ne 0) { throw "cargo-ndk failed ($LASTEXITCODE)" }
} finally {
    Pop-Location
}
