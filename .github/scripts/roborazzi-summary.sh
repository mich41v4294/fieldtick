#!/usr/bin/env bash
# Summarises the screenshot comparison of a pull request: counts the *_compare.png diffs, lists them in the job
# summary and copies them to <dest> for upload. Informational only (a pull request cannot "accept" a change
# against a baseline that is recorded on main), so this never fails the job.
set -uo pipefail
dest="${1:?usage: roborazzi-summary.sh <dest-dir> [baseline-description]}"
baseline="${2:-the main baseline}"
rm -rf "$dest"; mkdir -p "$dest"
n=0
while IFS= read -r f; do
  rel="${f#./}"
  mkdir -p "$dest/$(dirname "$rel")"
  cp "$f" "$dest/$rel"
  n=$((n + 1))
done < <(find . -name '*_compare.png' -not -path "./$dest/*" -not -path './.git/*' | sort)
{
  echo "### Screenshot comparison"
  echo
  echo "Compared against $baseline."
  if [ "$n" -eq 0 ]; then
    echo "No screenshot changed."
  else
    echo "**$n screenshot(s) differ** (artifact \`screenshot-diffs\`, files ending in \`_compare.png\`: reference | diff | new)."
    echo "If the change is intended, nothing needs committing: merging to main records the new baseline."
    echo
    find "$dest" -name '*_compare.png' | sort | sed 's|^[^/]*/||; s|^|- `|; s|$|`|' | head -100
  fi
} >> "${GITHUB_STEP_SUMMARY:-/dev/stdout}"
echo "differing=$n" >> "${GITHUB_OUTPUT:-/dev/null}"
