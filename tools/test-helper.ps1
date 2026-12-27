# Checks the input helper (Injector) on the real TV: built on its own, run as the shell user
# through this PC's adb, sent harmless commands only (no taps or arrows reach the screen).
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools\test-helper.ps1 [-Tv 192.168.100.34]
param([string]$Tv = '192.168.100.34')
$ErrorActionPreference = 'Continue'
$root = Split-Path $PSScriptRoot -Parent
$jdk = "$env:LOCALAPPDATA\Android\jdk17\bin"
$bt = "$env:LOCALAPPDATA\Android\Sdk\build-tools\34.0.0"
$jar = "$env:LOCALAPPDATA\Android\Sdk\platforms\android-34\android.jar"
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("lounge-helper-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force "$tmp\classes" | Out-Null
$bad = 0
function Check($name, $ok, $detail) {
    if (-not $ok) { $script:bad++ }
    Write-Output ($(if ($ok) { 'PASS  ' } else { 'FAIL  ' }) + $name + '  ' + $detail)
}
try {
    & "$jdk\javac.exe" -encoding UTF-8 -source 11 -target 11 -Xlint:-options -cp $jar -d "$tmp\classes" "$root\src\tv\lounge\home\Injector.java" 2>$null
    if ($LASTEXITCODE -ne 0) { Write-Output 'FAIL compile'; exit 1 }
    $env:PATH = "$jdk;$env:PATH"
    & "$bt\d8.bat" --min-api 26 --output $tmp (Get-ChildItem -Recurse "$tmp\classes" -Filter *.class).FullName
    if ($LASTEXITCODE -ne 0) { Write-Output 'FAIL dex'; exit 1 }
    & $adb -s "${Tv}:5555" push "$tmp\classes.dex" /data/local/tmp/lounge-helper-test.dex | Out-Null
    $cmds = "ping`nkey 0`nkey abc`nnonsense here`nwheel 1 1`nping`n"
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $out = $cmds | & $adb -s "${Tv}:5555" shell 'CLASSPATH=/data/local/tmp/lounge-helper-test.dex app_process /system/bin tv.lounge.home.Injector; echo "exit $?"'
    $ms = $sw.ElapsedMilliseconds
    & $adb -s "${Tv}:5555" shell rm -f /data/local/tmp/lounge-helper-test.dex | Out-Null
    $lines = @($out | ForEach-Object { "$_".Trim() } | Where-Object { $_ -ne '' })
    Write-Output ("helper said: " + ($lines -join ' | ') + "  ($ms ms)")
    Check 'ready' ($lines[0] -eq 'ready') $lines[0]
    Check 'ping' ($lines[1] -eq 'pong') $lines[1]
    Check 'keyInjected' ($lines[2] -eq 'ok') $lines[2]
    Check 'badNumber' ($lines[3] -eq 'bad') $lines[3]
    Check 'badCommand' ($lines[4] -eq 'bad') $lines[4]
    Check 'tooFewArgs' ($lines[5] -eq 'bad') $lines[5]
    Check 'stillAlive' ($lines[6] -eq 'pong') $lines[6]
    Check 'exitsOnEof' ($lines[7] -eq 'exit 0') $lines[7]
    if ($bad) { Write-Output "$bad failed"; exit 1 }
    Write-Output 'test-helper: all passed'
    exit 0
} finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
