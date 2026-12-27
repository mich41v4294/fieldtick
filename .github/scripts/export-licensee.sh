#!/usr/bin/env bash
# Exports the licensee dependency reports for the four default build configurations (sideload/Play x without/with Drive sync; Android Auto follows its default: on for sideload, off for Play)
# to build/docs-input/licensee/<config>/, as needed by `./gradlew generateDocs checkDocs -Pdocs.full`.
set -euo pipefail
cd "$(dirname "$0")/../.."
./gradlew -q exportLicensee
./gradlew -q exportLicensee -Pfieldtick.playBuild=true
./gradlew -q exportLicensee -Pfieldtick.driveSync=true
./gradlew -q exportLicensee -Pfieldtick.playBuild=true -Pfieldtick.driveSync=true
# Android Auto overrides (not used by the generated docs yet: the Car App Library is Apache-2.0 AndroidX, listed with the sideload-only
# attribution): kept so a Play-with-Auto or sideload-without-Auto release can be inventoried.
if [[ "${1:-}" == "--with-auto-overrides" ]]; then
  ./gradlew -q exportLicensee -Pfieldtick.playBuild=true -Pfieldtick.androidAuto=true
  ./gradlew -q exportLicensee -Pfieldtick.androidAuto=false
fi
