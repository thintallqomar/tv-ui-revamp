# Builds build\lounge.apk with the Android SDK tools directly (no Gradle).
# Usage: powershell -ExecutionPolicy Bypass -File build.ps1 [-VersionCode N]
param([int]$VersionCode = 1, [string]$VersionName = "1.0")
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$android = "$env:LOCALAPPDATA\Android"
$bt = "$android\Sdk\build-tools\34.0.0"
$jar = "$android\Sdk\platforms\android-34\android.jar"
$jdk = "$android\jdk17\bin"
$out = "$here\build"
$env:JAVA_HOME = "$android\jdk17"
$env:PATH = "$jdk;$env:PATH"

function Run($exe, [string[]]$argv) {
  & $exe @argv
  if ($LASTEXITCODE -ne 0) { throw "$([IO.Path]::GetFileName($exe)) failed ($LASTEXITCODE)" }
}

if (Test-Path $out) { Remove-Item -Recurse -Force $out }
New-Item -ItemType Directory -Force "$out\gen", "$out\classes", "$out\dex" | Out-Null

Run "$bt\aapt2.exe" @('compile', '--dir', "$here\res", '-o', "$out\res.zip")
Run "$bt\aapt2.exe" @('link', '-I', $jar, '--manifest', "$here\AndroidManifest.xml",
  '--java', "$out\gen", '--min-sdk-version', '26', '--target-sdk-version', '31',
  '--version-code', "$VersionCode", '--version-name', $VersionName,
  '-A', "$here\assets", '-0', 'ttf',
  '-o', "$out\unsigned.apk", "$out\res.zip")

$sources = @(Get-ChildItem -Recurse "$here\src", "$out\gen" -Filter *.java | ForEach-Object FullName)
Run "$jdk\javac.exe" (@('-source', '11', '-target', '11', '-encoding', 'UTF-8', '-Xlint:-options',
  '-classpath', $jar, '-d', "$out\classes") + $sources)

$classes = @(Get-ChildItem -Recurse "$out\classes" -Filter *.class | ForEach-Object FullName)
Run "$bt\d8.bat" (@('--release', '--min-api', '26', '--lib', $jar, '--output', "$out\dex") + $classes)

Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = [IO.Compression.ZipFile]::Open("$out\unsigned.apk", 'Update')
[void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$out\dex\classes.dex", 'classes.dex')
$zip.Dispose()

Run "$bt\zipalign.exe" @('-p', '-f', '4', "$out\unsigned.apk", "$out\aligned.apk")

# Signing key: made once and kept, so updates install over the old version.
$key = "$here\keys\lounge.jks"
if (-not (Test-Path $key)) {
  New-Item -ItemType Directory -Force "$here\keys" | Out-Null
  Run "$jdk\keytool.exe" @('-genkeypair', '-keystore', $key, '-alias', 'lounge', '-keyalg', 'RSA',
    '-keysize', '2048', '-validity', '10000', '-storepass', 'lounge-local', '-keypass', 'lounge-local',
    '-dname', 'CN=Lounge')
}
Run "$bt\apksigner.bat" @('sign', '--ks', $key, '--ks-pass', 'pass:lounge-local', '--out', "$out\lounge.apk", "$out\aligned.apk")
"Built $out\lounge.apk"
