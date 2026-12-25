param([switch]$Chrome161Once, [switch]$Market, [string]$ProbeRoot, [switch]$FirstSync)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldChrome = $env:YOUPU_CHROME_TESTING_ONCE
$oldUsb = $env:YOUPU_USB
$oldProbe = $env:YOUPU_SCHOOL_PROBE
$oldRelays = $env:YOUPU_MARKET_RELAYS
$oldMarketKey = $env:YOUPU_MARKET_KEY
try {
    $manifest = (Resolve-Path server/Cargo.toml).Path
    if ($FirstSync -and !$ProbeRoot) { throw 'FirstSync requires an isolated USB probe' }
    if ($ProbeRoot) {
        if (!$Chrome161Once -or $Market) { throw 'Probe requires -Chrome161Once without -Market' }
        $common = git rev-parse --path-format=absolute --git-common-dir
        if ((git -C $ProbeRoot rev-parse --path-format=absolute --git-common-dir) -ne $common) {
            throw 'Probe data must belong to this repository'
        }
        Set-Location -LiteralPath $ProbeRoot
        $env:YOUPU_SCHOOL_PROBE = '1'
    }
    if ($Market -and !$oldRelays) {
        . "$PSScriptRoot/start-market-relay.ps1"
    }
    if ($Chrome161Once) {
        $chrome = Get-Item (Join-Path $env:LOCALAPPDATA 'ms-playwright/chromium-1260/chrome-win64/chrome.exe')
        if ($chrome.VersionInfo.ProductName -ne 'Google Chrome for Testing' -or $chrome.VersionInfo.ProductVersion -notlike '161.*') {
            throw 'Expected Chrome for Testing 161.'
        }
        $env:YOUPU_CHROME_TESTING_ONCE = $chrome.FullName
        $env:YOUPU_USB = '1'
    }
    if (!$ProbeRoot) { docker compose -f infra/compose.yaml up -d --wait db }
    $port = (docker compose -f infra/compose.yaml port db 5432).Split(':')[-1]
    $password = [IO.File]::ReadAllText((Resolve-Path .local/campus-v2/database-password).Path).Trim()
    $database = if ($FirstSync) { 'youpu_campus_first_sync' } else { 'youpu_campus' }
    $env:DATABASE_URL = "postgres://postgres:${password}@127.0.0.1:$port/$database"
    cargo run --locked --manifest-path $manifest -p youpu-demo
} finally {
    $env:YOUPU_MARKET_RELAYS = $oldRelays
    $env:YOUPU_MARKET_KEY = $oldMarketKey
    $env:YOUPU_USB = $oldUsb
    $env:YOUPU_SCHOOL_PROBE = $oldProbe
    $env:YOUPU_CHROME_TESTING_ONCE = $oldChrome
    $env:DATABASE_URL = $oldDb
    Pop-Location
}
