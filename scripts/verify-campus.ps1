$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldPassword = $env:YOUPU_TEST_PASSWORD
$project = 'youpu-test-' + [guid]::NewGuid().ToString('N').Substring(0, 10)
$compose = @('compose', '-p', $project, '-f', 'infra/compose.yaml')
try {
    $env:YOUPU_TEST_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    docker @compose up --wait db-test
    $port = (docker @compose port db-test 5432).Split(':')[-1]
    $env:DATABASE_URL = "postgres://postgres:$($env:YOUPU_TEST_PASSWORD)@127.0.0.1:$port/aihelper_test"
    cargo test --locked --manifest-path server/Cargo.toml -- --include-ignored
    cargo clippy --locked --manifest-path server/Cargo.toml --all-targets -- -D warnings
    python -X utf8 -m unittest discover -s server/tools
} finally {
    $env:DATABASE_URL = $oldDb
    $env:YOUPU_TEST_PASSWORD = $oldPassword
    docker @compose --profile test down
    Pop-Location
}
