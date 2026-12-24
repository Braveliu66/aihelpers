# Run once as the desktop user that runs Docker Desktop.
$ErrorActionPreference = 'Stop'
$script = Join-Path $PSScriptRoot 'update-ai-daily.ps1'
$action = New-ScheduledTaskAction -Execute 'powershell.exe' -Argument (
    '-NoLogo -NoProfile -NonInteractive -WindowStyle Hidden -ExecutionPolicy Bypass -File "' + $script + '"')
$trigger = New-ScheduledTaskTrigger -Daily -At '08:30'
# Pin to Beijing even when the Windows time zone changes.
$trigger.StartBoundary = (Get-Date -Format yyyy-MM-dd) + 'T08:30:00+08:00'
$settings = New-ScheduledTaskSettingsSet -StartWhenAvailable -MultipleInstances IgnoreNew `
    -RestartCount 6 -RestartInterval (New-TimeSpan -Minutes 15) `
    -ExecutionTimeLimit (New-TimeSpan -Minutes 5) -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries
Register-ScheduledTask -TaskName 'Youpu-AIHOT-Daily' -Action $action -Trigger $trigger -Settings $settings
