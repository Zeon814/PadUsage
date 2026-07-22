$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$apk = Join-Path $projectRoot 'android-app\build\PadUsage.apk'
$localAdb = Join-Path $projectRoot '.android-sdk\platform-tools\adb.exe'

if (Test-Path -LiteralPath $localAdb) {
    $adb = $localAdb
} else {
    $adbCommand = Get-Command adb -ErrorAction SilentlyContinue
    if ($adbCommand) {
        $adb = $adbCommand.Source
    } else {
        & (Join-Path $projectRoot 'setup-adb.ps1')
        $adb = $localAdb
    }
}

if (-not (Test-Path -LiteralPath $apk)) {
    & (Join-Path $projectRoot 'build-apk.ps1')
}

if (-not (Get-Command node -ErrorAction SilentlyContinue)) {
    throw 'Node.js was not found. Install Node.js 18 or newer.'
}

try {
    & (Join-Path $projectRoot 'setup-ffmpeg.ps1')
} catch {
    Write-Warning "$($_.Exception.Message) Falling back to the lower-frame-rate Windows GDI capture backend."
}

$mediaBridge = Join-Path $env:LOCALAPPDATA 'Microsoft\WindowsApps\PadUsageMediaBridge.exe'
if (-not (Test-Path -LiteralPath $mediaBridge)) {
    & (Join-Path $projectRoot 'install-media-bridge.ps1')
}

try {
    Invoke-RestMethod -Uri 'http://127.0.0.1:8787/api/metrics' -TimeoutSec 1 | Out-Null
} catch {
    Start-Process -FilePath 'node.exe' -ArgumentList 'server.js' -WorkingDirectory $projectRoot -WindowStyle Hidden
    $ready = $false
    foreach ($attempt in 1..20) {
        Start-Sleep -Milliseconds 250
        try {
            Invoke-RestMethod -Uri 'http://127.0.0.1:8787/api/metrics' -TimeoutSec 1 | Out-Null
            $ready = $true
            break
        } catch {}
    }
    if (-not $ready) { throw 'The PadUsage PC service failed to start.' }
}

Write-Host 'Connect the tablet by USB, enable USB debugging, and authorize this computer.'
& $adb start-server
& $adb wait-for-device
& (Join-Path $projectRoot 'sync-apk.ps1') -Adb $adb -Apk $apk
& $adb reverse tcp:8787 tcp:8787
if ($LASTEXITCODE -ne 0) { throw 'The USB data tunnel could not be established.' }
& $adb shell am start -n 'com.padusage.monitor/.MainActivity'
Write-Host 'PadUsage is connected over USB.'
