$ErrorActionPreference = 'Stop'

$runKey = 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Run'
Remove-ItemProperty -Path $runKey -Name 'PadUsageUsbWatcher' -ErrorAction SilentlyContinue
$taskName = 'PadUsage USB Watcher'
Stop-ScheduledTask -TaskName $taskName -ErrorAction SilentlyContinue
Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
Write-Host 'PadUsage USB automatic connection is disabled and its scheduled task was removed.'
