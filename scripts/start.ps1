param([ipaddress]$LanAddress, [ipaddress]$PhoneAddress, [switch]$Usb)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if ([bool]$LanAddress -ne [bool]$PhoneAddress -or ($LanAddress -and $Usb)) {
    throw 'Choose -Usb or provide both -LanAddress and -PhoneAddress'
}
. "$root/scripts/db.ps1"
if (!(Test-Path "$root/.local/cert.pem")) { & "$root/scripts/certificate.ps1" -LanAddress $LanAddress }
if ($LanAddress) {
    $env:AIHELPER_BIND = "${LanAddress}:8443"
    $env:AIHELPER_PHONE_IP = $PhoneAddress.ToString()
} else {
    $env:AIHELPER_BIND = '127.0.0.1:8443'
}
if ($Usb) {
    $env:ADB_LIBUSB = '1'
    adb reverse tcp:8443 tcp:8443
    if ($LASTEXITCODE) {throw 'Connect and authorize one Android device first'}
}
Push-Location "$root/server"
try {
    cargo run --locked --release -p app
    if ($LASTEXITCODE) {throw 'Server failed'}
} finally { Pop-Location }
