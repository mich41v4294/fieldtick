#!/usr/bin/env python3
"""Point release-please's "(#N)" references at /pull/N instead of /issues/N.

release-please writes every reference as https://github.com/<repo>/issues/N. GitHub redirects that to /pull/N only
on a full page load; a click inside the web UI opens the issues view instead. This script rewrites the links whose
number is a pull request (an actual issue keeps its /issues/ link) in:

  pr <number>    the release pull request's description and the CHANGELOG.md on its branch
  release <tag>  the notes of the GitHub release

It needs GH_TOKEN and GITHUB_REPOSITORY and calls the gh CLI. Nothing is changed when there is nothing to rewrite.
"""
import base64
import json
import os
import re
import subprocess
import sys

REPO = os.environ["GITHUB_REPOSITORY"]
LINK = re.compile(r"https://github\.com/" + re.escape(REPO) + r"/issues/(\d+)")
_is_pr = {}


def gh(*args, stdin=None, check=True):
    return subprocess.run(["gh", *args], input=stdin, capture_output=True, text=True, check=check)


def is_pull_request(number):
    if number not in _is_pr:
        _is_pr[number] = gh("api", f"repos/{REPO}/pulls/{number}", "--silent", check=False).returncode == 0
    return _is_pr[number]


def relink(text):
    return LINK.sub(
        lambda m: f"https://github.com/{REPO}/pull/{m.group(1)}" if is_pull_request(m.group(1)) else m.group(0),
        text,
    )


def fix_pull_request(number):
    pr = json.loads(gh("pr", "view", number, "--repo", REPO, "--json", "body,headRefName").stdout)
    body = relink(pr["body"])
    if body != pr["body"]:
        gh("pr", "edit", number, "--repo", REPO, "--body-file", "-", stdin=body)
        print(f"Relinked the description of #{number}")
    branch = pr["headRefName"]
    found = gh("api", f"repos/{REPO}/contents/CHANGELOG.md?ref={branch}", check=False)
    if found.returncode != 0:
        return
    meta = json.loads(found.stdout)
    old = base64.b64decode(meta["content"]).decode("utf-8")
    new = relink(old)
    if new == old:
        return
    gh(
        "api", "-X", "PUT", f"repos/{REPO}/contents/CHANGELOG.md",
        "-f", "message=chore: link pull requests in the changelog",
        "-f", "content=" + base64.b64encode(new.encode("utf-8")).decode("ascii"),
        "-f", "sha=" + meta["sha"],
        "-f", "branch=" + branch,
    )
    print(f"Relinked CHANGELOG.md on {branch}")


def fix_release(tag):
    notes = json.loads(gh("release", "view", tag, "--repo", REPO, "--json", "body").stdout)["body"]
    new = relink(notes)
    if new != notes:
        gh("release", "edit", tag, "--repo", REPO, "--notes-file", "-", stdin=new)
        print(f"Relinked the notes of {tag}")


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("pr", "release"):
        sys.exit("usage: link-pull-requests.py pr <number> | release <tag>")
    (fix_pull_request if sys.argv[1] == "pr" else fix_release)(sys.argv[2])
