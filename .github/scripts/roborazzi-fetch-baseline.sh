#!/usr/bin/env bash
# Downloads the `roborazzi-baseline` artifact that the push-to-main run of ci.yml recorded for ONE commit (job
# "screenshots") and unpacks it into the checkout. Usage: roborazzi-fetch-baseline.sh <commit-sha>.
# A pull request passes HEAD^1 (the base branch tip of the merge commit it is built on), so the comparison shows exactly
# what the pull request changes on top of that main; a newer or older baseline would show other pull requests' changes.
# Never falls back to another commit's artifact. If the run for the commit is still going (its recording job has not
# uploaded yet) it polls for up to BASELINE_WAIT_MINUTES (default 15); a run that finished without the artifact (failed,
# cancelled, expired after 90 days) or no run at all after the wait ends with exit 3 so the caller can record the
# baseline from that commit itself. Exit 0 = restored, exit 3 = not available.
# Needs: GH_TOKEN, GITHUB_REPOSITORY, `actions: read`. Writes baseline_run=<run id> (commit) to GITHUB_OUTPUT.
set -uo pipefail
sha="${1:?usage: roborazzi-fetch-baseline.sh <commit-sha>}"
wait_minutes="${BASELINE_WAIT_MINUTES:-15}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
deadline=$((SECONDS + wait_minutes * 60))
while :; do
  # Newest first; a re-run of the same commit has its own id, any of them with the artifact will do.
  mapfile -t runs < <(gh run list --repo "$GITHUB_REPOSITORY" --workflow ci.yml --branch main --event push \
    --limit 100 --json databaseId,headSha,status --jq ".[] | select(.headSha == \"$sha\") | \"\\(.databaseId) \\(.status)\"")
  pending=0
  for entry in "${runs[@]}"; do
    id="${entry%% *}"
    status="${entry#* }"
    rm -rf "$work/dl"
    if gh run download "$id" --repo "$GITHUB_REPOSITORY" --name roborazzi-baseline --dir "$work/dl" >/dev/null 2>&1; then
      cp -R "$work/dl/." .
      echo "Restored the screenshot baseline of main commit ${sha:0:7} (run $id)"
      echo "baseline_run=run $id, commit ${sha:0:7}" >> "${GITHUB_OUTPUT:-/dev/null}"
      exit 0
    fi
    [ "$status" = "completed" ] || pending=1
  done
  # No run yet (push event not processed) or a run still recording: wait. Finished runs without the artifact: give up.
  if [ "${#runs[@]}" -gt 0 ] && [ "$pending" -eq 0 ]; then
    echo "The main run(s) for ${sha:0:7} finished without a roborazzi-baseline artifact."
    exit 3
  fi
  if [ "$SECONDS" -ge "$deadline" ]; then
    echo "No roborazzi-baseline for main commit ${sha:0:7} after ${wait_minutes} min."
    exit 3
  fi
  echo "Waiting for the baseline of main commit ${sha:0:7} (${#runs[@]} run(s) known) ..."
  sleep 30
done
