# Installs Lounge on a TV and turns on its Home button handler.
# Usage: powershell -ExecutionPolicy Bypass -File install.ps1 -Tv <tv-ip>
param([Parameter(Mandatory = $true)][string]$Tv)
$ErrorActionPreference = 'Stop'
$adb = "$env:LOCALAPPDATA\Android\platform-tools\adb.exe"
$s = if ($Tv -match ':') { $Tv } else { "${Tv}:5555" }
$pkg = 'tv.lounge.home'
$service = "$pkg/$pkg.KeyService"

& $adb connect $s | Out-Null
# Installing closes Lounge, and the app behind it (often Spotify) comes to the front.
# Note whether Lounge was on screen, to put it back at the end.
# (grep reads everything: an early exit makes dumpsys complain, which stops this script.)
$wasHome = [bool]((& $adb -s $s shell "dumpsys activity activities | grep mResumedActivity") -match 'tv\.lounge\.home')
& $adb -s $s install -r "$PSScriptRoot\build\lounge.apk"
if ($LASTEXITCODE -ne 0) { throw 'install failed' }

# Compile Home ahead of time: it opens in about 0.8 s instead of 1.2 s on this TV.
# This force-stops the app, and Android then switches off its accessibility service,
# so it must run BEFORE the Home button handler is turned on below.
& $adb -s $s shell cmd package compile -m speed -f $pkg | Out-Null
# Lets Lounge switch its Home button handler back on by itself if Android turns it off
# (it does that whenever the app is force-stopped).
& $adb -s $s shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS

# Add our Home button handler to the enabled accessibility services, keeping the TV's own.
$current = (& $adb -s $s shell settings get secure enabled_accessibility_services).Trim()
$list = @($current -split ':' | Where-Object { $_ -and $_ -ne 'null' -and $_ -ne $service }) + $service
& $adb -s $s shell settings put secure enabled_accessibility_services ($list -join ':')
& $adb -s $s shell settings put secure accessibility_enabled 1

# Make Lounge the default home screen. The stock launcher stays enabled as a safety net.
& $adb -s $s shell cmd package set-home-activity "$pkg/.HomeActivity"
# Slideshow "Now playing" card: Android shares what is playing only with an allowed listener.
& $adb -s $s shell cmd notification allow_listener "$pkg/$pkg.MediaListener"
# Wi-Fi icon: Android shows the network's name only to apps with location access.
& $adb -s $s shell pm grant $pkg android.permission.ACCESS_FINE_LOCATION
# Control Centre, Pair a remote: finding and pairing Bluetooth remotes.
& $adb -s $s shell pm grant $pkg android.permission.BLUETOOTH_SCAN
& $adb -s $s shell pm grant $pkg android.permission.BLUETOOTH_CONNECT
if ($wasHome) { & $adb -s $s shell am start -n "$pkg/.HomeActivity" | Out-Null }
"Accessibility: " + (& $adb -s $s shell settings get secure enabled_accessibility_services)
"Home: " + (& $adb -s $s shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | Select-Object -Last 1)
