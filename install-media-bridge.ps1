$ErrorActionPreference = "Stop"
$principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
  $process = Start-Process -FilePath "powershell.exe" -Verb RunAs -Wait -PassThru `
    -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "`"$PSCommandPath`"")
  exit $process.ExitCode
}

$dist = Join-Path $PSScriptRoot "windows-media-bridge\dist"
$certificatePath = Join-Path $dist "PadUsage.MediaBridge.cer"
$msix = Join-Path $dist "PadUsage.MediaBridge.msix"

if (-not (Test-Path -LiteralPath $certificatePath) -or -not (Test-Path -LiteralPath $msix)) {
  throw "The signed media bridge package is missing from windows-media-bridge\dist."
}

$certificate = [System.Security.Cryptography.X509Certificates.X509Certificate2]::new($certificatePath)
$trusted = Get-ChildItem Cert:\LocalMachine\TrustedPeople | Where-Object Thumbprint -eq $certificate.Thumbprint
if (-not $trusted) {
  Import-Certificate -FilePath $certificatePath -CertStoreLocation Cert:\LocalMachine\TrustedPeople | Out-Null
}
Add-AppxPackage -Path $msix -ForceApplicationShutdown -ForceUpdateFromAnyVersion
Write-Host "PadUsage Media Bridge installed."
