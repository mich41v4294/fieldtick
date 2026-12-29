#!/usr/bin/env python3
"""Builds the `screenshot-report` artifact of a pull request (ci.yml, job `screenshots`).

Run from the checkout root after `compareRoborazziDebug`. Collects
  changed  every `<module>/build/roborazzi-compare/**/<name>_compare.png` (reference | diff | new), and
  new      every screen (compare or actual image) without a reference `<module>/build/roborazzi-baseline/<name>.png`
           (a test or screen the baseline does not have yet); shown as the actual image only
into <dest>/images/NNN-<slug>.png plus <dest>/manifest.json:
  {"version": 1, "pr": N, "head_sha": "<40 hex>", "omitted": [names], "items": [{"name", "kind", "file"}]}
Informational: never fails. The workflow `screenshot-comment.yml` treats the whole artifact as untrusted and validates it
again, so the limits below (40 images, 2 MB each) are repeated there.

Env: PR_NUMBER, HEAD_SHA. Args: <dest> [baseline description for the job summary], or `--self-test`. Writes GITHUB_STEP_SUMMARY / GITHUB_OUTPUT.
"""
import json
import os
import re
import shutil
import sys

MAX_IMAGES = 40
MAX_BYTES = 2 * 1024 * 1024
COMPARE = "/build/roborazzi-compare/"


def collect(top, dest):
    """Returns (changed, new) lists of (module, stem, image path) found under `top`.

    The reference of `<module>/build/roborazzi-compare/<rel>/<name>_*.png` is `<module>/build/roborazzi-baseline/<rel>/<name>.png`.
    Roborazzi also writes a `_compare.png` (with an empty reference panel) for a screen that has no reference, so the
    classification looks at the reference file, not at the compare image: no reference = new (shown as the actual image),
    reference + compare image = changed, reference + only actual = unchanged (not reported).
    """
    changed, new = [], []
    skip = os.path.normpath(os.path.join(top, dest))
    for root, dirs, files in os.walk(top):
        dirs[:] = [d for d in dirs if d not in (".git", ".gradle", "node_modules") and os.path.normpath(os.path.join(root, d)) != skip]
        p = os.path.relpath(root, top).replace(os.sep, "/") + "/"
        if COMPARE not in "/" + p:
            continue
        module, _, rel_dir = ("/" + p).partition(COMPARE)
        module = module.lstrip("/")
        if module == ".":
            module = ""
        stems = {}
        for f in files:
            for suffix in ("_compare.png", "_actual.png"):
                if f.endswith(suffix):
                    stems.setdefault(f[: -len(suffix)], {})[suffix] = os.path.join(root, f)
        for stem, found in sorted(stems.items()):
            ref = os.path.join(top, module or ".", "build", "roborazzi-baseline", rel_dir + stem + ".png")
            if not os.path.exists(ref):
                new.append((module, rel_dir + stem, found.get("_actual.png") or found["_compare.png"]))
            elif "_compare.png" in found:
                changed.append((module, rel_dir + stem, found["_compare.png"]))
    return changed, new


def main() -> int:
    dest = sys.argv[1]
    baseline = sys.argv[2] if len(sys.argv) > 2 else "the main baseline"
    pr = int(os.environ.get("PR_NUMBER") or 0)
    head = os.environ.get("HEAD_SHA", "")
    shutil.rmtree(dest, ignore_errors=True)
    os.makedirs(os.path.join(dest, "images"))

    changed, new = collect(".", dest)

    items, omitted = [], []
    # Real UI first (app, features, core), the watch last, so the cap never hides them behind a flood of one module.
    def order(entry):
        module = entry[0]
        return (module == "wear" or module.startswith("wear"), module, entry[1])

    for kind, group in (("changed", changed), ("new", new)):
        for module, stem, path in sorted(group, key=order):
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


def self_test() -> int:
    import tempfile

    def touch(path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as fh:
            fh.write(b"x")

    with tempfile.TemporaryDirectory() as top:
        cmp_dir = os.path.join(top, "app", "build", "roborazzi-compare", "shots")
        ref_dir = os.path.join(top, "app", "build", "roborazzi-baseline", "shots")
        touch(os.path.join(ref_dir, "changed.png"))
        touch(os.path.join(cmp_dir, "changed_compare.png"))
        touch(os.path.join(cmp_dir, "changed_actual.png"))
        touch(os.path.join(cmp_dir, "brandnew_compare.png"))  # compare image with an empty reference panel
        touch(os.path.join(cmp_dir, "brandnew_actual.png"))
        touch(os.path.join(cmp_dir, "onlycompare_compare.png"))  # no actual: falls back to the compare image
        touch(os.path.join(ref_dir, "same.png"))
        touch(os.path.join(cmp_dir, "same_actual.png"))
        touch(os.path.join(cmp_dir, "newactual_actual.png"))
        changed, new = collect(top, "screenshot-report")
        got_c = sorted((m, s, os.path.basename(f)) for m, s, f in changed)
        got_n = sorted((m, s, os.path.basename(f)) for m, s, f in new)
        want_c = [("app", "shots/changed", "changed_compare.png")]
        want_n = [("app", "shots/brandnew", "brandnew_actual.png"), ("app", "shots/newactual", "newactual_actual.png"),
                  ("app", "shots/onlycompare", "onlycompare_compare.png")]
        ok = got_c == want_c and got_n == want_n
        print("self-test %s: changed=%s new=%s" % ("ok" if ok else "FAILED", got_c, got_n))
        return 0 if ok else 1


if len(sys.argv) > 1 and sys.argv[1] == "--self-test":
    sys.exit(self_test())
sys.exit(main())
