# 本地路由压测，不读取开发库，不运行教务采集器。
param([switch]$Events, [switch]$Teams, [switch]$Campus, [switch]$Friendship, [ValidateSet(100, 1000, 10000)][int]$MatchN=1000,
    [ValidateRange(0,1800)][int]$RefreshSeconds=0, [switch]$Redis)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if ((@($Campus,$Friendship,$Events,$Teams) | Where-Object { $_ }).Count -gt 1) { throw 'Run one workload at a time.' }
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldPassword = $env:POSTGRES_PASSWORD
$oldMatchN = $env:YOUPU_MATCH_N
$name = 'youpu-load-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$started = $false
$oldRedis = $env:YOUPU_REDIS_URL
$oldSeconds = $env:YOUPU_LOAD_SECONDS
$redisStarted = $false
try {
    $env:YOUPU_REDIS_URL = $null
    $env:YOUPU_LOAD_SECONDS = $null
    if ($PSBoundParameters.ContainsKey('RefreshSeconds')) { $env:YOUPU_LOAD_SECONDS = "$RefreshSeconds" }
    if ($Redis) {
        docker run --rm -d --name "$name-cache" --memory=256m --cpus=0.5 -p 127.0.0.1::6379 redis:7-alpine redis-server --save '' --appendonly no --maxmemory 128mb --maxmemory-policy allkeys-lfu | Out-Null
        $redisStarted = $true
        $cachePort = (docker port "$name-cache" 6379/tcp).Split(':')[-1]
        $env:YOUPU_REDIS_URL = "redis://127.0.0.1:$cachePort/"
    }
    $env:POSTGRES_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    docker run --rm -d --name $name --memory=3g --cpus=4 -p 127.0.0.1::5432 -e POSTGRES_PASSWORD -e POSTGRES_DB=aihelper_load postgres:19-alpine | Out-Null
    $started = $true
    $port = (docker port $name 5432/tcp).Split(':')[-1]
    $env:DATABASE_URL = "postgres://postgres:$($env:POSTGRES_PASSWORD)@127.0.0.1:$port/aihelper_load"
    cargo test --locked --manifest-path server/Cargo.toml -p youpu-demo --no-run
    for ($retry=0; $retry -lt 30; $retry++) {
        $ready = docker exec $name sh -c 'pg_isready -h 127.0.0.1 -U postgres -d aihelper_load || true'
        if ($ready -match 'accepting connections') { break }
        Start-Sleep -Seconds 1
    }
    if ($ready -notmatch 'accepting connections') { throw 'aihelper_load unavailable' }
    $case = if ($Friendship) {
        $env:YOUPU_MATCH_N = $MatchN
        'friendship::load::weekly'
    } elseif ($Events) { 'load::events::calendar' } elseif ($Teams) { 'load::team_load' } elseif ($Campus) { 'load::campus_load' } else { 'load::academic_load' }
    cargo test --locked --manifest-path server/Cargo.toml -p youpu-demo $case -- --ignored --nocapture |
        Where-Object { $_ -notmatch '^GET /api/' }
    docker stats --no-stream --format 'Container memory at finish {{.MemUsage}}' $name
} finally {
    $env:YOUPU_REDIS_URL = $oldRedis
    $env:YOUPU_LOAD_SECONDS = $oldSeconds
    $env:DATABASE_URL = $oldDb
    $env:POSTGRES_PASSWORD = $oldPassword
    $env:YOUPU_MATCH_N = $oldMatchN
    if ($started) { docker stop $name | Out-Null }
    if ($redisStarted) {
        try { docker exec "$name-cache" redis-cli INFO stats | Select-String 'keyspace_hits|keyspace_misses|total_commands_processed' }
        finally { docker stop "$name-cache" | Out-Null }
    }
    Pop-Location
}
