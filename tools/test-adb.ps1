# Checks Lounge's adb client (AdbClient) against the real TV, on this PC with the desktop JDK.
# Uses this PC's adb key, which the TV already trusts, so no approval box appears on the TV.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools\test-adb.ps1 [-Tv 192.168.100.34]
param([string]$Tv = '192.168.100.34')
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = "$env:LOCALAPPDATA\Android\jdk17\bin"
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("lounge-adb-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force $tmp | Out-Null
try {
    & "$jdk\javac.exe" -encoding UTF-8 -d $tmp "$root\src\tv\lounge\home\AdbClient.java" "$root\tools\AdbTest.java"
    if ($LASTEXITCODE -ne 0) { Write-Output 'FAIL compile'; exit 1 }
    & "$jdk\java.exe" -cp $tmp AdbTest $Tv "$env:USERPROFILE\.android"
    exit $LASTEXITCODE
} finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
