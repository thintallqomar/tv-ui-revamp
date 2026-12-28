# Removes preinstalled junk for the TV's user (reversible) and store-pushed apps.
# Usage:   powershell -ExecutionPolicy Bypass -File debloat.ps1 -Tv <tv-ip>
# Restore: powershell -ExecutionPolicy Bypass -File debloat.ps1 -Tv <tv-ip> -Restore
param([Parameter(Mandatory = $true)][string]$Tv, [switch]$Restore)
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"
$s = if ($Tv -match ':') { $Tv } else { "${Tv}:5555" }

$junk = @(
  'com.stark.store',                 # third-party app store that pushes apps
  'com.stark.bytelloremoteserver',   # phone-remote server listening on the network
  'com.seraphic.openinet.cvte',      # preinstalled browser
  'com.tcl.browser',                 # BrowseHere, pushed by the store
  'com.tubitv',                      # pushed by the store
  'com.cvte.tv.weather',
  # com.cvte.tv.steward (TV Assistant, the cleaner) is kept since 28 Dec 2026, at the owner's
  # request, with its automatic parts switched off as root (adb root; pm disable --user 0 ...;
  # adb unroot): .optimizeRegularly.broadcast.SchedulerBroadcast (optimises at start-up and
  # screen-on, force-stopping apps, Lounge included), com.cvte.myou.update.DownLoadService and
  # com.cvte.myou.update.ui.UpdateDialogActivity (its self-updater). Its App info screen
  # (com.cvte.tv.permission.ui.AppPermissionActivity) stays on: nothing else on this TV opens
  # App info, so it is what Lounge's App info shows (an app's permissions).
  'com.cvte.tv.pictorial',           # ad wallpapers
  'com.google.android.youtube.tv'    # refuses to run on this uncertified TV; SmartTube replaces it
)

& $adb connect $s | Out-Null
foreach ($p in $junk) {
  if ($Restore) {
    $r = & $adb -s $s shell cmd package install-existing $p 2>&1
  } else {
    & $adb -s $s shell am force-stop $p 2>&1 | Out-Null
    $r = & $adb -s $s shell pm uninstall -k --user 0 $p 2>&1
  }
  "{0,-32} {1}" -f $p, ($r -join ' ')
}
