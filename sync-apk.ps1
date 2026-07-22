param(
    [Parameter(Mandatory = $true)][string]$Adb,
    [Parameter(Mandatory = $true)][string]$Apk,
    [string]$PackageName = 'com.padusage.monitor'
)

$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Apk)) { throw "APK not found: $Apk" }

$localHash = (Get-FileHash -LiteralPath $Apk -Algorithm SHA256).Hash
$packagePathLine = (& $Adb shell pm path $PackageName 2>$null | Select-Object -First 1)
if ($null -ne $packagePathLine) { $packagePathLine = ([string]$packagePathLine).Trim() }
$remotePath = if ($packagePathLine -match '^package:(/data/app/\S+/base\.apk)$') { $Matches[1] } else { $null }
$remoteHash = $null

if ($remotePath) {
    $hashLine = & $Adb shell sha256sum $remotePath 2>$null | Select-Object -First 1
    if ($hashLine -match '^([0-9a-fA-F]{64})\s') {
        $remoteHash = $Matches[1].ToUpperInvariant()
    }
}

if ($remoteHash -eq $localHash) {
    Write-Host 'PadUsage APK is unchanged; skipping installation.'
    return
}

if ($remoteHash) {
    Write-Host 'PadUsage APK has changed; updating the tablet.'
} else {
    Write-Host 'PadUsage is not installed or cannot be verified; installing the APK.'
}
& $Adb install -r $Apk
if ($LASTEXITCODE -ne 0) { throw 'APK installation failed. Allow USB installation on the tablet.' }
