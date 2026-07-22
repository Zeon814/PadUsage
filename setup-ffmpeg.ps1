$ErrorActionPreference = 'Stop'

$ffmpeg = Get-Command ffmpeg -ErrorAction SilentlyContinue
if ($ffmpeg) {
    Write-Host "FFmpeg is ready: $($ffmpeg.Source)"
    exit 0
}

$packageRoot = Join-Path $env:LOCALAPPDATA 'Microsoft\WinGet\Packages'
$installed = Get-ChildItem -LiteralPath $packageRoot -Directory -Filter 'Gyan.FFmpeg_*' -ErrorAction SilentlyContinue |
    ForEach-Object { Get-ChildItem -LiteralPath $_.FullName -Filter 'ffmpeg.exe' -File -Recurse -ErrorAction SilentlyContinue } |
    Select-Object -First 1
if ($installed) {
    Write-Host "FFmpeg is ready: $($installed.FullName)"
    exit 0
}

if (-not (Get-Command winget -ErrorAction SilentlyContinue)) {
    throw 'WinGet was not found. Install FFmpeg manually or PadUsage will use the lower-frame-rate GDI fallback.'
}

winget install --id Gyan.FFmpeg --exact --accept-package-agreements --accept-source-agreements --disable-interactivity
if ($LASTEXITCODE -ne 0) { throw 'FFmpeg installation failed.' }
Write-Host 'FFmpeg was installed for high-frame-rate desktop streaming.'
