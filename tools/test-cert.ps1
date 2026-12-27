# Checks the TV's own certificates (HomeCert, HomeKeys) on this PC with the desktop JDK, then with openssl.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools\test-cert.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = "$env:LOCALAPPDATA\Android\jdk17\bin"
$tmp = Join-Path ([IO.Path]::GetTempPath()) ("lounge-cert-" + [Guid]::NewGuid().ToString('N'))
$classes = Join-Path $tmp 'classes'
$work = Join-Path $tmp 'work'
New-Item -ItemType Directory -Force $classes, $work | Out-Null

$openssl = (Get-Command openssl -ErrorAction SilentlyContinue).Source
if (-not $openssl) {
    foreach ($p in @("$env:ProgramFiles\Git\ucrt64\bin\openssl.exe", "$env:ProgramFiles\Git\usr\bin\openssl.exe", "$env:ProgramFiles\Git\mingw64\bin\openssl.exe")) {
        if (Test-Path $p) { $openssl = $p; break }
    }
}
if (-not $openssl) { Write-Output 'FAIL openssl not found'; exit 1 }

try {
    & "$jdk\javac.exe" -encoding UTF-8 -d $classes "$root\src\tv\lounge\home\HomeCert.java" "$root\src\tv\lounge\home\HomeKeys.java" "$root\tools\CertTest.java"
    if ($LASTEXITCODE -ne 0) { Write-Output 'FAIL compile'; exit 1 }
    & "$jdk\java.exe" -cp $classes CertTest $work
    if ($LASTEXITCODE -ne 0) { exit 1 }
    $v = & $openssl verify -CAfile "$work\ca.pem" "$work\srv.pem" 2>&1
    Write-Output "openssl: $v"
    if ($LASTEXITCODE -ne 0 -or "$v" -notmatch 'srv\.pem: OK') { Write-Output 'FAIL openssl verify'; exit 1 }
    Write-Output 'test-cert: all passed'
    exit 0
} finally {
    Remove-Item -Recurse -Force $tmp -ErrorAction SilentlyContinue
}
