#Requires -Version 7.3
param([switch]$TestDatabase)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if (-not $TestDatabase -and (Test-Path -LiteralPath "$PSScriptRoot/../.local/compose-root")) {
    python "$PSScriptRoot/windows-server.py" admin-start
    return
}
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldMetrics = $env:YOUPU_METRICS_PASSWORD
$oldTest = $env:YOUPU_TEST_PASSWORD
try {
    $root = (Get-Location).Path
    $dir = Join-Path $root '.local/admin'
    $tools = Join-Path $root '.local/admin-tools'
    New-Item -ItemType Directory -Force -Path $dir,$tools | Out-Null
    if (Get-NetTCPConnection -LocalPort 18766,18767,18795 -State Listen -ErrorAction SilentlyContinue) {
        throw '管理端口已占用，请先关闭已运行的管理服务。'
    }
    foreach ($name in 'master','monitor-password','grafana-password','scrape') {
        if (!(Test-Path "$dir/$name")) {
            [IO.File]::WriteAllText("$dir/$name",[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
        }
    }
    if (!(Test-Path "$dir/server.pem") -or [Security.Cryptography.X509Certificates.X509Certificate2]::CreateFromPemFile("$dir/server.pem","$dir/key.pem").NotAfter -lt (Get-Date).AddDays(1)) {
        $key = [Security.Cryptography.RSA]::Create(2048)
        $req = [Security.Cryptography.X509Certificates.CertificateRequest]::new('CN=Youpu Admin',$key,'SHA256',[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $san = [Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
        $san.AddIpAddress([ipaddress]::Loopback)
        $req.CertificateExtensions.Add($san.Build())
        $cert = $req.CreateSelfSigned([DateTimeOffset]::UtcNow.AddMinutes(-5),[DateTimeOffset]::UtcNow.AddDays(180))
        [IO.File]::WriteAllText("$dir/server.pem",$cert.ExportCertificatePem())
        [IO.File]::WriteAllText("$dir/key.pem",$key.ExportPkcs8PrivateKeyPem())
        $cert.Dispose()
        $key.Dispose()
    }
    $version = '3.5.1'
    $prom = "$tools/prometheus-$version.windows-amd64/prometheus.exe"
    if (!(Test-Path $prom)) {
        if (!(Test-Path "$tools/agent.zip")) {
            Invoke-WebRequest "https://github.com/prometheus/prometheus/releases/download/v$version/prometheus-$version.windows-amd64.zip" -OutFile "$tools/agent.zip"
        }
        if ((Get-FileHash "$tools/agent.zip").Hash -ne '291A628AF293F522114BEAF65717D31EFCC4A8176DA0144F179D5DF92160BE9A') {throw 'Agent 校验失败'}
        Expand-Archive -LiteralPath "$tools/agent.zip" -DestinationPath $tools -Force
    }
    if (!(Test-Path "$tools/node_modules/echarts/dist/echarts.min.js") -or !(Test-Path "$tools/package-lock.json") -or
        (Get-FileHash infra/monitor/package-lock.json).Hash -ne (Get-FileHash "$tools/package-lock.json").Hash) {
        Copy-Item infra/monitor/package*.json -Destination $tools
        npm.cmd ci --prefix $tools --ignore-scripts --no-fund --no-audit
    }
    cargo build --locked --manifest-path server/Cargo.toml -p youpu-admin -p youpu-school --bin campus --bin youpu-admin
    $exe = "$root/server/target/debug/youpu-admin.exe"
    if (!(Test-Path "$dir/web.yml")) { & $exe web-config }
    $monitor = 'youpu-monitor'
    if ($TestDatabase) {
        $monitor = 'youpu-monitor-test'
        if (!(Test-Path "$dir/test-password")) {
            [IO.File]::WriteAllText("$dir/test-password",[Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32)))
        }
        $env:YOUPU_TEST_PASSWORD = [IO.File]::ReadAllText("$dir/test-password")
        docker compose -p youpu-admin-test -f infra/compose.yaml up -d --wait db-test
        $port = (docker compose -p youpu-admin-test -f infra/compose.yaml port db-test 5432).Split(':')[-1]
        $dbUrl = "postgres://postgres:$($env:YOUPU_TEST_PASSWORD)@127.0.0.1:$port/aihelper_test"
    } else {
        docker compose -f infra/compose.yaml up -d --wait db
        $port = (docker compose -f infra/compose.yaml port db 5432).Split(':')[-1]
        $password = [IO.File]::ReadAllText("$root/.local/campus-v2/database-password").Trim()
        $dbUrl = "postgres://postgres:${password}@127.0.0.1:$port/youpu_campus"
        $env:DATABASE_URL = $dbUrl
        & $exe setup
        if (Get-Process campus -ErrorAction SilentlyContinue) { throw '采集器运行中，请在任务结束后启动以更新暂停逻辑。' }
        Copy-Item server/target/debug/campus.exe .local/campus-v2/campus.exe
    }
    $env:DATABASE_URL = $null
    $env:YOUPU_METRICS_PASSWORD = [IO.File]::ReadAllText("$dir/monitor-password")
    docker compose -p $monitor -f infra/monitor/compose.yaml up -d prometheus alertmanager
    docker compose -p $monitor -f infra/monitor/compose.yaml stop grafana
    Copy-Item infra/monitor/agent.yml "$dir/agent.yml" -Force
    $env:YOUPU_METRICS_PASSWORD = $null
    $env:YOUPU_TEST_PASSWORD = $null
    $service = Join-Path $dir 'youpu-admin.exe'
    Copy-Item -LiteralPath $exe -Destination $service -Force
    $env:DATABASE_URL = $dbUrl
    $admin = Start-Process -FilePath $service -WorkingDirectory $root -WindowStyle Hidden -PassThru -ArgumentList $monitor,('"' + $prom + '"')
    $env:DATABASE_URL = $null
    $deadline = (Get-Date).AddSeconds(25)
    do {
        Start-Sleep -Milliseconds 300
        if ($admin.HasExited) { throw '管理服务启动失败，请检查 .local/admin/admin.log 和 agent.log。' }
        $ports = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port
        if ($ports -contains 18766 -and $ports -contains 18795) {
            Write-Host '管理端已在后台运行 https://127.0.0.1:18766 。手机 API 独立运行。'
            return
        }
    } while ((Get-Date) -lt $deadline)
    if (!$admin.HasExited) { Stop-Process -InputObject $admin }
    throw '管理服务或 Agent 启动超时，请检查 .local/admin 下的日志。'
} finally {
    $env:DATABASE_URL = $oldDb
    $env:YOUPU_METRICS_PASSWORD = $oldMetrics
    $env:YOUPU_TEST_PASSWORD = $oldTest
    Pop-Location
}
