# GitHub repository setup

One-time steps for the maintainer, done in the GitHub UI or with `gh` after the repository is made public. Nothing here is
stored in the repository, which is why it is written down. The workflow files themselves are described in
[Releasing FieldTick](RELEASING.md). `OWNER/REPO` is the repository, `main` its default branch.

## 1. Make the repository public

Settings > General > Danger zone > Change visibility. Check first: no secrets in history, `local.properties` and keystores not tracked,
commit author e-mails are the `users.noreply.github.com` address (rewritten before publishing).

## 2. Security features (free for public repositories)

```sh
gh api -X PUT repos/OWNER/REPO/private-vulnerability-reporting          # "Report a vulnerability" (SECURITY.md)
gh api -X PUT repos/OWNER/REPO/vulnerability-alerts                     # Dependabot alerts
gh api -X PUT repos/OWNER/REPO/automated-security-fixes                 # optional: Dependabot security PRs; Renovate also raises them
gh api -X PATCH repos/OWNER/REPO --input - <<'JSON'
{"security_and_analysis": {
  "secret_scanning": {"status": "enabled"},
  "secret_scanning_push_protection": {"status": "enabled"}}}
JSON
```

Code scanning needs no setup: `codeql.yml` uploads the results (Security > Code scanning). The dependency graph is on by default
for public repositories, which `dependency-review.yml` needs. `dependency-graph.yml` submits the resolved Gradle
dependencies (GitHub cannot resolve them from the Gradle files), so Dependabot alerts (Settings > Code security > Dependabot
alerts, on) and the review cover transitive Android and Kotlin libraries too. Do not enable CodeQL "default setup" as well; the workflow is the
configuration (two setups conflict).

## 3. Actions permissions

Settings > Actions > General:
- Workflow permissions: **Read and write permissions**, and tick **Allow GitHub Actions to create and approve pull requests** (release-please, README PR).
- Artifact and log retention: at least 90 days (screenshot baseline).
- Fork pull request workflows: require approval for first-time contributors (the default for public repositories) and keep
  "Send write tokens / secrets to workflows from pull requests" off. Never use `pull_request_target` here.
- Optionally restrict allowed actions to GitHub-owned plus `gradle/*`, `googleapis/*`, `peter-evans/*`, `reactivecircus/*`, `android-actions/*` (the ones in use).

Labels the workflows use: `update-screenshots`, `fgs-videos`, `dependencies`, `security`, `documentation`, `bug`, `enhancement`, `detector-request`:

```sh
for l in update-screenshots fgs-videos dependencies security detector-request needs-capture has-capture; do gh label create "$l" --repo OWNER/REPO 2>/dev/null || true; done
```

Detector-request triage labels: the form adds `detector-request` itself. Issue forms cannot add a label depending on an answer, so
`needs-capture` / `has-capture` are applied by hand (or by a small labeller workflow) from the form's "Is a capture ZIP attached?"
answer: `Yes, attached below` -> `has-capture`, `No` -> `needs-capture`. The in-app flow "Request support for a detector" prefills that
answer. Maintainers turn a capture ZIP into a driver skeleton with the capture tool described in docs/drivers/CAPTURE_FORMAT.md.

## 4. Merge settings

Settings > General > Pull Requests: allow **squash merging** only (default message: pull request title and description), enable
**Automatically delete head branches** and **Allow auto-merge** (Renovate automerge uses it). Disable merge commits and rebase
merging so every commit on `main` is a Conventional Commit title.

**Moderation (Code of Conduct reports):** Settings > Moderation options > Reported content: allow **all users** to report
content to the repository admins. CODE_OF_CONDUCT.md tells people to use this private channel (no personal email needed).

## 5. Branch protection for `main`

Check names are the job names shown in the pull request checks:

| Check | Workflow | Required |
|---|---|---|
| `Build, unit and Robolectric tests, lint` | `ci.yml` | yes |
| `Unit tests (core)`, `Unit tests (feature)`, `Unit tests (apps)` | `ci.yml` | yes (sharded unit and Robolectric tests) |
| `Analyze (java-kotlin)` | `codeql.yml` | yes (after its first successful run, so GitHub knows the name; the CodeQL jobs only run once the repository is public) |
| `Analyze (actions)` | `codeql.yml` | yes (same) |
| `Dependency review` | `dependency-review.yml` | yes |
| `Submit the Gradle dependency graph` | `dependency-graph.yml` | no (the review waits for its snapshot) |
| `Compare screenshots with the main baseline` | `ci.yml` | **no**, informational by design |

