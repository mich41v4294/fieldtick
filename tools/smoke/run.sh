#!/usr/bin/env bash
# Runs the instrumented smoke suite (annotation app.fieldtick.smoke.Smoke, app/src/androidTest/.../smoke) on one
# emulator/device and collects the evidence. Used by .github/workflows/smoke.yml; also fine locally:
#   tools/smoke/run.sh emulator-5554 app/build/outputs/apk/debug/app-debug.apk \
#       app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk out
# Exit status: 0 = every test passed, 1 = a test failed, 2 = usage error. `am instrument` itself always exits 0,
# so the result is read from its output. The serial is mandatory: never fall back to "whatever adb finds".
set -u
[ "$#" -eq 4 ] || { echo "usage: $0 <adb-serial> <app.apk> <test.apk> <output-dir>" >&2; exit 2; }
SERIAL="$1"; APK="$2"; TEST_APK="$3"; OUT="$4"
adb() { command adb -s "$SERIAL" "$@"; }
mkdir -p "$OUT"

# Let a freshly booted CI emulator settle (the launcher, Play services and System UI ANR while it is still starting).
adb wait-for-device
for _ in $(seq 1 90); do
    [ "$(adb shell getprop sys.boot_completed | tr -d '\r')" = "1" ] && break
    sleep 2
done
adb shell settings put global hide_error_dialogs 1   # no "isn't responding" dialog over the app under test
adb shell am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS >/dev/null 2>&1 || true
# Background package updates of the emulator image's Google apps (and the keyboard-layout reconfiguration they cause)
# made the system recreate the app's activity during the first test. Keep the image still: no store, no verifier.
adb shell pm disable-user --user 0 com.android.vending >/dev/null 2>&1 || true
adb shell settings put global package_verifier_enable 0 >/dev/null 2>&1 || true
adb shell settings put global verifier_verify_adb_installs 0 >/dev/null 2>&1 || true
sleep 20

# The emulator comes from a cached snapshot that may still hold a build signed with another runner's debug key:
# remove it first, or the install fails with INSTALL_FAILED_UPDATE_INCOMPATIBLE.
adb uninstall app.fieldtick >/dev/null 2>&1 || true
adb uninstall app.fieldtick.test >/dev/null 2>&1 || true
adb install -r -t -g "$APK" >/dev/null || exit 2
adb install -r -t -g "$TEST_APK" >/dev/null || exit 2
adb shell pm clear app.fieldtick >/dev/null   # fresh first run: the onboarding test needs it
adb shell rm -rf /data/local/tmp/smoke
adb logcat -c
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb shell svc power stayon true
adb shell settings put global window_animation_scale 0
adb shell settings put global transition_animation_scale 0
adb shell settings put global animator_duration_scale 0
adb shell settings put system font_scale 1.0
# The simulator raises hotspot alarms: a heads-up notification would cover the screen under test and eat swipes.
adb shell settings put global heads_up_notifications_enabled 0

adb shell am instrument -w -e annotation app.fieldtick.smoke.Smoke \
    app.fieldtick.test/androidx.test.runner.AndroidJUnitRunner | tee "$OUT/instrument.txt"

adb shell settings put global heads_up_notifications_enabled 1
adb shell settings put global hide_error_dialogs 0
adb logcat -d -v time > "$OUT/logcat.txt" || true
adb pull /data/local/tmp/smoke "$OUT/screenshots" >/dev/null 2>&1 || true
adb exec-out screencap -p > "$OUT/final-screen.png" 2>/dev/null || true

if grep -q "^OK (" "$OUT/instrument.txt"; then
    echo "smoke: all tests passed"
    exit 0
fi
echo "smoke: FAILED (see $OUT/instrument.txt)" >&2
exit 1
