#!/usr/bin/env bash
# Copies every <module>/build/roborazzi-baseline into <dest>/<module>/build/roborazzi-baseline so the
# artifact has a stable layout, whatever number of modules recorded something.
set -euo pipefail
dest="${1:?usage: roborazzi-stage.sh <dest-dir>}"
rm -rf "$dest"
mkdir -p "$dest"
count=0
while IFS= read -r dir; do
  module="${dir%/build/roborazzi-baseline}"
  mkdir -p "$dest/$module/build"
  cp -R "$dir" "$dest/$module/build/"
  count=$((count + 1))
done < <(find . -type d -path '*/build/roborazzi-baseline' -not -path "./$dest/*" -not -path './.git/*' -prune | sed 's|^\./||')
echo "Staged $count module baseline(s) into $dest"
[ "$count" -gt 0 ] || { echo "::error::No Roborazzi baseline was recorded"; exit 1; }
