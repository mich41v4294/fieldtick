#!/usr/bin/env bash
# Downloads the newest `roborazzi-baseline` artifact produced by a push to main (job "screenshot-baseline" in
# ci.yml) and unpacks it into the checkout. Picks by artifact availability, not by run conclusion: the baseline is
# uploaded by its own job, so a run whose other jobs failed can still hold a good one. Exit 0 = restored,
# exit 3 = none available (expired after 90 days or main never recorded one).
# Needs: GH_TOKEN, GITHUB_REPOSITORY, `actions: read`.
set -uo pipefail
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mapfile -t runs < <(gh run list --repo "$GITHUB_REPOSITORY" --workflow ci.yml --branch main --event push \
  --limit 40 --json databaseId --jq '.[].databaseId')
for id in "${runs[@]}"; do
  rm -rf "$work/dl"
  if gh run download "$id" --repo "$GITHUB_REPOSITORY" --name roborazzi-baseline --dir "$work/dl" >/dev/null 2>&1; then
    cp -R "$work/dl/." .
    echo "Restored the screenshot baseline from main run $id"
    echo "baseline_run=$id" >> "${GITHUB_OUTPUT:-/dev/null}"
    exit 0
  fi
done
echo "No roborazzi-baseline artifact found on main."
exit 3
