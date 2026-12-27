#!/usr/bin/env bash
# CI wrapper (android-emulator-runner runs it once the emulator is up): installs the debug APK and the
# androidTest APK on the emulator and records the videos.
#   tools/fgs-videos/ci-record.sh <adb-serial> <phone|wear> <app.apk> <test.apk> <output-dir>
set -eu
[ "$#" -eq 5 ] || { echo "usage: $0 <adb-serial> <phone|wear> <app.apk> <test.apk> <output-dir>" >&2; exit 2; }
SERIAL="$1"; TARGET="$2"; APK="$3"; TEST_APK="$4"; OUT="$5"
here="$(cd "$(dirname "$0")" && pwd)"
adb -s "$SERIAL" install -r -t "$APK"
adb -s "$SERIAL" install -r -t "$TEST_APK"
exec "$here/record.sh" "$SERIAL" "$TARGET" "$OUT"
