param([string]$K6 = 'k6')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
. "$root/scripts/db.ps1"
$env:AIHELPER_BIND = '127.0.0.1:9443'
Push-Location "$root/server"
try {
    cargo build --locked --release
    if ($LASTEXITCODE) { throw 'Build failed' }
    if (Get-NetTCPConnection -LocalPort 9443 -State Listen -ErrorAction SilentlyContinue) { throw 'Port 9443 is occupied' }
    # Initialize the same migrations in a separate database with no upstream workers.
    foreach ($phase in 'migrate','measure') {
        $service = Start-Process -FilePath "$root/server/target/release/app.exe" -ArgumentList '--load-test' -WorkingDirectory "$root/server" -WindowStyle Hidden -PassThru
        try {
            Start-Sleep -Seconds 2
            if ($service.HasExited) {throw 'Load server failed to start'}
            if ($phase -eq 'migrate') {
                Get-Content "$root/tests/performance/seed.sql" -Raw | docker compose -f "$root/infra/compose.yaml" exec -T db psql -U aihelper -d aihelper_load -v ON_ERROR_STOP=1
                if ($LASTEXITCODE) {throw 'Seed failed'}
            } else {
                $failed = $false
                foreach ($rate in 1000,2000) {
                    & $K6 run --quiet --no-usage-report --summary-export "$root/.local/load-$rate.json" -e "RATE=$rate" "$root/tests/performance/feed.js"
                    if ($LASTEXITCODE) { $failed = $true }
                    $service.Refresh()
                    $service | Select-Object CPU,PeakWorkingSet64
                }
                if ($failed) { throw 'One or more load thresholds failed' }
            }
        } finally {
            if (!$service.HasExited) { $service.Kill(); $service.WaitForExit() }
        }
    }
} finally {
    Pop-Location
}
