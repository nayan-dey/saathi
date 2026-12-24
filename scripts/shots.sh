#!/usr/bin/env bash
# Runs on the cloud emulator. Installs the freshly built APK, walks the app through its
# made-up demo states (see Demo.kt) and saves a picture of each into shots/.
set -u
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=com.yumelabs.saathi
mkdir -p shots

adb install -r "$APK"
adb logcat -c || true
adb shell cmd uimode night yes

shot() { sleep "${2:-3}"; adb exec-out screencap -p > "shots/$1.png"; }
demo() { adb shell am start -W -n "$PKG/.MainActivity" --es demo "$1" > /dev/null; }

# The emulator has no graphics card, so the first start takes many seconds. Nothing is tapped
# or swiped until the app has drawn itself; touching it earlier makes Android report it frozen.
demo fresh
for _ in $(seq 1 30); do
  adb shell dumpsys activity activities | grep -q "ResumedActivity.*$PKG" && break
  sleep 1
done
shot 01-setup-new 12
adb shell input swipe 540 1900 540 500 400
shot 02-setup-new-lower

# Allow the microphone and switch phone control on, as the user would.
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.ControlService"
adb shell settings put secure accessibility_enabled 1
sleep 4

demo setup;      shot 03-setup-done 4
# The steps for getting a key, unfolded. The activity is restarted so the setup screen starts fresh.
adb shell am force-stop "$PKG"
sleep 2
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.ControlService"
demo guide;      shot 03b-key-guide 8
adb shell input swipe 540 1700 540 900 400
shot 03c-key-guide-lower
demo idle;       shot 04-home-idle
demo error;      shot 05-home-error
demo listening;  shot 06-listening
demo speaking;   shot 07-speaking
demo acting;     shot 08-acting
# The floating button and the caption strip over another app. The line is sent again once the
# home screen is in front, because the caption is not drawn while Plato itself is showing.
adb shell input keyevent KEYCODE_HOME
sleep 3
adb shell am start -n "$PKG/.MainActivity" --es demo acting > /dev/null
adb shell input keyevent KEYCODE_HOME
shot 09-over-home 2

adb shell cmd uimode night no
sleep 6
demo idle;       shot 10-light-idle 5
demo acting;     shot 11-light-acting 5
demo setup;      shot 12-light-setup 4

adb logcat -d -s AndroidRuntime:E > shots/crash.txt || true
adb logcat -d | grep -A 14 "ANR in" > shots/frozen.txt || true
ls -la shots
