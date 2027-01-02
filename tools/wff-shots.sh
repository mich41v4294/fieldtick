#!/usr/bin/env bash
# Captures the raw README images of the three Watch Face Format watch faces from a Wear OS EMULATOR (WFF cannot
# be rendered in Robolectric). Output: docs/screenshots/emulator/watch_face_<face>{,_alarm}.png for every face flavour,
# which tools/readme-composer frames into docs/screenshots/readme/ (./gradlew readmeScreenshots).
#
#   ./gradlew :wear:assembleDebug :wear-watchface:assembleDebug
#   tools/wff-shots.sh emulator-5556
#
# Extra variants (for example watch_face_classic_night.png, a face with the Night theme) are captured by hand the same way
# and picked up by the README generator when the file exists.
#
# The serial is REQUIRED on purpose: never run this against a real watch (it installs and sets watch faces).
set -euo pipefail
serial="${1:?usage: tools/wff-shots.sh <adb-serial of a Wear OS emulator, e.g. emulator-5556>}"
case "$serial" in emulator-*) ;; *) echo "refusing: $serial is not an emulator" >&2; exit 1 ;; esac
root="$(cd "$(dirname "$0")/.." && pwd)"
out="$root/docs/screenshots/emulator"
adb_() { adb -s "$serial" "$@"; }
demo() { adb_ shell am broadcast -n app.fieldtick/app.fieldtick.wear.debug.DemoFeedReceiver -a app.fieldtick.wear.debug.DEMO "$@" >/dev/null; }
mkdir -p "$out"

adb_ install -r -g "$root/wear/build/outputs/apk/debug/wear-debug.apk" >/dev/null
for face in analog digital classic minimal tactical; do
  adb_ uninstall "app.fieldtick.watchfacepush.$face" >/dev/null 2>&1 || true   # fresh face = default style
  adb_ install -r -g "$root/wear-watchface/build/outputs/apk/$face/debug/wear-watchface-$face-debug.apk" >/dev/null
done

shot() { # <face> <name>
  adb_ shell am broadcast -a com.google.android.wearable.app.DEBUG_SURFACE --es operation set-watchface \
    --es watchFaceId "app.fieldtick.watchfacepush.$1" >/dev/null
  sleep 6
  # HOME toggles between the watch face and the app launcher: press until the face (SysUiActivity) has focus.
  for _ in 1 2 3 4; do
    if adb_ shell dumpsys window | grep mCurrentFocus | grep -q "SysUiActivity"; then break; fi
    adb_ shell input keyevent KEYCODE_HOME; sleep 2
  done
  adb_ exec-out screencap -p > "$out/$2.png"
}

demo --es cmd frame --ef dose 0.42 --ef cps 33 --ef ratio 1.6 --ei alarm 0 --ef sessionDose 0.84
sleep 4
for face in analog digital classic minimal tactical; do shot "$face" "watch_face_$face"; done
demo --es cmd frame --ef dose 9.5 --ef cps 800 --ef ratio 20 --ei alarm 2 --ef sessionDose 0.84
sleep 4
for face in analog digital classic minimal tactical; do shot "$face" "watch_face_${face}_alarm"; done
demo --es cmd silent
echo "captured to $out"
