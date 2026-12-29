#Requires -Version 7.3
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
if ((Test-Path -LiteralPath "$PSScriptRoot/../.local/compose-root")) {
    python "$PSScriptRoot/windows-server.py" admin-stop
    return
}
$root = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$service = Join-Path $root '.local/admin/youpu-admin.exe'
$admin = Get-Process -Name youpu-admin -ErrorAction SilentlyContinue | Where-Object { $_.Path -eq $service }
if (!$admin) { Write-Host '本项目管理服务未运行。'; return }
$info = Get-CimInstance Win32_Process -Filter "ProcessId=$($admin.Id)"
if ($info.CommandLine -notmatch '\s(youpu-monitor(?:-test)?)\s') { throw '无法识别本项目监控实例。' }
$monitor = $Matches[1]
Stop-Process -InputObject $admin
$admin.WaitForExit()
$grafana = "$monitor-grafana-1"
if ((docker ps --filter "label=com.docker.compose.project=$monitor" --filter 'label=com.docker.compose.service=grafana' --format '{{.Names}}') -eq $grafana) {
    docker stop $grafana
}
Write-Host '已停止管理端和采样。Prometheus 和 Alertmanager 按原设置保留，手机 API 不受影响。'
