#!/usr/bin/env bash
# Records the Google Play foreground-service declaration videos on ONE emulator/device.
#
#   tools/fgs-videos/record.sh <adb-serial> <phone|wear> [output-dir] [demo-name ...]
#
# The serial is REQUIRED and every adb call uses `adb -s <serial>`: a bare adb (which would pick any attached
# phone) is never used. Prerequisites: the debug APK and the androidTest APK of the module are installed
# (see .github/workflows/fgs-videos.yml or tools/fgs-videos/README.md).
#
# Demos (instrumented tests annotated @DemoVideo, see app/src/androidTest and wear/src/androidTest):
#   phone: connected-device (FGS connectedDevice), location (FGS location), microphone (FGS microphone)
#   wear:  watch-guard (FGS specialUse)
# Output: <output-dir>/<target>-<demo>.mp4 (default ./fgs-videos-out).
set -u

if [ "$#" -lt 2 ]; then
  sed -n '2,13p' "$0" | sed 's/^# \{0,1\}//'
  echo "error: <adb-serial> and <phone|wear> are required" >&2
  exit 2
fi
SERIAL="$1"; TARGET="$2"; OUT="${3:-./fgs-videos-out}"; shift 2; shift $(( $# > 0 ? 1 : 0 )) # drop target, serial, output dir
ONLY=("$@")
case "$TARGET" in phone|wear) ;; *) echo "error: target must be phone or wear" >&2; exit 2;; esac
case "$SERIAL" in ""|-*) echo "error: invalid serial '$SERIAL'" >&2; exit 2;; esac

A() { adb -s "$SERIAL" "$@"; }
APP=app.fieldtick
RUNNER="$APP.test/androidx.test.runner.AndroidJUnitRunner"
mkdir -p "$OUT"

# name | test class | permissions to grant | permissions to revoke
if [ "$TARGET" = phone ]; then
  PKG_PREFIX=app.fieldtick.demo
  DEMOS=(
    "connected-device|ConnectedDeviceDemo|android.permission.POST_NOTIFICATIONS|android.permission.RECORD_AUDIO android.permission.ACCESS_FINE_LOCATION android.permission.ACCESS_COARSE_LOCATION"
    "location|LocationDemo|android.permission.POST_NOTIFICATIONS android.permission.ACCESS_FINE_LOCATION android.permission.ACCESS_COARSE_LOCATION|android.permission.RECORD_AUDIO"
    "microphone|MicrophoneDemo|android.permission.POST_NOTIFICATIONS|android.permission.RECORD_AUDIO"
  )
else
  PKG_PREFIX=app.fieldtick.wear.demo
  DEMOS=(
    "watch-guard|WatchGuardDemo|android.permission.POST_NOTIFICATIONS|"
  )
fi

wait_ready() {
  A wait-for-device
  until [ "$(A shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; do sleep 2; done
  A shell input keyevent KEYCODE_WAKEUP
  A shell wm dismiss-keyguard 2>/dev/null || true
  A shell settings put global window_animation_scale 1
  A shell settings put system screen_off_timeout 1800000
}

rc=0
wait_ready
for entry in "${DEMOS[@]}"; do
  IFS='|' read -r name cls grant revoke <<<"$entry"
  if [ "${#ONLY[@]}" -gt 0 ] && ! printf '%s\n' "${ONLY[@]}" | grep -qx "$name"; then continue; fi
  echo "=== $TARGET/$name ==="
  remote="/sdcard/fgs-$TARGET-$name.mp4"
  A shell rm -f "$remote"
  # Fresh first run for a reviewer-like journey.
  A shell pm clear "$APP" >/dev/null
  for p in $grant; do A shell pm grant "$APP" "$p" || echo "warn: grant $p failed"; done
  for p in $revoke; do A shell pm revoke "$APP" "$p" 2>/dev/null || true; done
  A shell input keyevent KEYCODE_HOME
  sleep 2

  A shell "screenrecord --bit-rate 6000000 --time-limit 120 $remote" &
  rec_pid=$!
  sleep 3
  log="$OUT/$TARGET-$name.instrument.log"
  A shell am instrument -w -r -e class "$PKG_PREFIX.$cls" -e annotation "$PKG_PREFIX.DemoVideo" "$RUNNER" | tee "$log"
  # Raw instrumentation output: status code 0 = test passed, -1 error, -2 failure.
  if grep -qE "^INSTRUMENTATION_STATUS_CODE: -[0-9]" "$log" || ! grep -q "^INSTRUMENTATION_STATUS_CODE: 0" "$log"; then
    echo "demo $name FAILED (see $log)" >&2; rc=1
  fi
  sleep 2
  A shell "pkill -2 screenrecord || kill -2 \$(pidof screenrecord)" 2>/dev/null || true
  wait "$rec_pid" 2>/dev/null || true
  sleep 2 # let the muxer finalise the file
  A pull "$remote" "$OUT/$TARGET-$name.mp4" || { echo "pull failed for $name" >&2; rc=1; }
  A shell rm -f "$remote"
  A shell am force-stop "$APP"
done
ls -l "$OUT"
exit $rc
