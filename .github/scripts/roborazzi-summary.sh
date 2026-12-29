#!/usr/bin/env bash
# Summarises the screenshot comparison of a pull request: lists changed and new screenshots in the job summary and
# builds the `screenshot-report` artifact folder <dest> (images + manifest.json, see roborazzi-report.py).
# Informational only (a pull request cannot "accept" a change against a baseline that is recorded on main), so this
# never fails the job. Needs PR_NUMBER and HEAD_SHA in the environment.
set -uo pipefail
dest="${1:?usage: roborazzi-summary.sh <dest-dir> [baseline-description]}"
baseline="${2:-the main baseline}"
python3 "$(dirname "$0")/roborazzi-report.py" "$dest" "$baseline" || echo "::warning::The screenshot report could not be built."
