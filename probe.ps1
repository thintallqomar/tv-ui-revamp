# Looks at a TV over ADB and reports whether Lounge fits it. Changes nothing.
# Usage: powershell -ExecutionPolicy Bypass -File probe.ps1 -Tv <tv-ip>
param([Parameter(Mandatory = $true)][string]$Tv)
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"
$s = if ($Tv -match ':') { $Tv } else { "${Tv}:5555" }

& $adb connect $s | Out-Null
$o = & $adb -s $s shell echo ok 2>$null
if ($o -notmatch 'ok') { throw "No ADB on $s. Turn on debugging on the TV first (see the skill's Connect step)." }

function Sh([string]$c) { (& $adb -s $s shell $c 2>$null) -join "`n" }

$sdk     = [int](Sh 'getprop ro.build.version.sdk')
$abi     = Sh 'getprop ro.product.cpu.abi'
$model   = Sh 'getprop ro.product.model'
$brand   = Sh 'getprop ro.product.brand'
$board   = Sh 'getprop ro.board.platform'
$build   = Sh 'getprop ro.build.type'
$ram     = Sh "grep MemTotal /proc/meminfo"
$homes   = Sh 'cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.HOME'
$current = Sh 'cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1'
$a11y    = Sh 'settings get secure enabled_accessibility_services'
$tcp     = Sh 'getprop persist.adb.tcp.port'
# Filter on this side: quotes inside adb shell strings do not survive PowerShell.
$pkgs    = (Sh 'pm list packages') -split "`n"
$cvte    = ($pkgs | Where-Object { $_ -match 'com\.cvte\.tv\.launcher\.saturn$|com\.cvte\.tv\.setting$|com\.hisilicon\.rmservice$' }) -join "`n"
$libs    = Sh 'ls /system/framework /system_ext/framework /vendor/framework'
if ($libs -match 'cvte') { $cvte += "`n(firmware TV library present: " + (($libs -split "\s+" | Where-Object { $_ -match 'cvte' }) -join ', ') + ")" }
$kl      = (Sh 'cat /system/usr/keylayout/*.kl /vendor/usr/keylayout/*.kl') -split "`n"
$keys    = ($kl | Where-Object { $_ -match 'KEY_SOURCE|TV_INPUT|KEY_TVSETUP' } | ForEach-Object { $_.Trim() } | Sort-Object -Unique | Select-Object -First 8) -join "`n"
$gpu     = Sh 'dumpsys SurfaceFlinger | grep -m1 GLES'

"Model:      $brand $model  (board $board, $build build)"
"Android:    API $sdk   ABI: $abi"
"Memory:     $ram"
"GPU:        $gpu"
"Home apps:`n$homes"
"Default home: $current"
"Accessibility services on: $a11y"
"Network ADB port kept: $(if ($tcp) { $tcp } else { 'not set (ADB may need re-enabling after a restart)' })"
"CVTE / HiSilicon parts found:`n$cvte"
"Remote keys in key layouts:`n$keys"
""
# Verdict
$ok = @(); $warn = @()
if ($sdk -ge 26) { $ok += "Android API $sdk (needs 26+)" } else { $warn += "Android API $sdk is below 26: Lounge will not install" }
if ($abi -match 'armeabi|arm64|x86') { $ok += "ABI $abi (Lounge is pure Java, any ABI works)" }
if ($cvte -match 'saturn') { $ok += 'CVTE stock launcher (saturn) present: KeyService constants match' }
else { $warn += 'No CVTE saturn launcher: set STOCK_LAUNCHER / STOCK_HOME_CLASS in KeyService.java to this TV''s stock home (see Home apps above)' }
if ($cvte -match 'com.cvte.tv.setting') { $ok += 'CVTE input screen (com.cvte.tv.setting) present: power-on and leak guards match' }
else { $warn += 'No com.cvte.tv.setting: find the firmware''s input activity (logcat while pressing Sources) and set STOCK_TV in KeyService.java' }
if ($cvte -match 'rmservice') { $warn += 'HiSilicon RAM manager present: background apps (music) may be killed; use tune.ps1 -KeepAlive <pkg>' }
if ($sdk -ge 31) { $warn += 'Android 12+: force-stopping Lounge turns its Home handler off (v4.7+ repairs it when Home opens). Never test with am force-stop.' }
"Fits:"; $ok | ForEach-Object { "  + $_" }
"Check:"; $warn | ForEach-Object { "  ! $_" }
