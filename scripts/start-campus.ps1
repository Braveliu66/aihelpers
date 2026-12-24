$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $root = New-Item -ItemType Directory -Force -Path .local/campus-v2
    $secret = Join-Path $root.FullName 'database-password'
    if (-not (Test-Path -LiteralPath $secret)) {
        $password = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        [IO.File]::WriteAllText($secret, $password)
    }
    docker compose -f infra/compose.yaml build browser
    docker compose -f infra/compose.yaml up -d --wait db
} finally {
    Pop-Location
}
