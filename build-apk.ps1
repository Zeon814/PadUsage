$ErrorActionPreference = 'Stop'

$projectRoot = $PSScriptRoot
$localSdkRoot = Join-Path $projectRoot '.android-sdk'
$sdkCandidates = @($localSdkRoot, $env:ANDROID_SDK_ROOT, $env:ANDROID_HOME) |
    Where-Object { $_ -and (Test-Path -LiteralPath $_) }
$sdkRoot = $sdkCandidates | Where-Object {
    (Test-Path -LiteralPath (Join-Path $_ 'platforms\android-36\android.jar')) -and
    (Test-Path -LiteralPath (Join-Path $_ 'build-tools\36.0.0\aapt2.exe'))
} | Select-Object -First 1

if (-not $sdkRoot) {
    Write-Host 'Android SDK 36 was not found. Installing it in the project directory...'
    & (Join-Path $projectRoot 'setup-android-sdk.ps1')
    $sdkRoot = $localSdkRoot
}

if (-not (Get-Command javac -ErrorAction SilentlyContinue)) {
    throw 'javac was not found. Install JDK 17 or newer and add it to PATH.'
}
$appRoot = Join-Path $projectRoot 'android-app'
$buildRoot = Join-Path $appRoot 'build'
$classesRoot = Join-Path $buildRoot 'classes'
$dexRoot = Join-Path $buildRoot 'dex'
$classesJar = Join-Path $buildRoot 'classes.jar'
$compiledRes = Join-Path $buildRoot 'compiled-res.zip'
$unsignedApk = Join-Path $buildRoot 'PadUsage-unsigned.apk'
$alignedApk = Join-Path $buildRoot 'PadUsage-aligned.apk'
$finalApk = Join-Path $buildRoot 'PadUsage.apk'
$androidJar = Join-Path $sdkRoot 'platforms\android-36\android.jar'
$buildTools = Join-Path $sdkRoot 'build-tools\36.0.0'
$keystore = Join-Path $projectRoot 'padusage-debug.keystore'

if (Test-Path -LiteralPath $buildRoot) {
    Remove-Item -Recurse -Force -LiteralPath $buildRoot
}
New-Item -ItemType Directory -Force -Path $classesRoot,$dexRoot | Out-Null

& (Join-Path $buildTools 'aapt2.exe') compile --dir (Join-Path $appRoot 'res') -o $compiledRes
if ($LASTEXITCODE -ne 0) { throw 'aapt2 compile failed' }
& (Join-Path $buildTools 'aapt2.exe') link `
    -o $unsignedApk `
    -I $androidJar `
    --manifest (Join-Path $appRoot 'AndroidManifest.xml') `
    --min-sdk-version 23 `
    --target-sdk-version 36 `
    --auto-add-overlay `
    -R $compiledRes
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

$javaFiles = Get-ChildItem -Recurse -Filter '*.java' -LiteralPath (Join-Path $appRoot 'src') | Select-Object -ExpandProperty FullName
& javac -encoding UTF-8 -source 17 -target 17 -classpath $androidJar -d $classesRoot $javaFiles
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
& jar --create --file $classesJar -C $classesRoot .
if ($LASTEXITCODE -ne 0) { throw 'jar failed' }
& (Join-Path $buildTools 'd8.bat') --lib $androidJar --min-api 23 --output $dexRoot $classesJar
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Push-Location $dexRoot
try {
    & (Join-Path $buildTools 'aapt.exe') add $unsignedApk 'classes.dex'
    if ($LASTEXITCODE -ne 0) { throw 'aapt add failed' }
} finally {
    Pop-Location
}

& (Join-Path $buildTools 'zipalign.exe') -f -p 4 $unsignedApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw 'zipalign failed' }

if (-not (Test-Path -LiteralPath $keystore)) {
    & keytool -genkeypair -v `
        -keystore $keystore `
        -storepass android `
        -alias padusage `
        -keypass android `
        -keyalg RSA `
        -keysize 2048 `
        -validity 10000 `
        -dname 'CN=PadUsage, OU=Local, O=PadUsage, L=Local, S=Local, C=CN'
    if ($LASTEXITCODE -ne 0) { throw 'keytool failed' }
}

& (Join-Path $buildTools 'apksigner.bat') sign `
    --ks $keystore `
    --ks-key-alias padusage `
    --ks-pass pass:android `
    --key-pass pass:android `
    --out $finalApk `
    $alignedApk
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

& (Join-Path $buildTools 'apksigner.bat') verify --verbose --print-certs $finalApk
if ($LASTEXITCODE -ne 0) { throw 'APK verification failed' }
Write-Host "APK: $finalApk"
