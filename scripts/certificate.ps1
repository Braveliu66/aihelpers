param([ipaddress]$LanAddress)
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$debug = "$root/apps/android/app/src/debug/res"
New-Item -ItemType Directory -Path "$root/.local","$debug/raw","$debug/xml" -Force | Out-Null
$key = [Security.Cryptography.RSA]::Create(3072)
$request = [Security.Cryptography.X509Certificates.CertificateRequest]::new(
    'CN=AIHelper Local', $key, [Security.Cryptography.HashAlgorithmName]::SHA256,
    [Security.Cryptography.RSASignaturePadding]::Pkcs1)
$san = [Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
$san.AddDnsName('localhost')
$san.AddIPAddress([ipaddress]'127.0.0.1')
if ($LanAddress) { $san.AddIPAddress($LanAddress) }
$request.CertificateExtensions.Add($san.Build())
$cert = $request.CreateSelfSigned([DateTimeOffset]::Now.AddMinutes(-5), [DateTimeOffset]::Now.AddDays(90))
$cert.ExportCertificatePem() | Set-Content -LiteralPath "$root/.local/cert.pem" -Encoding ascii
$key.ExportPkcs8PrivateKeyPem() | Set-Content -LiteralPath "$root/.local/server.key" -Encoding ascii
$cert.ExportCertificatePem() | Set-Content -LiteralPath "$debug/raw/aihelper_local.pem" -Encoding ascii
@'
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors><certificates src="@raw/aihelper_local"/></trust-anchors>
    </base-config>
</network-security-config>
'@ | Set-Content -LiteralPath "$debug/xml/network_security_config.xml" -Encoding ascii
$key.Dispose()
$cert.Dispose()
