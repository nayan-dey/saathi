#!/usr/bin/env bash
# Runs on the cloud emulator. Installs the freshly built APK, walks the app through its
# made-up demo states (see Demo.kt) and saves a picture of each into shots/.
set -u
APK=app/build/outputs/apk/debug/app-debug.apk
PKG=com.yumelabs.saathi
mkdir -p shots

adb install -r "$APK"
adb logcat -c || true

shot() { sleep "${2:-2}"; adb exec-out screencap -p > "shots/$1.png"; }
demo() { adb shell am start -n "$PKG/.MainActivity" --es demo "$1" > /dev/null; }

adb shell cmd uimode night yes

# Before anything is allowed: the setup screen a new user lands on.
demo fresh;      shot 01-setup-new 5
adb shell input swipe 540 1900 540 500 400
shot 02-setup-new-lower

# Allow the microphone and switch phone control on, as the user would.
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS || true
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.ControlService"
adb shell settings put secure accessibility_enabled 1
sleep 3

demo setup;      shot 03-setup-done 3
demo idle;       shot 04-home-idle
demo error;      shot 05-home-error
demo listening;  shot 06-listening
demo speaking;   shot 07-speaking
demo acting;     shot 08-acting
# The floating button and the caption strip over another app.
adb shell input keyevent KEYCODE_HOME
shot 09-over-home 2

adb shell cmd uimode night no
demo idle;       shot 10-light-idle 3
demo acting;     shot 11-light-acting
demo setup;      shot 12-light-setup

adb logcat -d -s AndroidRuntime:E > shots/crash.txt || true
ls -la shots
