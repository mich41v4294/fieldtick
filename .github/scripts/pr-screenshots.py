#!/usr/bin/env python3
"""Publishes the screenshot report of a pull request and cleans up after closed ones.

Used only by screenshot-comment.yml (`publish`) and screenshot-cleanup.yml (`cleanup`), which run from the default
branch and never check out pull request code. The report artifact comes from a pull request run (possibly a fork's), so
EVERYTHING in it is untrusted data: only a manifest and plain .png files are accepted, names are re-validated, the
pull request is looked up through the API and its head SHA must equal the SHA of the CI run.

  publish   env GH_TOKEN, GITHUB_REPOSITORY, RUN_ID, HEAD_SHA
            downloads `screenshot-report` of the run into $WORK/report, validates it, pushes the images to the orphan
            branch `pr-screenshots` (pr-<number>/<sha7>/NNN-name.png, one folder per PR) and creates or updates the one
            sticky comment (marker <!-- fieldtick-screenshots -->) of the pull request.
  cleanup   env GH_TOKEN, GITHUB_REPOSITORY
            removes pr-<number>/ of every closed pull request; when the branch has more than 100 commits it is squashed
            into one fresh orphan commit (force push; the branch holds only bot-written images).

Git runs through subprocess without a shell; the token goes in an http extraheader, never into a URL or the config.
"""
import base64
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

BRANCH = "pr-screenshots"
MARKER = "<!-- fieldtick-screenshots -->"
BOT = "github-actions[bot]"
MAX_IMAGES = 40
MAX_BYTES = 2 * 1024 * 1024
MAX_MANIFEST = 64 * 1024
SQUASH_ABOVE = 100
REPO = os.environ.get("GITHUB_REPOSITORY", "")
TOKEN = os.environ.get("GH_TOKEN", "")
NAME_RE = re.compile(r"^[A-Za-z0-9._/ -]{1,200}$")
FILE_RE = re.compile(r"^images/(\d{3})-[A-Za-z0-9._-]{1,80}\.png$")
SHA_RE = re.compile(r"^[0-9a-f]{40}$")


def describe(args):
    """The command for error messages, without "-c <config>" pairs (they carry the encoded token)."""
    shown, skip = [], False
    for a in args:
        if skip:
            skip = False
        elif a == "-c":
            skip = True
        else:
            shown.append(a)
    return " ".join(shown[:4])


def run(args, cwd=None, check=True, input=None):
    r = subprocess.run(args, cwd=cwd, check=False, text=True, input=input, capture_output=True)
    if check and r.returncode != 0:
        raise SystemExit("command failed: %s\n%s" % (describe(args), r.stderr.strip()[-500:]))
    return r


def gh_json(*args, stdin=None):
    return json.loads(run(["gh", "api", *args], input=stdin).stdout or "null")


_masked = False


def git(cwd, *args, check=True):
    global _masked
    auth = base64.b64encode(("x-access-token:%s" % TOKEN).encode()).decode()
    if not _masked:
        print("::add-mask::" + auth)   # GitHub masks the raw token, not its base64 form
        _masked = True
    return run(["git", "-c", "http.https://github.com/.extraheader=AUTHORIZATION: basic " + auth,
                "-c", "user.name=" + BOT, "-c", "user.email=41898282+github-actions[bot]@users.noreply.github.com",
                *args], cwd=cwd, check=check)


def summary(text):
    with open(os.environ.get("GITHUB_STEP_SUMMARY", os.devnull), "a") as fh:
        fh.write(text + "\n")


def clone(path):
    """Clones the branch; returns False (and initialises an empty repo) when it does not exist yet."""
    url = "https://github.com/%s.git" % REPO
    if git(".", "clone", "--quiet", "--depth", str(SQUASH_ABOVE + 1), "--single-branch", "--branch", BRANCH, url, path, check=False).returncode == 0:
        return True
    shutil.rmtree(path, ignore_errors=True)
    os.makedirs(path)
    git(path, "init", "--quiet")
    git(path, "checkout", "--quiet", "--orphan", BRANCH)
    git(path, "remote", "add", "origin", url)
    return False


# ---------------------------------------------------------------- validation of the untrusted artifact

