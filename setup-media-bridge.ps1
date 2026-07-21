$ErrorActionPreference = "Stop"
$principal = [Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
  $process = Start-Process -FilePath "powershell.exe" -Verb RunAs -Wait -PassThru `
    -ArgumentList @("-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "`"$PSCommandPath`"")
  exit $process.ExitCode
}

$subject = "CN=PadUsage Development"
$bridgeRoot = Join-Path $PSScriptRoot "windows-media-bridge"
$dist = Join-Path $bridgeRoot "dist"
$certificatePath = Join-Path $dist "PadUsage.MediaBridge.cer"

New-Item -ItemType Directory -Path $dist -Force | Out-Null
$certificate = Get-ChildItem Cert:\CurrentUser\My | Where-Object {
  $_.Subject -eq $subject -and $_.HasPrivateKey -and $_.NotAfter -gt (Get-Date).AddDays(30)
} | Sort-Object NotAfter -Descending | Select-Object -First 1

if (-not $certificate) {
  $certificate = New-SelfSignedCertificate -Type Custom -Subject $subject `
    -KeyUsage DigitalSignature -KeyAlgorithm RSA -KeyLength 2048 -HashAlgorithm SHA256 `
    -CertStoreLocation Cert:\CurrentUser\My `
    -TextExtension @("2.5.29.37={text}1.3.6.1.5.5.7.3.3") `
    -NotAfter (Get-Date).AddYears(3)
}

Export-Certificate -Cert $certificate -FilePath $certificatePath -Force | Out-Null
$trusted = Get-ChildItem Cert:\LocalMachine\TrustedPeople | Where-Object Thumbprint -eq $certificate.Thumbprint
if (-not $trusted) {
  Import-Certificate -FilePath $certificatePath -CertStoreLocation Cert:\LocalMachine\TrustedPeople | Out-Null
}

& (Join-Path $PSScriptRoot "build-media-bridge.ps1") -CertificateThumbprint $certificate.Thumbprint
if ($LASTEXITCODE -ne 0) { throw "Media bridge build failed" }

$msix = Join-Path $dist "PadUsage.MediaBridge.msix"
Add-AppxPackage -Path $msix -ForceApplicationShutdown -ForceUpdateFromAnyVersion
Write-Host "PadUsage Media Bridge installed."