```sh
gh api -X PUT repos/OWNER/REPO/branches/main/protection --input - <<'JSON'
{
  "required_status_checks": {"strict": false, "contexts": [
    "Build, unit and Robolectric tests, lint",
    "Unit tests (core)", "Unit tests (feature)", "Unit tests (apps)",
    "Analyze (java-kotlin)", "Analyze (actions)", "Dependency review"]},
  "enforce_admins": false,
  "required_pull_request_reviews": {"required_approving_review_count": 0, "dismiss_stale_reviews": true},
  "restrictions": null,
  "required_linear_history": true,
  "allow_force_pushes": false,
  "allow_deletions": false,
  "required_conversation_resolution": true
}
JSON
```

`enforce_admins: false` lets the maintainer bypass the rules in an emergency. With a single maintainer the review count stays 0 (a
pull request is still required). If you prefer rulesets (Settings > Rules), the same settings apply: require a PR, require the
checks above, block force pushes and deletion, allow the admin role to bypass.

Add `"required_signatures"` only if you sign commits.

### The `store-assets` branch

The *Play listing assets* workflow force-pushes the generated listing images to an orphan branch named `store-assets` (one
commit, replaced whenever the images are regenerated: weekly if their inputs changed, at release time and on manual runs, so it never grows) with `GITHUB_TOKEN`. Do **not** protect that branch, and make sure no
ruleset (a repository or organisation rule that applies to all branches, for example "restrict force pushes" or "require
pull requests") covers it: a rule that blocks the bot's force-push makes the publish job fail. The branch is not merged
into anything; the README gallery links to its files. If you want to scope rules by name, apply them to `main` only.

## 6. Dependency updates (Renovate)

Install the **Renovate** GitHub App (https://github.com/apps/renovate) on this repository only. It opens an onboarding PR that
can be closed as `renovate.json5` already exists, then creates the *Dependency Dashboard* issue. Its PRs are opened by an app
token, so CI runs on them normally, and automerge of test-dependency patch updates waits for the required checks. Alternative
without a third-party app: self-host `renovatebot/github-action` with a token; not needed.

## 7. Release automation

- Secrets (Settings > Secrets and variables > Actions): the four signing secrets, see [Releasing](RELEASING.md#github-secrets).
- Variable `FIELDTICK_DRIVE_SYNC` stays unset (the default build has no Drive sync).
- `release-please.yml` uses the built-in `GITHUB_TOKEN`. A pull request or release created with it starts no other workflows, the
  same trade-off as `update-screenshots.yml`; the workflow works around it by starting `ci.yml` (`workflow_dispatch`) on the
  release branch and by calling `release.yml` (`workflow_call`) after it creates the release. Because the dispatched CI run is not
  a `pull_request` event, check that the required checks appear on the release PR's head commit; if branch protection blocks the
  merge, use the bypass or re-run CI via *Update branch*. If you prefer a clean setup, create a fine-grained personal access token
  or GitHub App for release-please (`token:` input, secret `RELEASE_PLEASE_TOKEN`) and delete the explicit CI dispatch and the
  `release` job (otherwise `release.yml` would run twice).
- First release: see "First release" in [Releasing](RELEASING.md#cutting-a-release).

## 8. Not needed

GitHub Pages (docs are plain Markdown), Discussions (optional), FUNDING and CODEOWNERS (single maintainer; add a
`.github/CODEOWNERS` with `* @OWNER` later if reviewers are added and "Require review from Code Owners" is turned on).

## Keeping the licence gates aligned

`licensee` (root `build.gradle.kts`) is the authoritative licence gate and runs inside `./gradlew build`. `dependency-review.yml`
deliberately skips licence checks (`license-check: false`) so there is no second list to keep in sync. When a dependency update
brings a new licence, `build` fails; allow the licence in `build.gradle.kts` after review and regenerate the docs (the
`update-screenshots` label does it).
