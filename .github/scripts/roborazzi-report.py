#!/usr/bin/env python3
"""Builds the `screenshot-report` artifact of a pull request (ci.yml, job `screenshots`).

Run from the checkout root after `compareRoborazziDebug`. Collects
  changed  every `<module>/build/roborazzi-compare/**/<name>_compare.png` (reference | diff | new), and
  new      every `<name>_actual.png` that has no `_compare.png` and no reference `<module>/build/roborazzi-baseline/<name>.png`
           (a test or screen that main has no baseline for yet)
into <dest>/images/NNN-<slug>.png plus <dest>/manifest.json:
  {"version": 1, "pr": N, "head_sha": "<40 hex>", "omitted": [names], "items": [{"name", "kind", "file"}]}
Informational: never fails. The workflow `screenshot-comment.yml` treats the whole artifact as untrusted and validates it
again, so the limits below (40 images, 2 MB each) are repeated there.

Env: PR_NUMBER, HEAD_SHA. Args: <dest> [baseline description for the job summary]. Writes GITHUB_STEP_SUMMARY / GITHUB_OUTPUT.
"""
import json
import os
import re
import shutil
import sys

MAX_IMAGES = 40
MAX_BYTES = 2 * 1024 * 1024
COMPARE = "/build/roborazzi-compare/"


def main() -> int:
    dest = sys.argv[1]
    baseline = sys.argv[2] if len(sys.argv) > 2 else "the main baseline"
    pr = int(os.environ.get("PR_NUMBER") or 0)
    head = os.environ.get("HEAD_SHA", "")
    shutil.rmtree(dest, ignore_errors=True)
    os.makedirs(os.path.join(dest, "images"))

    changed, new = [], []
    for root, dirs, files in os.walk("."):
        dirs[:] = [d for d in dirs if d not in (".git", ".gradle", "node_modules") and os.path.join(root, d) != os.path.join(".", dest)]
        p = root.replace(os.sep, "/")[2:] + "/"
        if COMPARE not in "/" + p:
            continue
        module, _, rel_dir = ("/" + p).partition(COMPARE)
        module = module.lstrip("/")
        for f in sorted(files):
            if f.endswith("_compare.png"):
                stem = f[: -len("_compare.png")]
                changed.append((module, rel_dir + stem, os.path.join(root, f)))
            elif f.endswith("_actual.png"):
                stem = f[: -len("_actual.png")]
                if os.path.exists(os.path.join(root, stem + "_compare.png")):
                    continue
                ref = os.path.join(module or ".", "build", "roborazzi-baseline", rel_dir + stem + ".png")
                if not os.path.exists(ref):
                    new.append((module, rel_dir + stem, os.path.join(root, f)))

    items, omitted = [], []
    for kind, group in (("changed", changed), ("new", new)):
        for module, stem, path in sorted(group):
            name = re.sub(r"[^A-Za-z0-9._/ -]", "_", (module + "/" if module else "") + stem)[:200]
            if len(items) >= MAX_IMAGES or os.path.getsize(path) > MAX_BYTES:
                omitted.append(name)
                continue
            slug = re.sub(r"[^A-Za-z0-9._-]", "_", name)[-80:]
            file = "images/%03d-%s.png" % (len(items) + 1, slug)
            shutil.copyfile(path, os.path.join(dest, file))
            items.append({"name": name, "kind": kind, "file": file})

    with open(os.path.join(dest, "manifest.json"), "w") as fh:
        json.dump({"version": 1, "pr": pr, "head_sha": head, "omitted": omitted[:100], "items": items}, fh, indent=1)

    nc = sum(1 for i in items if i["kind"] == "changed")
    nn = len(items) - nc
    lines = ["### Screenshot comparison", "", "Compared against %s." % baseline]
    if not items and not omitted:
        lines.append("No screenshot changed.")
    else:
        lines.append("**%d changed, %d new** (artifact `screenshot-report`; changed images are reference | diff | new)." % (nc, nn))
        lines.append("If the change is intended, nothing needs committing: merging to main records the new baseline.")
        lines.append("")
        lines += ["- %s `%s`" % (i["kind"], i["name"]) for i in items[:100]]
        if omitted:
            lines.append("- %d more not included (over %d images or %d MB each)" % (len(omitted), MAX_IMAGES, MAX_BYTES // 1048576))
    with open(os.environ.get("GITHUB_STEP_SUMMARY", os.devnull), "a") as fh:
        fh.write("\n".join(lines) + "\n")
    with open(os.environ.get("GITHUB_OUTPUT", os.devnull), "a") as fh:
        fh.write("changed=%d\nnew=%d\n" % (nc, nn))
    print("changed=%d new=%d omitted=%d" % (nc, nn, len(omitted)))
    return 0


sys.exit(main())
