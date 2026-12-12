[CmdletBinding()]
param(
    [string]$Sdk = '',
    [string]$Jdk = '',
    [string]$ApiJar = (Join-Path $PSScriptRoot 'deps\api-102.jar')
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
function Assert-NativeSuccess([string]$operation) {
    if ($LASTEXITCODE -ne 0) { throw "$operation failed with exit code $LASTEXITCODE" }
}
function Get-Artifact([string]$group,[string]$name,[string]$version,[string]$ext='jar') {
    $file = "$name-$version.$ext"
    $dest = Join-Path $project "deps\$file"
    if (!(Test-Path -LiteralPath $dest)) {
        $cache = Join-Path $HOME ".gradle\caches\modules-2\files-2.1\$group\$name\$version"
        $local = Get-ChildItem -LiteralPath $cache -Recurse -Filter $file -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($local) { Copy-Item -LiteralPath $local.FullName -Destination $dest }
        else { Invoke-WebRequest "https://repo.maven.apache.org/maven2/$($group.Replace('.','/'))/$name/$version/$file" -OutFile $dest }
    }
    return $dest
}
New-Item -ItemType Directory -Force -Path (Join-Path $project 'deps') | Out-Null
if (!(Test-Path -LiteralPath $ApiJar)) {
    $aar = Get-Artifact io.github.libxposed api 102.0.0 aar
    $archive = [IO.Compression.ZipFile]::OpenRead($aar)
    try { [IO.Compression.ZipFileExtensions]::ExtractToFile($archive.GetEntry('classes.jar'),$ApiJar) }
    finally { $archive.Dispose() }
}
$stdlib = Get-Artifact org.jetbrains.kotlin kotlin-stdlib 2.1.0
$compiler = @(
    $stdlib
    Get-Artifact org.jetbrains.kotlin kotlin-compiler-embeddable 2.1.0
    Get-Artifact org.jetbrains.kotlin kotlin-script-runtime 2.1.0
    Get-Artifact org.jetbrains.kotlin kotlin-daemon-embeddable 2.1.0
    Get-Artifact org.jetbrains.kotlin kotlin-reflect 1.6.10
    Get-Artifact org.jetbrains.intellij.deps trove4j 1.0.20200330
    Get-Artifact org.jetbrains.kotlinx kotlinx-coroutines-core-jvm 1.6.4
    Get-Artifact org.jetbrains annotations 13.0
)
$classes = Join-Path $stage 'classes'
& $java -cp ($compiler -join ';') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -classpath "$androidJar;$ApiJar;$stdlib" -d $classes (Join-Path $project 'src')
Assert-NativeSuccess 'Kotlin compilation'
& $javac -cp "$classes;$stdlib" -d $stage (Join-Path $project 'tests\DeviceRulesTest.java')
Assert-NativeSuccess 'Test compilation'
& $java -cp "$stage;$classes;$stdlib" com.kenvix.coloros.leaudio.reconnectfix.DeviceRulesTest
Assert-NativeSuccess 'Device rules'
$inputs = Get-ChildItem -LiteralPath $classes -Recurse -Filter '*.class' | ForEach-Object FullName
& $java -cp (Join-Path $buildTools 'lib\d8.jar') com.android.tools.r8.R8 --release --lib $androidJar --lib $ApiJar --pg-conf (Join-Path $project 'rules.pro') --min-api 28 --output (Join-Path $stage 'dex') @inputs $stdlib
Assert-NativeSuccess 'DEX compilation'
& (Join-Path $buildTools 'aapt2.exe') compile --dir (Join-Path $project 'res') -o (Join-Path $stage 'resources.zip')
Assert-NativeSuccess 'Resource compilation'
& (Join-Path $buildTools 'aapt2.exe') link -I $androidJar --manifest (Join-Path $project 'AndroidManifest.xml') (Join-Path $stage 'resources.zip') -o (Join-Path $stage 'unsigned.apk')
Assert-NativeSuccess 'APK linking'
Add-Type -AssemblyName System.IO.Compression
$apk = [System.IO.Compression.ZipFile]::Open((Join-Path $stage 'unsigned.apk'), 'Update')
try {
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, (Join-Path $stage 'dex\classes.dex'), 'classes.dex', 'Optimal') | Out-Null
    foreach ($file in Get-ChildItem -LiteralPath (Join-Path $project 'META-INF\xposed') -File) {
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk,$file.FullName,"META-INF/xposed/$($file.Name)",'Optimal') | Out-Null
    }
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
