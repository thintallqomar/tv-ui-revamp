# Checks Lounge and its phone remote on a real TV.
# Default: read-only, safe while someone is watching.
#   powershell -ExecutionPolicy Bypass -File tools\test-tv.ps1 -Tv <ip> -Code <4 digits>
# -Full also presses keys, changes the volume, pauses music, switches to HDMI 1 and back, and
# locks this PC out for a minute. It refuses to start while the TV is in use, unless -Force.
param([Parameter(Mandatory)][string]$Tv, [Parameter(Mandatory)][ValidatePattern('^\d{4}$')][string]$Code,
      [switch]$Full, [switch]$Force)
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"; $s = "${Tv}:5555"; $b = "https://${Tv}:8766"
# The remote is HTTPS with the TV's own certificate. Trust exactly that home CA (downloaded from the
# setup port) for these requests, nothing more: no Windows store change, no check switched off.
Add-Type -TypeDefinition @"
using System.Net; using System.Net.Security; using System.Security.Cryptography.X509Certificates;
public static class LoungeTrust {
  public static X509Certificate2 Ca;
  public static bool Check(object s, X509Certificate cert, X509Chain chain, SslPolicyErrors e) {
    if ((e & SslPolicyErrors.RemoteCertificateNameMismatch) != 0 || (e & SslPolicyErrors.RemoteCertificateNotAvailable) != 0) return false;
    var c = new X509Chain();
    c.ChainPolicy.RevocationMode = X509RevocationMode.NoCheck;
    c.ChainPolicy.VerificationFlags = X509VerificationFlags.AllowUnknownCertificateAuthority;
    c.ChainPolicy.ExtraStore.Add(Ca);
    if (!c.Build(new X509Certificate2(cert))) return false;
    return c.ChainElements[c.ChainElements.Count - 1].Certificate.Thumbprint == Ca.Thumbprint;
  }
  public static void Use() { ServicePointManager.ServerCertificateValidationCallback = Check; }
}
"@
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
try { [LoungeTrust]::Ca = New-Object Security.Cryptography.X509Certificates.X509Certificate2(,(Invoke-WebRequest -UseBasicParsing "http://${Tv}:8765/ca.crt" -TimeoutSec 8).Content) }
catch { "Could not get the TV's home certificate from http://${Tv}:8765/ca.crt"; exit 2 }
[LoungeTrust]::Use()
$script:pass = 0; $script:fail = 0
function Test-That($name, $ok, $detail) { if ($ok) { $script:pass++; "PASS  $name  $detail" } else { $script:fail++; "FAIL  $name  $detail" } }
function Send-Api($q) { try { (Invoke-WebRequest -UseBasicParsing -Method Post "$b/api/$q&code=$Code" -TimeoutSec 8).Content | ConvertFrom-Json } catch { $null } }
function Get-Page($p) { try { Invoke-WebRequest -UseBasicParsing "$b$p" -TimeoutSec 8 } catch { $_.Exception.Response } }
function Read-Json($p) { (Invoke-WebRequest -UseBasicParsing "$b$p" -TimeoutSec 10).Content | ConvertFrom-Json }
function Get-State { Read-Json "/api/state?code=$Code" }
function Get-Top { "$(& $adb -s $s shell 'dumpsys activity activities | grep mResumedActivity')" }
function Get-Position {
  $l = & $adb -s $s shell dumpsys media_session | Select-String 'state=PlaybackState \{state=3' | Select-Object -First 1
  if ("$l" -match 'position=(\d+).*updated=(\d+)') {
    $up = [double]((& $adb -s $s shell cat /proc/uptime) -split ' ')[0] * 1000
    [int](([long]$matches[1] + ($up - [long]$matches[2])) / 1000)
  }
}
# Phones that used the remote in about the last minute (this PC left out).
function Get-Phones {
  $mine = @((Get-NetIPAddress -AddressFamily IPv4).IPAddress)
  & $adb -s $s shell cat /proc/net/tcp /proc/net/tcp6 | ForEach-Object {
    $f = "$_".Trim() -split '\s+'
    if ($f.Count -gt 3 -and $f[1] -match ':223D$' -and $f[3] -ne '0A') {
      $h = $f[2].Split(':')[0]; $h = $h.Substring($h.Length - 8)
      (6, 4, 2, 0 | ForEach-Object { [Convert]::ToByte($h.Substring($_, 2), 16) }) -join '.'
    }
  } | Sort-Object -Unique | Where-Object { $mine -notcontains $_ }
}

& $adb connect $s | Out-Null
try { $st = Get-State } catch { "The TV's remote did not answer at $b. Is the TV on, and the code right?"; exit 2 }

# ---- read-only
foreach ($p in '/', '/icon.png', '/font.ttf', '/manifest.webmanifest') { $r = Get-Page $p; Test-That "GET $p" ([int]$r.StatusCode -eq 200) ([int]$r.StatusCode) }
$page = (Get-Page '/').Content
Test-That 'page is the current build' ($page -match 'name-note' -and $page -match 'tapPtr') ''
Test-That 'remote service running' ($st.remote) "home=$($st.home)"
$apps = Read-Json "/api/apps?code=$Code"; Test-That 'apps list' ($apps.Count -gt 3) "$($apps.Count) apps"
Test-That 'app icon' ([int](Get-Page "/api/icon?pkg=$($apps[0].pkg)&code=$Code").StatusCode -eq 200) $apps[0].pkg
$inp = Read-Json "/api/inputs?code=$Code"; Test-That 'inputs list' ($inp.Count -gt 0) (($inp | ForEach-Object name) -join ', ')
Test-That 'manifest carries a right code' ((Invoke-RestMethod "$b/manifest.webmanifest?code=$Code" -TimeoutSec 8 | Out-String) -match "code=$Code") ''
Test-That 'KeyService enabled' ("$(& $adb -s $s shell settings get secure enabled_accessibility_services)" -match 'tv\.lounge\.home') ''
Test-That 'no Lounge crash logged' (-not (& $adb -s $s logcat -d -b crash | Select-String 'tv\.lounge')) ''
$idle = 1..6 | ForEach-Object { $t = New-Object Net.Sockets.TcpClient; $t.Connect($Tv, 8766); $t }
$sw = [Diagnostics.Stopwatch]::StartNew(); $ok = $null -ne (Get-State)
Test-That 'served while 6 idle sockets open' $ok "$([int]$sw.ElapsedMilliseconds) ms"
$idle | ForEach-Object { $_.Close() }

