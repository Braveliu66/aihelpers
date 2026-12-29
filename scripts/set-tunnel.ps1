$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$state = Join-Path $root '.local\daily'
$dest = Join-Path $state 'tunnel'
if (!(Test-Path -LiteralPath "$state\origin\ca.pem")) { throw 'Compose state missing.' }
$secret = Read-Host 'Paste Cloudflare Tunnel token or Docker command' -AsSecureString
try {
    $token = [System.Net.NetworkCredential]::new('', $secret).Password.Trim()
    if ($token -match '(?:^|\s)--token(?:=|\s+)["'']?([A-Za-z0-9+/]+=*)(?=["''\s]|$)') {
        $token = $Matches[1]
    }
    $token = $token.Trim([char[]]@(34,39,65279,8203)) -replace '\s',''
    try {
        $data = [Text.Encoding]::UTF8.GetString([Convert]::FromBase64String($token)) | ConvertFrom-Json
        if (!$data.a -or !$data.s -or !$data.t -or !([guid]$data.t)) { throw 'invalid' }
    } catch { throw 'Expected the complete Tunnel token. Do not paste a Tunnel ID or API key.' }
    [IO.File]::WriteAllText($dest, $token, [Text.UTF8Encoding]::new($false))
} finally {
    $secret.Dispose()
    Remove-Variable token, data, Matches -ErrorAction SilentlyContinue
}
docker compose -p youpu-daily -f "$root\infra\linux\https.yaml" up -d --no-deps --no-build --pull never --force-recreate cloudflared
if ($LASTEXITCODE -ne 0) { throw 'Could not start connector.' }
$ErrorActionPreference = 'Continue'
for ($i=0;$i -lt 10;$i++) {
    Start-Sleep -Seconds 3
    $logs = docker logs --tail 100 youpu-daily-cloudflared-1 2>&1 | ForEach-Object { "$_" }
    if ($logs -match 'Unauthorized|invalid tunnel secret') { throw 'Cloudflare rejected this token. Copy the current token of an active tunnel.' }
    $edges = @{}
    foreach ($line in $logs) {
        if ($line -match 'Registered tunnel connection.*connIndex=(\d+).*location=([a-z0-9]+)') { $edges[$Matches[1]] = $Matches[2] }
    }
    if ($edges.Count -eq 4) { break }
}
Write-Host "Registered $($edges.Count) / 4" ($edges.Values -join ' ')
if (!($logs -match 'https://appa:18772')) { Write-Host 'Check the published application route: HTTPS appa:18772' }
