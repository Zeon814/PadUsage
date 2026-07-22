$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$watcher = Join-Path $projectRoot 'usb-watcher.ps1'
if (-not (Test-Path -LiteralPath $watcher)) { throw "USB watcher not found: $watcher" }
$hiddenLauncher = Join-Path $projectRoot 'start-usb-watcher-hidden.vbs'
if (-not (Test-Path -LiteralPath $hiddenLauncher)) { throw "Hidden watcher launcher not found: $hiddenLauncher" }

$taskName = 'PadUsage USB Watcher'
$userId = [Security.Principal.WindowsIdentity]::GetCurrent().Name
$arguments = "`"$hiddenLauncher`""
$action = New-ScheduledTaskAction -Execute 'wscript.exe' -Argument $arguments -WorkingDirectory $projectRoot
$trigger = New-ScheduledTaskTrigger -AtLogOn -User $userId
$principal = New-ScheduledTaskPrincipal -UserId $userId -LogonType Interactive -RunLevel Limited
$settings = New-ScheduledTaskSettingsSet `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -ExecutionTimeLimit ([TimeSpan]::Zero) `
    -MultipleInstances IgnoreNew `
    -RestartCount 99 `
    -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Principal $principal -Settings $settings -Description 'Keeps the PadUsage ADB USB connection ready and opens the Android app when a tablet is attached.' -Force | Out-Null

Remove-ItemProperty -Path 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run' -Name 'PadUsageUsbWatcher' -ErrorAction SilentlyContinue
Start-ScheduledTask -TaskName $taskName

Write-Host 'PadUsage USB automatic connection is enabled and managed by Task Scheduler.'
