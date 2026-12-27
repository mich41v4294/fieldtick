#!/usr/bin/env bash
# Renders the screenshot suite once per listing language (en, cs, sk) and composes the Google Play listing images into
# fastlane/metadata/android/. CI runs this (.github/workflows/store-assets.yml); see docs/RELEASING.md, "Play listing assets".
# Usage: tools/store-shots.sh [extra gradle args, e.g. -Pstore.requireFonts]
set -euo pipefail
cd "$(dirname "$0")/.."
tests=(:app:testDebugUnitTest :wear:testDebugUnitTest :feature:live:testDebugUnitTest :feature:spectrum:testDebugUnitTest
       :feature:sessions:testDebugUnitTest :feature:settings:testDebugUnitTest :feature:detectorinfo:testDebugUnitTest)
./gradlew "${tests[@]}" -Pfieldtick.readmeShots --no-build-cache "$@"
for lang in cs sk; do
  ./gradlew "${tests[@]}" -Pfieldtick.readmeShots -Pfieldtick.shotLocale="$lang" --no-build-cache "$@"
done
./gradlew storeAssets checkStoreAssets "$@"
