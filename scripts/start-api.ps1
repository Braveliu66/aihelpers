$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
try {
    docker compose -f infra/compose.yaml up -d --wait db
    $port = (docker compose -f infra/compose.yaml port db 5432).Split(':')[-1]
    $password = [IO.File]::ReadAllText((Resolve-Path .local/campus-v2/database-password).Path).Trim()
    $env:DATABASE_URL = "postgres://postgres:${password}@127.0.0.1:$port/youpu_campus"
    cargo run --locked --manifest-path server/Cargo.toml -p youpu-demo
} finally {
    $env:DATABASE_URL = $oldDb
    Pop-Location
}
