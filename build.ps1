[CmdletBinding()]
param(
    [string]$Sdk = '',
    [string]$Jdk = '',
    [string]$ApiJar = (Join-Path $PSScriptRoot 'deps\api-82.jar')
)
$ErrorActionPreference = 'Stop'
$project = $PSScriptRoot
if (-not $Sdk) {
    $Sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { Join-Path $env:LOCALAPPDATA 'Android\Sdk' }
}
if (-not $Jdk) {
    $Jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { Split-Path -Parent (Split-Path -Parent (Get-Command java.exe -ErrorAction Stop).Source) }
}
$build = Join-Path $project 'build'
$stage = Join-Path $build ('staging\' + [Guid]::NewGuid().ToString('N'))
$androidJar = Join-Path $Sdk 'platforms\android-36\android.jar'
$buildTools = Join-Path $Sdk 'build-tools\36.0.0'
$java = Join-Path $Jdk 'bin\java.exe'
$javac = Join-Path $Jdk 'bin\javac.exe'
$keytool = Join-Path $Jdk 'bin\keytool.exe'
foreach ($path in @($androidJar, $java, $javac, $keytool)) {
    if (-not (Test-Path -LiteralPath $path)) { throw "Required tool is missing: $path" }
}
New-Item -ItemType Directory -Path $stage,(Join-Path $stage 'classes'),(Join-Path $stage 'dex') -Force | Out-Null
if (-not (Test-Path -LiteralPath $ApiJar)) {
    New-Item -ItemType Directory -Path (Split-Path -Parent $ApiJar) -Force | Out-Null
    Invoke-WebRequest -Uri 'https://api.xposed.info/de/robv/android/xposed/api/82/api-82.jar' -OutFile $ApiJar
}
function Assert-NativeSuccess([string]$operation) {
    if ($LASTEXITCODE -ne 0) { throw "$operation failed with exit code $LASTEXITCODE" }
}
$sources = Get-ChildItem -LiteralPath (Join-Path $project 'src') -Recurse -Filter '*.java' | ForEach-Object FullName
& $javac -encoding UTF-8 --release 8 -cp "$androidJar;$ApiJar" -d (Join-Path $stage 'classes') @sources
Assert-NativeSuccess 'Java compilation'
$classes = Get-ChildItem -LiteralPath (Join-Path $stage 'classes') -Recurse -Filter '*.class' | ForEach-Object FullName
& $java -cp (Join-Path $buildTools 'lib\d8.jar') com.android.tools.r8.D8 --lib $androidJar --classpath $ApiJar --min-api 28 --output (Join-Path $stage 'dex') @classes
Assert-NativeSuccess 'DEX compilation'
& (Join-Path $buildTools 'aapt2.exe') compile --dir (Join-Path $project 'res') -o (Join-Path $stage 'resources.zip')
Assert-NativeSuccess 'Resource compilation'
& (Join-Path $buildTools 'aapt2.exe') link -I $androidJar --manifest (Join-Path $project 'AndroidManifest.xml') (Join-Path $stage 'resources.zip') -A (Join-Path $project 'assets') -o (Join-Path $stage 'unsigned.apk')
Assert-NativeSuccess 'APK linking'
Add-Type -AssemblyName System.IO.Compression
$apk = [System.IO.Compression.ZipFile]::Open((Join-Path $stage 'unsigned.apk'), 'Update')
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, (Join-Path $stage 'dex\classes.dex'), 'classes.dex', 'Optimal') | Out-Null
} finally { $apk.Dispose() }
& (Join-Path $buildTools 'zipalign.exe') -f 4 (Join-Path $stage 'unsigned.apk') (Join-Path $stage 'aligned.apk')
Assert-NativeSuccess 'APK alignment'
$keyStore = Join-Path $build 'development.jks'
if (-not (Test-Path -LiteralPath $keyStore)) {
    & $keytool -genkeypair -keystore $keyStore -storepass android -keypass android -alias leaudiofix -keyalg RSA -keysize 2048 -validity 3650 -dname 'CN=ColorOS LE Audio Fix Development' -noprompt
    Assert-NativeSuccess 'Development signing key creation'
}
[xml]$manifest = Get-Content -LiteralPath (Join-Path $project 'AndroidManifest.xml') -Raw
$version = $manifest.manifest.GetAttribute('versionName', 'http://schemas.android.com/apk/res/android')
if ($version -notmatch '^\d+\.\d+\.\d+$') { throw 'Invalid APK version name' }
$output = Join-Path $build "coloros-leaudio-fix-$version.apk"
& $java -jar (Join-Path $buildTools 'lib\apksigner.jar') sign --ks $keyStore --ks-key-alias leaudiofix --ks-pass pass:android --key-pass pass:android --out $output (Join-Path $stage 'aligned.apk')
Assert-NativeSuccess 'APK signing'
Get-Item -LiteralPath $output | Select-Object FullName,Length
