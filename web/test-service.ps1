#Requires -Version 7.4
# 从当前检出的提交构建学生服务，所有证书、配置和数据只属于本次测试。
param([switch]$HealthOnly, [switch]$MarketChat, [switch]$Teams, [switch]$WorkingTree, [switch]$AlternatePorts)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$commit = git -C $root rev-parse --verify HEAD
$project = 'student-web-test-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$local = [IO.Directory]::CreateDirectory((Join-Path $root '.local')).FullName
$work = Join-Path $local $project
$profilePath = Join-Path $work 'public'
$compose = @('compose', '-p', $project, '-f', "$work/infra/compose.yaml", '--profile', 'test')
$oldPassword = $env:YOUPU_TEST_PASSWORD
$oldContainer = $env:TEST_DB_CONTAINER
$oldPort = $env:STUDENT_PORT
$oldTest = $env:STUDENT_TEST
$oldProfile = $env:STUDENT_PUBLIC_DIR
$backend = $gateway = $null
$startedDb = $false

function Assert-LoopbackFree([int]$Port) {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, $Port)
    $listener.ExclusiveAddressUse = $true
    try { $listener.Start() } finally { $listener.Stop() }
}

function Wait-Endpoint([Diagnostics.Process]$Process, [int]$Port) {
    for ($i = 0; $i -lt 120; $i++) {
        if ($Process.HasExited) { throw "Isolated service terminated on port $Port" }
        $tcp = [Net.Sockets.TcpClient]::new()
        try {
            $tcp.Connect('127.0.0.1', $Port)
            return
        } catch [Net.Sockets.SocketException] {
            Start-Sleep -Milliseconds 250
        } finally { $tcp.Dispose() }
    }
    throw "No listener on test port $Port"
}