def validate(report):
    entries = []
    for root, dirs, files in os.walk(report):
        for n in dirs + files:
            p = os.path.join(root, n)
            if os.path.islink(p):
                raise SystemExit("symlink in the report: refusing")
        entries += [os.path.relpath(os.path.join(root, f), report).replace(os.sep, "/") for f in files]
    if len(entries) > MAX_IMAGES + 1:
        raise SystemExit("too many files in the report")
    mpath = os.path.join(report, "manifest.json")
    if not os.path.isfile(mpath) or os.path.getsize(mpath) > MAX_MANIFEST:
        raise SystemExit("manifest.json missing or too large")
    try:
        m = json.load(open(mpath, encoding="utf-8"))
    except ValueError:
        raise SystemExit("manifest.json is not JSON")
    if not isinstance(m, dict) or m.get("version") != 1:
        raise SystemExit("unsupported manifest")
    pr, head = m.get("pr"), m.get("head_sha")
    if type(pr) is not int or pr <= 0 or not isinstance(head, str) or not SHA_RE.match(head):
        raise SystemExit("bad pr/head_sha in manifest")
    items, seen = [], set()
    raw = m.get("items")
    if not isinstance(raw, list) or len(raw) > MAX_IMAGES:
        raise SystemExit("bad items")
    for it in raw:
        if not isinstance(it, dict):
            raise SystemExit("bad item")
        name, kind, file = it.get("name"), it.get("kind"), it.get("file")
        if not (isinstance(name, str) and NAME_RE.match(name)) or kind not in ("changed", "new") \
                or not isinstance(file, str) or not FILE_RE.match(file) or file in seen:
            raise SystemExit("bad item fields")
        seen.add(file)
        p = os.path.join(report, file)
        if not os.path.isfile(p) or os.path.getsize(p) > MAX_BYTES:
            raise SystemExit("image missing or over the size limit: " + file)
        with open(p, "rb") as fh:
            if fh.read(8) != b"\x89PNG\r\n\x1a\n":
                raise SystemExit("not a PNG: " + file)
        items.append({"name": name, "kind": kind, "file": file})
    allowed = {"manifest.json"} | seen
    if set(entries) - allowed:
        raise SystemExit("unexpected files in the report")
    omitted = [o for o in (m.get("omitted") or [])[:100] if isinstance(o, str) and NAME_RE.match(o)] \
        if isinstance(m.get("omitted"), list) else []
    return pr, head, items, omitted


def find_pr(head, claimed):
    """The open pull request whose head is `head` (works for forks: the head branch is not in this repository)."""
    out = run(["gh", "api", "--paginate", "repos/%s/pulls?state=open&per_page=100" % REPO,
               "--jq", '.[] | [.number, .head.sha] | @tsv']).stdout
    nums = [int(a) for a, b in (l.split("\t") for l in out.splitlines() if l) if b == head]
    if claimed not in nums:
        return None
    return claimed


# ---------------------------------------------------------------- comment

def sticky_comment(pr):
    out = run(["gh", "api", "--paginate", "repos/%s/issues/%d/comments?per_page=100" % (REPO, pr),
               "--jq", '.[] | select(.user.login == "%s" and (.body | contains("%s"))) | .id' % (BOT, MARKER)]).stdout.split()
    return int(out[0]) if out else None


def put_comment(pr, body, create):
    cid = sticky_comment(pr)
    payload = json.dumps({"body": body})
    if cid:
        gh_json("-X", "PATCH", "repos/%s/issues/comments/%d" % (REPO, cid), "--input", "-", stdin=payload)
    elif create:
        gh_json("-X", "POST", "repos/%s/issues/%d/comments" % (REPO, pr), "--input", "-", stdin=payload)


def build_body(pr, head, items, omitted, base_url):
    nc = sum(1 for i in items if i["kind"] == "changed")
    nn = len(items) - nc
    if not items and not omitted:
        return "%s\n### Screenshots\n\nNo screenshot changes (commit `%s`).\n" % (MARKER, head[:7])
    lines = [MARKER, "### Screenshots", "",
             "Commit `%s`: **%d changed**, **%d new**. Rendered by the Robolectric screenshot tests with made-up data. "
             "Changed screens show *reference | diff | new*; new screens have no baseline on `main` yet." % (head[:7], nc, nn), ""]
    for kind, title in (("changed", "Changed"), ("new", "New")):
        group = [i for i in items if i["kind"] == kind]
        if not group:
            continue
        lines += ["#### %s" % title, ""]
        for i in group:
            url = "%s/pr-%d/%s/%s" % (base_url, pr, head[:7], i["file"].split("/", 1)[1])
            lines += ["<details><summary>%s</summary>" % i["name"], "", "![%s](%s)" % (i["name"], url), "", "</details>", ""]
    if omitted:
        lines += ["Not shown (more than %d images or over %d MB): %s" % (MAX_IMAGES, MAX_BYTES // 1048576,
                                                                       ", ".join("`%s`" % o for o in omitted[:20])), ""]
    return "\n".join(lines)


