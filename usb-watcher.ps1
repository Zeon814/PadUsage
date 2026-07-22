$ErrorActionPreference = 'Continue'

$createdNew = $false
$watcherMutex = [Threading.Mutex]::new($true, 'Local\PadUsageUsbWatcher', [ref]$createdNew)
if (-not $createdNew) { exit 0 }

$projectRoot = $PSScriptRoot
$logRoot = Join-Path $projectRoot 'logs'
$logFile = Join-Path $logRoot 'usb-watcher.log'
New-Item -ItemType Directory -Path $logRoot -Force | Out-Null
function Write-WatcherLog([string]$Message) {
    "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $Message" | Add-Content -LiteralPath $logFile
}
$localAdb = Join-Path $projectRoot '.android-sdk\platform-tools\adb.exe'
$adbCommand = Get-Command adb -ErrorAction SilentlyContinue
if (Test-Path -LiteralPath $localAdb) {
    $adb = $localAdb
} elseif ($adbCommand) {
    $adb = $adbCommand.Source
} else {
    & (Join-Path $projectRoot 'setup-adb.ps1')
    $adb = $localAdb
}
$apk = Join-Path $projectRoot 'android-app\build\PadUsage.apk'
$package = 'com.padusage.monitor'
$wasConnected = $false

try {
    Invoke-RestMethod -Uri 'http://localhost:8787/api/metrics' -TimeoutSec 1 | Out-Null
} catch {
    Start-Process -FilePath 'node.exe' -ArgumentList 'server.js' -WorkingDirectory $projectRoot -WindowStyle Hidden
    Write-WatcherLog 'Started the PadUsage PC service.'
}

& $adb start-server | Out-Null
Write-WatcherLog 'USB watcher started.'

try {
    while ($true) {
        try {
            $deviceLine = & $adb devices | Select-String "`tdevice$" | Select-Object -First 1
            $connected = $null -ne $deviceLine
            if ($connected) {
                if (-not $wasConnected) {
                    if (Test-Path -LiteralPath $apk) {
                        & (Join-Path $projectRoot 'sync-apk.ps1') -Adb $adb -Apk $apk -PackageName $package
                    }
                    $appPid = ([string](& $adb shell pidof $package 2>$null)).Trim()
                    if ($appPid) {
                        Write-WatcherLog 'Tablet connected; PadUsage is already running, so its current window was preserved.'
                    } else {
                        & $adb shell am start -n "$package/.MainActivity" | Out-Null
                        if ($LASTEXITCODE -ne 0) { throw 'Could not open PadUsage.' }
                        Write-WatcherLog 'Tablet connected; PadUsage was not running and has been opened.'
                    }
                }

                $tunnelPresent = & $adb reverse --list 2>$null | Select-String 'tcp:8787\s+tcp:8787' | Select-Object -First 1
                if (-not $tunnelPresent) {
                    & $adb reverse tcp:8787 tcp:8787 | Out-Null
                    if ($LASTEXITCODE -ne 0) { throw 'Could not create the ADB reverse tunnel.' }
                    Write-WatcherLog 'USB tunnel was missing and has been restored.'
                }
            }
            if (-not $connected -and $wasConnected) { Write-WatcherLog 'Tablet disconnected.' }
            $wasConnected = $connected
        } catch {
            Write-WatcherLog "Watcher iteration failed: $($_.Exception.Message)"
        }
        Start-Sleep -Seconds 2
    }
} finally {
    Write-WatcherLog 'USB watcher stopped.'
    $watcherMutex.ReleaseMutex()
    $watcherMutex.Dispose()
}
