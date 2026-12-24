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

# ---- Taps under things that float over an app ----
# A touch lands on whatever is drawn on top. These steps put something over the Settings app and
# ask Plato's phone control (through adb, see ControlService.dump) to tap an item underneath.
# What the control saw goes to probe-*.txt and how each tap went to probe-log.txt.
probe() { adb shell dumpsys activity service "$PKG/.ControlService" "$@"; }
settings() { adb shell am start -W -a android.settings.SETTINGS > /dev/null; sleep "${1:-5}"; }

# 1. Plato's own stop button over an item of the list.
demo acting
settings
probe windows > shots/probe-1-own-button.txt
shot 13-own-button 1
probe tapcovered
shot 14-own-button-after 5
probe windows > shots/probe-2-own-button-after.txt

# 2. An incoming call, which stays on screen as a pop-up over the top of the app.
demo idle
adb shell am force-stop com.android.settings
settings
probe windows > shots/probe-3-nothing-on-top.txt
adb emu gsm call 5551234 || true
shot 15-call-popup 8
probe windows > shots/probe-4-call.txt
probe tree > shots/probe-4-call-tree.txt
# The page title is under the pop-up and is not a button, so this tap has nothing to press
# directly. The pop-up stays, so it should end as "blocked", not as a tap on the pop-up.
probe tap 218 194
sleep 10
# Scroll the list so that its buttons slide under the pop-up, then tap one of those.
adb shell input swipe 540 1700 540 1250 600
sleep 3
probe windows > shots/probe-5-call-scrolled.txt
shot 16-call-popup-scrolled 1
probe tapcovered
shot 17-call-popup-after 5
probe windows > shots/probe-6-call-after.txt
# Asked for by its own words, the pop-up itself is pressed: this declines the call.
probe taptext Decline
shot 17b-call-declined 5
probe windows > shots/probe-6b-call-declined.txt
adb emu gsm cancel 5551234 || true
sleep 3

# 3. A text message, which pops up for a few seconds and leaves by itself. The same tap on
# the page title should wait for it to go and then land.
adb shell am force-stop com.android.settings
settings
adb emu sms send 5551234 "Hello from the test" || true
sleep 3
probe windows > shots/probe-7-message.txt
probe tree > shots/probe-7-message-tree.txt
probe tap 218 194
shot 18-message-popup 1
shot 19-message-popup-after 9
probe windows > shots/probe-8-message-after.txt

adb logcat -d -s PlatoProbe:I > shots/probe-log.txt || true
adb logcat -d -s AndroidRuntime:E > shots/crash.txt || true
adb logcat -d | grep -A 14 "ANR in" > shots/frozen.txt || true
ls -la shots
