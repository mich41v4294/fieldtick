#!/usr/bin/env bash
# Gradle tasks of one unit-test shard (ci.yml "Unit tests (core|feature|apps)"), from the include() lines of settings.gradle.kts.
# Usage: SHARD=core|feature|apps .github/scripts/shard-tasks.sh   (writes `lint=` and `tests=` to $GITHUB_OUTPUT, or stdout)
# Android modules: assembleDebug + check, then testDebugUnitTest; plain JVM/Kotlin modules: build (the lint half), then test.
# Shards: :core:*, :feature:*, everything else (app, wear, wear-watchface, tools). Run from the repository root.
set -eu
out="${GITHUB_OUTPUT:-/dev/stdout}"
is_android() { grep -qE 'com\.android\.(library|application)|android\.(library|application)|fieldtick\.android' "$1/build.gradle.kts" 2>/dev/null; }
lint=""; tests=""
for p in $(grep -oE '^include\("[^"]+"\)' settings.gradle.kts | sed -E 's/^include\("(.*)"\)$/\1/'); do
  case "$p" in
    :core:*)    shard=core ;;
    :feature:*) shard=feature ;;
    *)          shard=apps ;;
  esac
  [ "$shard" = "${SHARD:?SHARD is core, feature or apps}" ] || continue
  dir="${p#:}"; dir="${dir//://}"
  if is_android "$dir"; then
    lint="$lint $p:assembleDebug $p:check"; test_task=testDebugUnitTest
  else
    lint="$lint $p:build"; test_task=test
  fi
  [ -d "$dir/src/test" ] && tests="$tests $p:$test_task"
done
echo "Lint tasks:$lint" >&2; echo "Test tasks:$tests" >&2
echo "lint=$lint" >> "$out"
echo "tests=$tests" >> "$out"
