# Standalone Windows scheduled task. Never starts a school collector.
$ErrorActionPreference = 'Stop'
$oldDb = $env:DATABASE_URL
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $collector = (Resolve-Path '.local/campus-v2/ai_daily.exe').Path
    docker compose -f infra/compose.yaml start --wait --wait-timeout 60 db
    if ($LASTEXITCODE -ne 0) { throw 'Daily database not ready.' }
    $port = docker compose -f infra/compose.yaml port db 5432
    if ($LASTEXITCODE -ne 0 -or $port -notmatch '^127\.0\.0\.1:(\d+)$') {
        throw 'Cannot find local database port.'
    }
    $password = [IO.File]::ReadAllText((Resolve-Path '.local/campus-v2/database-password').Path).Trim()
    $env:DATABASE_URL = 'postgres://postgres:' + $password + '@127.0.0.1:' + $Matches[1] + '/youpu_campus'
    & $collector
    if ($LASTEXITCODE -ne 0) { throw 'Check ai_daily_source. Task Scheduler will retry.' }
} finally {
    $env:DATABASE_URL = $oldDb
    Pop-Location
}
