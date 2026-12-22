#requires -Version 7.4
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = Split-Path $PSScriptRoot -Parent
. "$root/scripts/db.ps1"
$dir = New-Item -Force -ItemType Directory "$root/.local/backups"
$file = Join-Path $dir.FullName "campus-$(Get-Date -Format yyyyMMdd-HHmmss-fff).dump"
$compose = @('compose','-f',"$root/infra/compose.yaml",'exec','-T','db')
docker @compose pg_dump -U aihelper -Fc --no-acl --no-owner aihelper_dev > $file
$check = 'aihelper_check_' + [guid]::NewGuid().ToString('N')
docker @compose createdb -U aihelper $check
try {
    docker compose -f "$root/infra/compose.yaml" cp $file "db:/tmp/$check.dump"
    docker @compose pg_restore -U aihelper --exit-on-error --no-owner --no-acl -d $check "/tmp/$check.dump"
    docker @compose psql -X -v ON_ERROR_STOP=1 -U aihelper -d $check -c 'SELECT (SELECT count(*) FROM _sqlx_migrations WHERE success) AS migrations, (SELECT count(*) FROM articles) AS items, (SELECT count(*) FROM withdrawals) AS withdrawn, (SELECT count(*) FROM feed_state) AS sources'
    Get-FileHash -LiteralPath $file | Format-List
} finally {
    docker @compose dropdb -U aihelper $check
    docker @compose rm -f "/tmp/$check.dump"
}
