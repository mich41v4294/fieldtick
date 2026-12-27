#!/bin/bash
# Opt-in SPAKE2/pairing interop check: our pairing *server* role (InteropPairingServer, test sources)
# vs the real `adb pair` client. Talks only to 127.0.0.1; touches no device.
# Needs: JDK 25+ (JAVA25_HOME or /usr/libexec/java_home -v 25), built test classes
#        (./gradlew :core:adb:testClasses :core:spake2:classes), real `adb` on PATH.
# Usage: run-interop.sh [good-code=123456] [typed-code=<good-code>]
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
GOOD="${1:-123456}"; TYPED="${2:-$GOOD}"
JAVA25="${JAVA25_HOME:-$(/usr/libexec/java_home -v 25 2>/dev/null)}/bin/java"
CLASSES="$ROOT/core/adb/build/classes/kotlin"
SPAKE="$ROOT/core/spake2/build/classes/kotlin/main"
STDLIB="$(find "$HOME/.gradle/caches/modules-2" -name 'kotlin-stdlib-2*.jar' ! -name '*sources*' | sort | tail -1)"
PORT=$((20000 + RANDOM % 20000))
LOG="$(mktemp)"
"$JAVA25" -cp "$CLASSES/main:$CLASSES/test:$SPAKE:$STDLIB" app.fieldtick.adb.InteropPairingServer "$PORT" "$GOOD" >"$LOG" 2>&1 &
SERVER=$!
for _ in $(seq 50); do grep -q LISTENING "$LOG" && break; sleep 0.2; done
echo "== adb pair 127.0.0.1:$PORT $TYPED (server code $GOOD)"
adb pair "127.0.0.1:$PORT" "$TYPED"; echo "adb exit=$?"
wait "$SERVER" 2>/dev/null
echo "== server log"; cat "$LOG"; rm -f "$LOG"
