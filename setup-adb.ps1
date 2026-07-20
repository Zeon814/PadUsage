$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$sdkRoot = Join-Path $projectRoot '.android-sdk'
$adb = Join-Path $sdkRoot 'platform-tools\adb.exe'

if (Test-Path -LiteralPath $adb) {
    Write-Host "ADB is ready: $adb"
    exit 0
}

$archive = Join-Path $env:TEMP 'padusage-platform-tools.zip'
$extractRoot = Join-Path $env:TEMP 'padusage-platform-tools'
$url = 'https://dl.google.com/android/repository/platform-tools-latest-windows.zip'

Write-Host 'Downloading Android Platform Tools from Google...'
Invoke-WebRequest -Uri $url -OutFile $archive -UseBasicParsing
if (Test-Path -LiteralPath $extractRoot) {
    Remove-Item -Recurse -Force -LiteralPath $extractRoot
}
Expand-Archive -LiteralPath $archive -DestinationPath $extractRoot -Force
New-Item -ItemType Directory -Force -Path $sdkRoot | Out-Null
Move-Item -LiteralPath (Join-Path $extractRoot 'platform-tools') -Destination (Join-Path $sdkRoot 'platform-tools')
Remove-Item -Force -LiteralPath $archive
Remove-Item -Recurse -Force -LiteralPath $extractRoot

Write-Host "ADB installation complete: $adb"
