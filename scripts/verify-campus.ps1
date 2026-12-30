$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Push-Location (Join-Path $PSScriptRoot '..')
$oldDb = $env:DATABASE_URL
$oldTaskKey = $env:YOUPU_TASK_KEY
$oldCache = $env:YOUPU_REDIS_URL
$oldPassword = $env:YOUPU_TEST_PASSWORD
$oldLightpanda = $env:YOUPU_LIGHTPANDA
$project = 'youpu-test-' + [guid]::NewGuid().ToString('N').Substring(0, 10)
$compose = @('compose', '-p', $project, '-f', 'infra/compose.yaml')
try {
    $env:YOUPU_REDIS_URL = $null
    $env:YOUPU_TASK_KEY = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
    $env:YOUPU_TEST_PASSWORD = [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    docker @compose up --wait db-test
    $port = (docker @compose port db-test 5432).Split(':')[-1]
    $env:DATABASE_URL = "postgres://postgres:$($env:YOUPU_TEST_PASSWORD)@127.0.0.1:$port/aihelper_test"
    # 默认检查不打开桌面窗口。指定浏览器后才运行额外的无头 Chromium 集成测试。
    $testArgs = @('--include-ignored', '--skip', 'visible_tabs_follow_the_native_window', '--skip', 'load::')
    # Chromium 命令行和沙箱测试需要原引擎，Lightpanda 另跑独立进程与 Cookie 检查。
    if ($IsLinux -and $oldLightpanda) {
        cargo test --locked --manifest-path server/Cargo.toml -p youpu-school --lib lightpanda_restores_only_the_same_profile_until_logout -- --ignored
    } else {
        Write-Output 'Lightpanda integration requires Linux and YOUPU_LIGHTPANDA. Run it separately in the offline container.'
    }
    $env:YOUPU_LIGHTPANDA = $null
    $testArgs += @('--skip', 'lightpanda_restores_only_the_same_profile_until_logout')
    if (-not $env:YOUPU_CHROMIUM) {
        $testArgs += @('--skip', 'trust_dispatches_a_real_click_without_selecting_decline')
        $testArgs += @('--skip', 'walkthrough_tabs_open_http_without_prompt')
        $testArgs += @('--skip', 'login_tab_blocks_plaintext_before_sending')
        $testArgs += @('--skip', 'ordinary_profiles_are_isolated_and_wrong_password_resets_only_one')
        Write-Output 'Rust Chromium test not run: set YOUPU_CHROMIUM to the browser executable.'
    }
    cargo test --locked --manifest-path server/Cargo.toml -- @testArgs
    cargo clippy --locked --manifest-path server/Cargo.toml --all-targets -- -D warnings
    python -X utf8 -m unittest discover -s server/tools
} finally {
    $env:DATABASE_URL = $oldDb
    $env:YOUPU_TASK_KEY = $oldTaskKey
    $env:YOUPU_REDIS_URL = $oldCache
    $env:YOUPU_TEST_PASSWORD = $oldPassword
    $env:YOUPU_LIGHTPANDA = $oldLightpanda
    docker @compose --profile test down
    Pop-Location
}
