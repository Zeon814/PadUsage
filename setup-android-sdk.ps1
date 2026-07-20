$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$sdkRoot = Join-Path $projectRoot '.android-sdk'
$commandLineTools = Join-Path $sdkRoot 'cmdline-tools\latest\bin\sdkmanager.bat'
$archive = Join-Path $env:TEMP 'padusage-commandline-tools.zip'
$extractRoot = Join-Path $env:TEMP 'padusage-commandline-tools'
$url = 'https://dl.google.com/android/repository/commandlinetools-win-14742923_latest.zip'

if (-not (Get-Command java -ErrorAction SilentlyContinue)) {
    throw 'Java was not found. Install JDK 17 or newer and add it to PATH.'
}

if (-not (Test-Path -LiteralPath $commandLineTools)) {
    Write-Host 'Downloading Android SDK Command-line Tools from Google...'
    Invoke-WebRequest -Uri $url -OutFile $archive -UseBasicParsing
    if (Test-Path -LiteralPath $extractRoot) {
        Remove-Item -Recurse -Force -LiteralPath $extractRoot
    }
    Expand-Archive -LiteralPath $archive -DestinationPath $extractRoot -Force
    $latestRoot = Join-Path $sdkRoot 'cmdline-tools\latest'
    New-Item -ItemType Directory -Force -Path $latestRoot | Out-Null
    Get-ChildItem -LiteralPath (Join-Path $extractRoot 'cmdline-tools') | Move-Item -Destination $latestRoot
    Remove-Item -Force -LiteralPath $archive
    Remove-Item -Recurse -Force -LiteralPath $extractRoot
}

Write-Host 'Android SDK licenses may be shown on first build. Enter y to accept them.'
& $commandLineTools --sdk_root=$sdkRoot --licenses
if ($LASTEXITCODE -ne 0) { throw 'Android SDK license acceptance did not complete.' }
& $commandLineTools --sdk_root=$sdkRoot 'platform-tools' 'platforms;android-36' 'build-tools;36.0.0'
if ($LASTEXITCODE -ne 0) { throw 'Android SDK component installation failed.' }

Write-Host "Android SDK is ready: $sdkRoot"