# ---------------------------------------------------------------- commands

def publish():
    run_id, head = os.environ["RUN_ID"], os.environ["HEAD_SHA"]
    if not SHA_RE.match(head) or not run_id.isdigit():
        raise SystemExit("bad run data")
    work = tempfile.mkdtemp()
    report = os.path.join(work, "report")
    if run(["gh", "run", "download", run_id, "--repo", REPO, "--name", "screenshot-report", "--dir", report], check=False).returncode != 0:
        print("No screenshot report in run %s (comparison skipped or failed): nothing to do." % run_id)
        return
    pr, mhead, items, omitted = validate(report)
    if mhead != head:
        raise SystemExit("manifest head_sha differs from the SHA of the run")
    if find_pr(head, pr) is None:
        print("No open pull request #%d has head %s (stale run or forged manifest): nothing to do." % (pr, head[:7]))
        return
    if not items and not omitted:
        put_comment(pr, build_body(pr, head, items, omitted, ""), create=False)
        summary("Pull request #%d: no screenshot changes." % pr)
        return
    sha7 = head[:7]
    commit = None
    for attempt in range(4):
        repo = os.path.join(work, "branch%d" % attempt)
        clone(repo)
        folder = os.path.join(repo, "pr-%d" % pr)
        shutil.rmtree(folder, ignore_errors=True)   # only the latest SHA of a pull request is kept
        os.makedirs(os.path.join(folder, sha7))
        for it in items:
            shutil.copyfile(os.path.join(report, it["file"]), os.path.join(folder, sha7, it["file"].split("/", 1)[1]))
        git(repo, "add", "-A")
        if git(repo, "diff", "--cached", "--quiet", check=False).returncode == 0:
            # A re-run for the same head SHA: the images are already on the branch.
            commit = git(repo, "rev-parse", "HEAD").stdout.strip()
            break
        git(repo, "commit", "--quiet", "-m", "Screenshots of #%d at %s" % (pr, sha7))
        if git(repo, "push", "--quiet", "origin", "HEAD:refs/heads/" + BRANCH, check=False).returncode == 0:
            commit = git(repo, "rev-parse", "HEAD").stdout.strip()
            break
    if not commit:
        raise SystemExit("could not push to %s" % BRANCH)
    base = "https://raw.githubusercontent.com/%s/%s" % (REPO, commit)
    put_comment(pr, build_body(pr, head, items, omitted, base), create=True)
    summary("Pull request #%d: published %d screenshot(s) at %s." % (pr, len(items), commit[:7]))


def cleanup():
    work = tempfile.mkdtemp()
    repo = os.path.join(work, "branch")
    if not clone(repo):
        print("Branch %s does not exist: nothing to clean." % BRANCH)
        return
    removed = []
    for d in sorted(os.listdir(repo)):
        m = re.fullmatch(r"pr-(\d+)", d)
        if not m or not os.path.isdir(os.path.join(repo, d)):
            continue
        state = run(["gh", "api", "repos/%s/pulls/%s" % (REPO, m.group(1)), "--jq", ".state"], check=False).stdout.strip()
        if state == "closed":
            shutil.rmtree(os.path.join(repo, d))
            removed.append(d)
    count = int(git(repo, "rev-list", "--count", "HEAD").stdout.strip())
    squash = count > SQUASH_ABOVE
    if not removed and not squash:
        print("Nothing to remove.")
        return
    cloned = git(repo, "rev-parse", "HEAD").stdout.strip()
    git(repo, "add", "-A")
    if squash:
        git(repo, "checkout", "--quiet", "--orphan", "squashed")
        git(repo, "add", "-A")
        git(repo, "commit", "--quiet", "--allow-empty", "-m", "Squash screenshots history")
        # Only replace the branch if nothing was published since the clone; otherwise try again next time.
        git(repo, "push", "--quiet", "--force-with-lease=refs/heads/%s:%s" % (BRANCH, cloned),
            "origin", "squashed:refs/heads/" + BRANCH)
    else:
        git(repo, "commit", "--quiet", "-m", "Remove screenshots of closed pull requests")
        git(repo, "push", "--quiet", "origin", "HEAD:refs/heads/" + BRANCH)
    summary("Removed %s%s." % (", ".join(removed) or "nothing", "; history squashed" if squash else ""))


if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else ""
    if cmd == "publish":
        publish()
    elif cmd == "cleanup":
        cleanup()
    else:
        raise SystemExit("usage: pr-screenshots.py publish|cleanup")
