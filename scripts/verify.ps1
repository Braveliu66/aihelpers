param([switch]$Live)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = Split-Path $PSScriptRoot -Parent
if (!$env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME = "$root/.local/gradle-home" }
. "$root/scripts/db.ps1"
Push-Location "$root/server"
try {
    cargo fmt --all --check
    cargo clippy --locked --workspace --all-targets -- -D warnings
    cargo test --locked --workspace -- --include-ignored
    Set-Location "$root/apps/android"
    ./gradlew.bat testDebugUnitTest assembleDebug
    Set-Location $root
    if ($Live) { python tests/integration/contract.py --live }
    else { python tests/integration/contract.py }
} finally { Pop-Location }
