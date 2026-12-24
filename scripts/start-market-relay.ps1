#Requires -Version 7.3
# 在当前 PowerShell 中运行，供随后启动的手机服务使用。中转库不加入主库备份。
& {
    $ErrorActionPreference = 'Stop'
    $PSNativeCommandUseErrorActionPreference = $true
    $root = Split-Path -Parent $PSScriptRoot
    $dir = Join-Path $root '.local/market-relay'
    $project = 'youpu-market-relay'
    $compose = @('compose', '-p', $project, '-f', (Join-Path $root 'infra/market-relay.yaml'))
    $existing = docker volume ls --filter "label=com.docker.compose.project=$project" --quiet

    foreach ($path in (Join-Path $root '.local'), $dir) {
        if (!(Test-Path -LiteralPath $path)) {
            New-Item -ItemType Directory -Path $path | Out-Null
        }
        if ((Get-Item -Force -LiteralPath $path).Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw '中转密钥目录不能是链接。'
        }
    }
    $acl = [Security.AccessControl.DirectorySecurity]::new()
    $acl.SetAccessRuleProtection($true, $false)
    foreach ($sid in [Security.Principal.WindowsIdentity]::GetCurrent().User, [Security.Principal.SecurityIdentifier]::new('S-1-5-18')) {
        $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new(
            $sid, 'FullControl', 'ContainerInherit,ObjectInherit', 'None', 'Allow'))
    }
    [IO.FileSystemAclExtensions]::SetAccessControl([IO.DirectoryInfo]::new($dir), $acl)
    foreach ($name in 'admin-password','app-password','payload-key') {
        $file = Join-Path $dir $name
        if (!(Test-Path -LiteralPath $file)) {
            if ($existing) { throw '已有中转卷缺少配套密钥，请先恢复原文件。' }
            $value = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
            $stream = [IO.File]::Open($file, [IO.FileMode]::CreateNew)
            try { $stream.Write([Text.Encoding]::ASCII.GetBytes($value)) } finally { $stream.Dispose() }
        }
        if (((Get-Item -Force -LiteralPath $file).Attributes -band [IO.FileAttributes]::ReparsePoint) -or
            [IO.File]::ReadAllText($file) -cnotmatch '\A[A-F0-9]{64}\z') {
            throw '中转密钥文件无效，请恢复原文件。'
        }
    }

    docker @compose up -d --wait db
    # 容器内建低权限账号。应用不接触超级用户口令，容器不接触消息加密密钥。
    @'
DO $setup$
BEGIN
    IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname='market_app') THEN
        EXECUTE format('CREATE ROLE market_app LOGIN PASSWORD %L',pg_read_file('/run/secrets/market_password'));
    END IF;
END $setup$;
GRANT CREATE ON SCHEMA public TO market_app;
'@ | docker @compose exec -T db psql -Xq -v ON_ERROR_STOP=1 -U postgres -d market_hitwh
    docker @compose exec -T db sh -ec 'PGPASSWORD=$(cat /run/secrets/market_password) psql -X -h 127.0.0.1 -U market_app -d market_hitwh -c "SELECT 1" >/dev/null'
    $endpoint = docker @compose port db 5432
    if ($endpoint -notmatch '^127\.0\.0\.1:(\d+)$') { throw '中转库必须仅监听回环端口。' }
    $password = [IO.File]::ReadAllText((Join-Path $dir 'app-password'))
    $env:YOUPU_MARKET_RELAYS = @{ hitwh = "postgres://market_app:${password}@$endpoint/market_hitwh" } | ConvertTo-Json -Compress
    $env:YOUPU_MARKET_KEY = [IO.File]::ReadAllText((Join-Path $dir 'payload-key'))
}