$gatewayPort = if ($AlternatePorts) { 30778 } else { 18778 }
$apiPort = $gatewayPort + 1
foreach ($port in 18769, $gatewayPort, $apiPort) { Assert-LoopbackFree $port }
if (!$HealthOnly -and !(Test-Path "$PSScriptRoot/live_smoke.py")) { throw 'Missing web/live_smoke.py' }
New-Item -Type Directory -Path $work | Out-Null
Push-Location $PSScriptRoot
try {
    git -C $root archive --format=tar --output="$work/backend.tar" $commit server scripts/pair.py infra/compose.yaml
    tar -xf "$work/backend.tar" -C $work
    if ($WorkingTree) {
        # Only the current source and lockfile. Never copy private runtime settings or targets.
        foreach ($file in git -C $root ls-files --cached --others --exclude-standard -- server/crates server/migrations server/Cargo.toml server/Cargo.lock infra/compose.yaml) {
            $dest = Join-Path $work $file
            New-Item -ItemType Directory -Force -Path (Split-Path $dest) | Out-Null
            Copy-Item -LiteralPath (Join-Path $root $file) -Destination $dest -Force
        }
    }
    $paired = Join-Path $work 'server/crates/demo/src/paired.rs'
    $source = Get-Content -LiteralPath $paired -Raw -Encoding utf8
    if (!$source.Contains('(host, 18772)')) { throw 'Unexpected student server address' }
    Set-Content -LiteralPath $paired -Encoding utf8 -NoNewline -Value $source.Replace('(host, 18772)', "(host, $apiPort)")

    # 复用依赖编译缓存，但只从本次临时目录运行程序。
    $target = Join-Path $root 'server/target'
    cargo build --offline --locked --manifest-path "$work/server/Cargo.toml" -p youpu-demo --target-dir $target
    Copy-Item -LiteralPath "$target/debug/youpu-demo.exe" -Destination "$work/test-api.exe"
    Push-Location $work
    try {
        python -X utf8 -c "from scripts.pair import provision,new_key,Path; provision(Path('public'),'127.0.0.1:$apiPort',new_key().public_key())"
        New-Item -ItemType Directory -Path '.local/demo-usb/public' | Out-Null
        Copy-Item -LiteralPath public/key.pem -Destination .local/demo-usb/key.pem
        Copy-Item -LiteralPath public/server.pem -Destination .local/demo-usb/public/server.pem
        Set-Content -LiteralPath .local/demo-usb/public/host.txt -Value '127.0.0.1' -Encoding ascii
    } finally { Pop-Location }

    $env:YOUPU_TEST_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    $startedDb = $true
    docker @compose up --wait db-test
    $address = docker @compose port db-test 5432
    if ($address -notmatch '^127\.0\.0\.1:\d+$') { throw 'Unexpected database listener' }
    $env:TEST_DB_CONTAINER = docker @compose ps -q db-test
    if ($env:TEST_DB_CONTAINER -notmatch '^[a-f0-9]{12,64}$') { throw 'Missing isolated database' }
    $serverEnv = @{
        DATABASE_URL = "postgres://postgres:$($env:YOUPU_TEST_PASSWORD)@$address/aihelper_test"
        YOUPU_USB = '1'; YOUPU_CONTAINER = '0'; YOUPU_STUDENT_ACCESS = '1'; YOUPU_PUBLIC_DIR = $profilePath
        YOUPU_CAMPUS_WORKER = '0'; YOUPU_ACADEMIC_WORKER = '0'; YOUPU_SCHOOL_PROBE = '0'
        YOUPU_REDIS_URL = ''
        YOUPU_TASK_KEY = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        YOUPU_MARKET_RELAYS = '{}'; YOUPU_PORTRAIT_URL = ''; YOUPU_PORTRAIT_KEY = ''
    }
    $gatewayRoot = $PSScriptRoot
    if ($Teams) { $serverEnv.YOUPU_STUDENT_TEAMS = '1' }
    if ($MarketChat) {
        docker exec $env:TEST_DB_CONTAINER createdb -U postgres aihelper_test_relay
        $serverEnv.YOUPU_MARKET_RELAYS = [string](@{hitwh="postgres://postgres:$($env:YOUPU_TEST_PASSWORD)@$address/aihelper_test_relay"} | ConvertTo-Json -Compress)
        $serverEnv.YOUPU_MARKET_KEY = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
        $gatewayRoot = $work
        Copy-Item -LiteralPath "$PSScriptRoot/serve.mjs" -Destination "$work/serve.mjs"
        # 联合验收使用同一份学生版。单独验证集市时沿用原来的隔离构建。
        $site = if ($Teams) { "$PSScriptRoot/student" } else { "$PSScriptRoot/.vite/chat" }
        Copy-Item -LiteralPath $site -Destination "$work/student" -Recurse
    }
    $backend = Start-Process -FilePath "$work/test-api.exe" -WorkingDirectory $work -Environment $serverEnv -WindowStyle Hidden -PassThru -RedirectStandardError "$work/backend.err" -RedirectStandardOutput "$work/backend.log"
    try { Wait-Endpoint $backend $apiPort } catch {
        $err = Get-Content -Raw -LiteralPath "$work/backend.err"
        if ($err -match '(invalid YOUPU_MARKET_\w+|a distinct relay database is required per school|[Pp]assword authentication failed|[Pp]ermission denied|[Aa]ddress already in use|[Mm]igration failed)') {
            Write-Warning $Matches[1]
        }
        throw
    }
    Wait-Endpoint $backend 18769
    $state = docker exec $env:TEST_DB_CONTAINER psql -XAtq -U postgres -d aihelper_test -c "SELECT current_database(), (SELECT count(*) FROM campus.feed_source WHERE enabled), (SELECT count(*) FROM ai_daily_source WHERE enabled)"
    if ($state -ne 'aihelper_test|0|0') { throw 'Expected isolated database with disabled sources' }
    $env:STUDENT_PUBLIC_DIR = $profilePath
    $env:STUDENT_TEST = '1'
    $env:STUDENT_PORT = [string]$gatewayPort
    python -X utf8 -c "import ssl,http.client,os,json; ctx=ssl.create_default_context(cafile=os.path.join(os.environ['STUDENT_PUBLIC_DIR'],'ca.pem')); c=http.client.HTTPSConnection('127.0.0.1',$apiPort,timeout=5,context=ctx); c.request('GET','/student/api/v1/health'); r=c.getresponse(); assert r.status==200 and json.load(r)['ok']"
    $gateway = Start-Process -FilePath node -ArgumentList 'serve.mjs' -WorkingDirectory $gatewayRoot -WindowStyle Hidden -PassThru -RedirectStandardError "$work/node.err" -RedirectStandardOutput "$work/node.log"
    Wait-Endpoint $gateway $gatewayPort
    $health = Invoke-RestMethod -Uri "http://127.0.0.1:$gatewayPort/student/api/v1/health" -Headers @{'X-Student-Web'='1'} -NoProxy -TimeoutSec 10
    if (!$health.ok) { throw 'Student gateway health failed' }
    Write-Output 'Isolated student API and local gateway ready. TLS verified, sources disabled.'
    if (!$HealthOnly) {
        python -X utf8 live_smoke.py
        python -X utf8 tasks_smoke.py
    }
    if ($Teams) { python -X utf8 team_integration.py }
    if ($MarketChat) { python -X utf8 market_integration.py }
} finally {
    foreach ($process in $gateway, $backend) {
        if ($process -and !$process.HasExited) {
            $process.Kill()
            $process.WaitForExit()
        }
    }
    $env:TEST_DB_CONTAINER = $oldContainer
    $env:STUDENT_PUBLIC_DIR = $oldProfile
    $env:STUDENT_TEST = $oldTest
    $env:STUDENT_PORT = $oldPort
    $env:YOUPU_TEST_PASSWORD = $oldPassword
    Pop-Location
    if ($startedDb) { docker @compose down }
    $resolved = (Resolve-Path -LiteralPath $work).Path
    if ($resolved -eq (Join-Path $local $project) -and $project -match '^student-web-test-[a-f0-9]{12}$') {
        Remove-Item -LiteralPath $resolved -Recurse
    }
}
