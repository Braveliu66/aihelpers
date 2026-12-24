# Run in PowerShell 7. The APK gets only the public certificate and the LAN address.
param([string]$Address = (Get-NetIPAddress -InterfaceAlias WLAN -AddressFamily IPv4 -AddressState Preferred | Select-Object -First 1 -ExpandProperty IPAddress))
$ErrorActionPreference = 'Stop'
if ($Address -ne '127.0.0.1' -and ($Address -notmatch '^(10\.|192\.168\.|172\.(1[6-9]|2[0-9]|3[01])\.)' -or
    -not (Get-NetIPAddress -IPAddress $Address -AddressFamily IPv4 -ErrorAction SilentlyContinue))) {
    throw 'Specify a private IPv4 address of this computer using -Address.'
}
$dir = Join-Path $PSScriptRoot $(if ($Address -eq '127.0.0.1') { '../.local/demo-usb' } else { '../.local/demo' })
$public = Join-Path $dir 'public'
New-Item -ItemType Directory -Force -Path $public | Out-Null
$key = [System.Security.Cryptography.RSA]::Create(2048)
try {
    $req = [System.Security.Cryptography.X509Certificates.CertificateRequest]::new(
        'CN=Youpu LAN demo', $key, 'SHA256', [System.Security.Cryptography.RSASignaturePadding]::Pkcs1)
    $san = [System.Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
    $san.AddIpAddress([ipaddress]$Address)
    $req.CertificateExtensions.Add($san.Build())
    $now = [DateTimeOffset]::UtcNow
    $cert = $req.CreateSelfSigned($now.AddMinutes(-5), $now.AddDays(7))
    [IO.File]::WriteAllText("$dir/key.pem", $key.ExportPkcs8PrivateKeyPem())
    [IO.File]::WriteAllText("$public/server.pem", $cert.ExportCertificatePem())
    [IO.File]::WriteAllText("$public/host.txt", $Address)
    Write-Output "Prepared https://${Address}:18765. Rebuild the debug APK and restart youpu-demo."
} finally {
    $key.Dispose()
    if ($cert) { $cert.Dispose() }
}
