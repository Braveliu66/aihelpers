param([switch]$Chrome161Once)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldChrome = $env:YOUPU_CHROME_TESTING_ONCE
$oldUsb = $env:YOUPU_USB
try {
    if ($Chrome161Once) {
        $chrome = Get-Item (Join-Path $env:LOCALAPPDATA 'ms-playwright/chromium-1260/chrome-win64/chrome.exe')
        if ($chrome.VersionInfo.ProductName -ne 'Google Chrome for Testing' -or $chrome.VersionInfo.ProductVersion -notlike '161.*') {
            throw 'Expected Chrome for Testing 161.'
        }
        $env:YOUPU_CHROME_TESTING_ONCE = $chrome.FullName
        $env:YOUPU_USB = '1'
    }
    docker compose -f infra/compose.yaml up -d --wait db
    $port = (docker compose -f infra/compose.yaml port db 5432).Split(':')[-1]
    $password = [IO.File]::ReadAllText((Resolve-Path .local/campus-v2/database-password).Path).Trim()
    $env:DATABASE_URL = "postgres://postgres:${password}@127.0.0.1:$port/youpu_campus"
    cargo run --locked --manifest-path server/Cargo.toml -p youpu-demo
} finally {
    $env:YOUPU_USB = $oldUsb
    $env:YOUPU_CHROME_TESTING_ONCE = $oldChrome
    $env:DATABASE_URL = $oldDb
    Pop-Location
}
