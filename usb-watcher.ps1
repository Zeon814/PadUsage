$ErrorActionPreference = 'Continue'

$projectRoot = $PSScriptRoot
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
}

& $adb start-server | Out-Null
Write-Host 'PadUsage USB watcher is running. Connect an authorized tablet to open the app.'

while ($true) {
    $deviceLine = & $adb devices | Select-String "`tdevice$" | Select-Object -First 1
    $connected = $null -ne $deviceLine
    if ($connected -and -not $wasConnected) {
        $installed = & $adb shell pm path $package 2>$null
        if (-not $installed -and (Test-Path -LiteralPath $apk)) {
            & $adb install -r $apk | Out-Host
        }
        & $adb reverse tcp:8787 tcp:8787 | Out-Null
        & $adb shell am start -n "$package/.MainActivity" | Out-Null
        Write-Host "$(Get-Date -Format HH:mm:ss) Tablet connected; PadUsage opened."
    }
    $wasConnected = $connected
    Start-Sleep -Seconds 2
}