if (-not $Full) { "`n$pass passed, $fail failed (read-only checks; add -Full for keys, volume, media and inputs)"; exit [int]($fail -gt 0) }

# ---- interferes with the TV
$busy = @()
if ((Get-Top) -notmatch 'tv\.lounge\.home/\.HomeActivity') { $busy += 'another app or input is on screen' }
if ($st.media.playing) { $busy += 'something is playing' }
$phones = @(Get-Phones); if ($phones) { $busy += 'a phone is using the remote' }
if ($busy -and -not $Force) { "`nStopped before the tests that interfere: $($busy -join '; '). Ask first, then use -Force."; "$pass passed, $fail failed"; exit 3 }

Test-That 'key right' ((Send-Api 'key?k=right').ok) ''; Start-Sleep -Milliseconds 600
Test-That 'key left' ((Send-Api 'key?k=left').ok) ''; Start-Sleep -Milliseconds 600
Test-That 'pointer moves' ((Send-Api 'pointer?dx=10&dy=10').ok) ''
$v0 = (Get-State).volume.level
Test-That 'volume down' ((Send-Api 'volume?a=down').ok) ''; Start-Sleep -Milliseconds 600
Test-That 'volume up' ((Send-Api 'volume?a=up').ok) "level $((Get-State).volume.level) (was $v0)"
$m0 = (Get-State).volume.muted
Test-That 'mute toggles' ((Send-Api 'volume?a=mute').ok -and (Get-State).volume.muted -ne $m0) ''; Start-Sleep -Milliseconds 500
Test-That 'mute put back' ((Send-Api 'volume?a=mute').ok -and (Get-State).volume.muted -eq $m0) ''
if ((Get-State).media.playing) {
  Test-That 'pause' ((Send-Api 'media?a=toggle').ok) ''; Start-Sleep -Milliseconds 1500; Test-That 'paused' (-not (Get-State).media.playing) ''
  Test-That 'play' ((Send-Api 'media?a=toggle').ok) ''; Start-Sleep -Milliseconds 1500; Test-That 'playing' ((Get-State).media.playing) ''
  Start-Sleep 12; $p0 = Get-Position
  [void](Send-Api 'media?a=fwd10'); Start-Sleep 1; $p1 = Get-Position
  Test-That 'forward 10 s from the live position' ($p1 -ge $p0 + 8 -and $p1 -le $p0 + 13) "$p0 -> $p1 s"
  [void](Send-Api 'media?a=back10'); Start-Sleep 1; $p2 = Get-Position
  Test-That 'back 10 s from the live position' ($p2 -ge $p1 - 11 -and $p2 -le $p1 - 7) "$p1 -> $p2 s"
} else { 'SKIP  media (nothing playing)' }
$h1 = $inp | Where-Object name -eq 'HDMI 1' | Select-Object -First 1
if ($h1) {
  Test-That 'switch to HDMI 1' ((Send-Api "input?id=$($h1.id)").ok) ''; Start-Sleep 3; Test-That 'input screen open' ((Get-Top) -match 'TvActivity') ''
  Test-That 'home from input' ((Send-Api 'key?k=home').ok) ''; Start-Sleep 3; Test-That 'back on Lounge' ((Get-Top) -match 'HomeActivity') ''
} else { 'SKIP  input switch (no HDMI 1)' }
Test-That 'launch refuses an unknown app' (-not (Send-Api 'launch?pkg=com.example.none').ok) ''
$look0 = (Read-Json "/settings?code=$Code").look; $refused = $false
try { Invoke-WebRequest -UseBasicParsing -Method Post "$b/settings?look=dark&minutes=7&code=$Code" -TimeoutSec 8 | Out-Null } catch { $refused = ([int]$_.Exception.Response.StatusCode -eq 400) }
Test-That 'bad settings rejected whole' ($refused -and (Read-Json "/settings?code=$Code").look -eq $look0) "look stays $look0"
$wrong = if ($Code -eq '0000') { '1111' } else { '0000' }
1..10 | ForEach-Object { try { Invoke-WebRequest -UseBasicParsing "$b/api/state?code=$wrong" -TimeoutSec 5 | Out-Null } catch {} }
$locked = $false; try { [void](Get-State) } catch { $locked = ([int]$_.Exception.Response.StatusCode -eq 429) }
Test-That 'locked after 10 wrong codes' $locked ''
'waiting out the 1-minute lock...'; Start-Sleep 62
$back = $false; try { $back = $null -ne (Get-State) } catch {}
Test-That 'unlocked after a minute' $back ''
Test-That 'still on Lounge' ((Get-Top) -match 'HomeActivity') ''
"`n$pass passed, $fail failed"; exit [int]($fail -gt 0)
