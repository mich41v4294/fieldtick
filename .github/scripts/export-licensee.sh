#!/usr/bin/env bash
# Exports the licensee dependency reports for all four build configurations (default/Play x without/with Drive sync)
# to build/docs-input/licensee/<config>/, as needed by `./gradlew generateDocs checkDocs -Pdocs.full`.
set -euo pipefail
cd "$(dirname "$0")/../.."
./gradlew -q exportLicensee
./gradlew -q exportLicensee -Pfieldtick.playBuild=true
./gradlew -q exportLicensee -Pfieldtick.driveSync=true
./gradlew -q exportLicensee -Pfieldtick.playBuild=true -Pfieldtick.driveSync=true
