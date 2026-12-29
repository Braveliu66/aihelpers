# Task Scheduler runs this file in the signed-in user's Windows PowerShell.
$ErrorActionPreference = 'Stop'
$oldDb = $env:DATABASE_URL
Push-Location (Join-Path $PSScriptRoot '..')
try {
    # The daily Linux stack owns the schedule, including recovery after downtime.
    if (Test-Path -LiteralPath '.local/compose-root') { return }
    $daily = docker ps --all --quiet --filter 'label=com.docker.compose.project=youpu-daily' --filter 'label=com.docker.compose.service=appa'
    if ($LASTEXITCODE -ne 0) { throw 'Cannot verify the daily scheduler.' }
    if ($daily) { return }
    $collector = (Resolve-Path '.local/campus-v2/campus.exe').Path
    $password = [IO.File]::ReadAllText((Resolve-Path '.local/campus-v2/database-password').Path).Trim()
    docker compose -f infra/compose.yaml start --wait --wait-timeout 60 db
    if ($LASTEXITCODE -ne 0) { throw 'Cannot start the existing campus database.' }
    $port = docker compose -f infra/compose.yaml port db 5432
    if ($LASTEXITCODE -ne 0 -or $port -notmatch '^127\.0\.0\.1:(\d+)$') {
        throw 'Local campus database is unavailable.'
    }
    $env:DATABASE_URL = 'postgres://postgres:' + $password + '@127.0.0.1:' + $Matches[1] + '/youpu_campus'
    $failed = @()
    foreach ($channel in 'disclosure','startup','internship','job','fair','lecture','abroad','notice') {
        & $collector $channel
        if ($LASTEXITCODE -ne 0) { $failed += $channel }
    }
    if ($failed.Count) { throw ('Check campus.feed_source for ' + ($failed -join ', ')) }
} finally {
    $env:DATABASE_URL = $oldDb
    Pop-Location
}
