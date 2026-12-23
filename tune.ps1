# TV-wide speed and background settings that are not part of Lounge itself.
# Usage: powershell -ExecutionPolicy Bypass -File tune.ps1 -Tv <tv-ip> [-KeepAlive com.spotify.tv.android] [-Animation 0.5]
# Undo:  tune.ps1 -Tv <ip> -Undo   (animations back to 1, keep-alive removed for the listed apps)
param(
  [Parameter(Mandatory = $true)][string]$Tv,
  [string[]]$KeepAlive = @('com.spotify.tv.android'),
  [double]$Animation = 0.5,
  [switch]$Undo
)
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"
$s = if ($Tv -match ':') { $Tv } else { "${Tv}:5555" }
& $adb connect $s | Out-Null
function Sh([string]$c) { (& $adb -s $s shell $c 2>&1) -join ' ' }
$installed = Sh 'pm list packages'

# Apps that should keep running (music) after Home is pressed. Doze allowlist, active
# standby bucket, background running allowed. Apps not installed are skipped.
foreach ($p in $KeepAlive) {
  if ($installed -notmatch [regex]::Escape("package:$p")) { "skip $p (not installed)"; continue }
  if ($Undo) {
    Sh "cmd deviceidle whitelist -$p" | Out-Null
    Sh "cmd appops set $p RUN_ANY_IN_BACKGROUND default" | Out-Null
    "keep-alive removed: $p"
  } else {
    Sh "cmd deviceidle whitelist +$p" | Out-Null
    Sh "am set-standby-bucket $p active" | Out-Null
    Sh "cmd appops set $p RUN_ANY_IN_BACKGROUND allow" | Out-Null
    "keep-alive: $p  bucket=$(Sh "am get-standby-bucket $p")"
  }
}

# Animation speed for the whole TV. Lounge's own durations allow for 0.5.
$scale = if ($Undo) { 1 } else { $Animation }
foreach ($k in 'window_animation_scale', 'transition_animation_scale', 'animator_duration_scale') {
  Sh "settings put global $k $scale" | Out-Null
}
"animations: $scale"

# Compile the everyday apps ahead of time. This force-stops each one, so never include
# tv.lounge.home here: install.ps1 compiles Lounge before turning its Home handler on.
if (-not $Undo) {
  foreach ($p in 'org.smarttube.stable', 'com.spotify.tv.android', 'com.amazon.amazonvideo.livingroom',
                 'com.phlox.tvwebbrowser.gecko', 'com.android.vending') {
    if ($installed -match [regex]::Escape("package:$p")) { "compile $p : $(Sh "cmd package compile -m speed-profile -f $p")" }
  }
}
