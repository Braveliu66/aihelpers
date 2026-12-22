$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$secret = Join-Path $root '.local/postgres'
if (!(Test-Path -LiteralPath $secret)) {
    New-Item -ItemType Directory -Path "$root/.local" -Force | Out-Null
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)) | Set-Content -LiteralPath $secret -NoNewline
}
$adminToken = Join-Path $root '.local/admin.token'
if (!(Test-Path -LiteralPath $adminToken)) {
    [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)) | Set-Content -LiteralPath $adminToken -NoNewline
}
$env:POSTGRES_PASSWORD = Get-Content -Raw -LiteralPath $secret
docker compose -f "$root/infra/compose.yaml" up -d --wait db
if ($LASTEXITCODE) { throw 'Cannot start PostgreSQL' }
$base = "postgres://aihelper:$($env:POSTGRES_PASSWORD)@127.0.0.1:55432"
$env:DATABASE_URL = "$base/aihelper_dev"
$env:TEST_DATABASE_URL = "$base/aihelper_test"
$env:LOAD_DATABASE_URL = "$base/aihelper_load"
