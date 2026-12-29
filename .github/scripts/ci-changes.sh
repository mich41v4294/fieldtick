#!/usr/bin/env bash
# Decides which of the heavy CI jobs a change needs. Writes `app=true|false` to $GITHUB_OUTPUT.
# `app=true`: the change can affect the built app (code, resources, build files, privacy policy, generated screenshots ...):
# release build (R8, lintVital), build configurations and README screenshots run. `app=false`: only documentation, store
# listing, emulator or video scripts, other workflows ... changed; those jobs are skipped (they still report to `build`).
# Fast checks only: a draft pull request, or one whose base is not the default branch (a stacked pull request), is not
# built with the heavy jobs (HEAVY_PR=false from ci.yml): they are skipped and still report to `build`; marking the pull
# request ready for review against the default branch runs them.
# Everything that is not a pull request (push to main, release branch dispatch, by hand) runs everything.
# On a pull request HEAD is the merge commit and HEAD^1 the base branch. Any doubt means `app=true`.
set -u
out="${GITHUB_OUTPUT:-/dev/stdout}"
if [ "${EVENT_NAME:-}" != "pull_request" ]; then
  echo "app=true" >> "$out"; exit 0
fi
if [ "${HEAVY_PR:-true}" = "false" ]; then
  echo "app=false" >> "$out"
  echo "::notice::Draft pull request or one that does not target the default branch: only the fast checks run. Mark it ready for review (against the default branch) to run the release build, build configurations and README screenshots."
  exit 0
fi
if ! changed="$(git diff --no-renames --name-only HEAD^1 HEAD)" || [ -z "$changed" ]; then
  echo "app=true" >> "$out"; exit 0
fi
# Not relevant to the app (same list as the screenshot comparison in ci.yml).
ignored='^(docs/|fastlane/|tools/(smoke|fgs-videos)/|\.githooks/|\.github/)|^(README|CHANGELOG|CONTRIBUTING|CODE_OF_CONDUCT|SECURITY|PLAN|AGENTS|CLAUDE)\.md$|^(renovate\.json5|release-please-config\.json)$'
# ... except these: this pipeline itself, the committed README screenshots and the scripts the jobs run.
kept='^\.github/(workflows/ci\.yml|actions/|scripts/(ci-changes|roborazzi-))|^docs/screenshots/readme/'
relevant="$(printf '%s\n' "$changed" | grep -vE "$ignored" || true)$(printf '%s\n' "$changed" | grep -E "$kept" || true)"
if [ -n "$relevant" ]; then
  echo "app=true" >> "$out"
else
  echo "app=false" >> "$out"
  echo "::notice::Only documentation or other non-app files changed; release build, build configurations and README screenshots are skipped."
fi
