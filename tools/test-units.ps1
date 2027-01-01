# Checks Lounge's plain-Java parts on this PC with the desktop JDK:
#   AutoResume (starting music again after the internet comes back), Shrink (the cover's area-average shrink)
#   and GlassMath (how milky, or over a dark photo how smoky, the day glass must be to keep its words readable),
#   and Holidays (the greeting for each special day of any year).
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File tools\test-units.ps1
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$jdk = "$env:LOCALAPPDATA\Android\jdk17\bin"
$classes = Join-Path ([IO.Path]::GetTempPath()) ("lounge-units-" + [Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force $classes | Out-Null
try {
    & "$jdk\javac.exe" -encoding UTF-8 -d $classes `
        "$root\src\tv\lounge\home\AutoResume.java" "$root\tools\AutoResumeTest.java" `
        "$root\src\tv\lounge\home\Shrink.java" "$root\tools\ShrinkTest.java" `
        "$root\src\tv\lounge\home\GlassMath.java" "$root\tools\GlassTest.java" `
        "$root\src\tv\lounge\home\Holidays.java" "$root\tools\HolidaysTest.java"
    if ($LASTEXITCODE -ne 0) { Write-Output 'FAIL compile'; exit 1 }
    $failed = 0
    # Side by side: no test needs another's result. Each one's output is shown in turn.
    $runs = foreach ($t in 'AutoResumeTest', 'ShrinkTest', 'GlassTest', 'HolidaysTest') {
        $p = Start-Process "$jdk\java.exe" -ArgumentList '-cp', "`"$classes`"", "tv.lounge.home.$t" -NoNewWindow -PassThru `
            -RedirectStandardOutput "$classes\$t.out" -RedirectStandardError "$classes\$t.err"
        $null = $p.Handle # without this, Windows PowerShell loses the exit code
        [pscustomobject]@{ Name = $t; Process = $p }
    }
    foreach ($r in $runs) {
        $r.Process.WaitForExit()
        Get-Content "$classes\$($r.Name).out", "$classes\$($r.Name).err"
        if ($r.Process.ExitCode -ne 0) { Write-Output "FAIL $($r.Name)"; $failed++ }
    }
    if ($failed -gt 0) { Write-Output "test-units: $failed test file(s) failed"; exit 1 }
    Write-Output 'test-units: all passed'
    exit 0
} finally {
    Remove-Item -Recurse -Force $classes -ErrorAction SilentlyContinue
}
