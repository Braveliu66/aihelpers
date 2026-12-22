param([switch]$Build, [switch]$Usb)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
. "$root/scripts/db.ps1"
if (!(Test-Path "$root/.local/cert.pem")) { & "$root/scripts/certificate.ps1" }
if (!(Test-Path "$root/.local/sources.toml")) {
    Copy-Item -LiteralPath "$root/server/sources.toml" -Destination "$root/.local/sources.toml"
}
$compose = @('compose', '-f', "$root/infra/compose.yaml", 'up', '-d', '--wait')
if ($Build) { $compose += '--build' }
docker @compose
if ($LASTEXITCODE) { throw 'Server startup failed' }
if ($Usb) {
    $env:ADB_LIBUSB = '1'
    adb reverse tcp:8443 tcp:8443
    if ($LASTEXITCODE) { Write-Warning 'Phone not connected. Server still running.' }
}
Write-Output 'AIHelper Monitor http://127.0.0.1:8080/'
