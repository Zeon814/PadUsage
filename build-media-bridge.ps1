param(
  [Parameter(Mandatory = $true)]
  [string]$CertificateThumbprint
)

$ErrorActionPreference = "Stop"
$projectRoot = $PSScriptRoot
$bridgeRoot = Join-Path $projectRoot "windows-media-bridge"
$dotnet = Join-Path $projectRoot ".dotnet-sdk\dotnet.exe"
$packageRoot = Join-Path $projectRoot ".packages"
$layout = Join-Path $bridgeRoot "build\layout"
$dist = Join-Path $bridgeRoot "dist"

if (-not (Test-Path -LiteralPath $dotnet)) {
  throw "Portable .NET SDK not found. Install .NET 8 SDK or place it at $dotnet"
}

$env:NUGET_PACKAGES = $packageRoot
$env:DOTNET_CLI_TELEMETRY_OPTOUT = "1"

& $dotnet publish (Join-Path $bridgeRoot "PadUsage.MediaBridge.csproj") `
  -c Release -r win-x64 --self-contained true -o $layout
if ($LASTEXITCODE -ne 0) { throw ".NET publish failed" }

Copy-Item -LiteralPath (Join-Path $bridgeRoot "Package.appxmanifest") `
  -Destination (Join-Path $layout "AppxManifest.xml") -Force

$assets = Join-Path $layout "Assets"
New-Item -ItemType Directory -Path $assets -Force | Out-Null
Add-Type -AssemblyName System.Drawing
function New-PadUsageLogo([string]$Path, [int]$Width, [int]$Height) {
  $bitmap = [System.Drawing.Bitmap]::new($Width, $Height)
  $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
  try {
    $graphics.Clear([System.Drawing.Color]::FromArgb(12, 17, 27))
    $margin = [Math]::Max(2, [Math]::Floor([Math]::Min($Width, $Height) * 0.14))
    $brush = [System.Drawing.SolidBrush]::new([System.Drawing.Color]::FromArgb(168, 241, 103))
    try { $graphics.FillRectangle($brush, $margin, $margin, $Width - 2 * $margin, $Height - 2 * $margin) }
    finally { $brush.Dispose() }
    $bitmap.Save($Path, [System.Drawing.Imaging.ImageFormat]::Png)
  } finally {
    $graphics.Dispose()
    $bitmap.Dispose()
  }
}

New-PadUsageLogo (Join-Path $assets "StoreLogo.png") 50 50
New-PadUsageLogo (Join-Path $assets "Square44x44Logo.png") 44 44
New-PadUsageLogo (Join-Path $assets "Square150x150Logo.png") 150 150
New-PadUsageLogo (Join-Path $assets "Wide310x150Logo.png") 310 150

$sdkBin = Join-Path $packageRoot "microsoft.windows.sdk.buildtools\10.0.26100.7705\bin\10.0.26100.0\x64"
$makeAppx = Join-Path $sdkBin "makeappx.exe"
$signTool = Join-Path $sdkBin "signtool.exe"
if (-not (Test-Path -LiteralPath $makeAppx) -or -not (Test-Path -LiteralPath $signTool)) {
  throw "Windows SDK BuildTools are missing. Run dotnet restore first."
}

New-Item -ItemType Directory -Path $dist -Force | Out-Null
$msix = Join-Path $dist "PadUsage.MediaBridge.msix"
& $makeAppx pack /d $layout /p $msix /o
if ($LASTEXITCODE -ne 0) { throw "MSIX packaging failed" }
& $signTool sign /fd SHA256 /sha1 $CertificateThumbprint /s My $msix
if ($LASTEXITCODE -ne 0) { throw "MSIX signing failed" }

Write-Host "Built and signed: $msix"
