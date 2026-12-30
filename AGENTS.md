# Notes for coding agents

FieldTick is an Android (phone, Wear OS, watch faces, optional Android Auto) app for radiation detectors. Humans and agents
follow the same rules; this file adds what an agent needs on top of [CONTRIBUTING.md](CONTRIBUTING.md).

Read first: [CONTRIBUTING.md](CONTRIBUTING.md), [docs/MODULES.md](docs/MODULES.md) (module map),
[docs/RELEASING.md](docs/RELEASING.md) (builds, flags, signing, releases, Play), [docs/design/UI_STYLE_GUIDE.md](docs/design/UI_STYLE_GUIDE.md),
and the design note of the area you touch in [docs/design/](docs/design/).

## Workflow

- `main` is protected: work on a branch and open a pull request. PRs are squash-merged, so the **PR title** must be a
  [Conventional Commit](CONTRIBUTING.md#commit-messages-and-releases) (`fix(map): …`, `feat(watch): …`); it decides the version.
- Required checks: "Build, unit and Robolectric tests, lint", "Unit tests (core|feature|apps)", "Analyze (actions)",
  "Dependency review". Smoke tests (API 34 emulator) and the screenshot comparison are informational but should be green.
  A red check is investigated, not re-run blindly; known flaky tests get a root-cause fix.
- Drafts and stacked PRs (base is not `main`) get only the fast checks; the heavy jobs (smoke tests, screenshot comparison,
  release build, build configurations, README screenshots) run when the PR targets `main` and is ready for review. Open work
  as a draft, and mark it ready (against `main`) to run them before merge.
- Never merge the release-please pull request ("chore: release x.y.z") without the maintainer's explicit OK.
- Commits and PRs carry **no AI attribution** (no `Co-Authored-By` lines for assistants, no "Generated with …" footers).
- Don't force-push `main`, don't rewrite published history, don't change repository settings or secrets unless asked.

## Building and testing

- Use the Gradle wrapper. Only one heavy Gradle build at a time on a machine (parallel builds in one checkout fight over locks).
- Unit tests as CI runs them: Android modules `:<module>:testDebugUnitTest`, plain JVM/Kotlin modules `:<module>:test`
  (`:wear-watchface` is resource-only and has none). Lint: `./gradlew lintDebug`.
- Build flags: `-Pfieldtick.playBuild=true` (Google Play variant), `-Pfieldtick.androidAuto=true|false`,
  `-Pfieldtick.driveSync=true`, `-Pfieldtick.releaseTest=true` (debug-signed R8 build), `-Pfieldtick.abiSplits=true`.
  See docs/RELEASING.md.
- Generated docs (README regions, SETTINGS, PERMISSIONS, NOTICE, licences, store texts) are never edited by hand:
  `./gradlew generateDocs` / `checkDocs`. When the shipped library set changes, run `exportMergedManifests` (default and
  `-Pfieldtick.playBuild=true -Pdocs.manifestVariant=play`), `.github/scripts/export-licensee.sh`, then
  `generateDocs -Pdocs.full` and `checkDocs -Pdocs.full`.
- README screenshots are rendered on CI: add the `update-screenshots` label to the PR (it commits them to the branch).
- Robolectric tests that drive controllers with their own coroutine scope must let the controller's collectors settle
  before the test changes state (several past flakes came from read-modify-write races, not from product code).

## Strings and formatting

- Every user-facing string exists in English, Czech and Slovak (`values`, `values-cs`, `values-sk`); keep wording consistent.
- Between a number and its unit use a no-break space (`\u00A0`); `I18nResourcesTest` enforces it.
- Display formatting goes through the shared helpers (`DoseFormat` etc.): ≤ 3 significant digits, U+2212 minus, U+03BC µ in
  the UI, U+00B5 in exports.
- UI: Material 3 Expressive and the components in `core/designsystem` (see "Reuse before you write" below).

## Reuse before you write

Do not add a second copy of something that already exists, in the UI or in the logic.

- **UI: design-system components and tokens only.** Build screens from `core/designsystem` — e.g. `FtScreenScaffold`,
  `FtBackButton`, `FtSection`, `FtRowGroup` and its row types, `FtButtonRow` and the pill buttons, `FtBanner`,
  `FtEmptyState`, `FtLoadingIndicator`/`FtProgressBar`, `FtStatusChip`, `FtTag`, `FtLegend`, `FtMetricTile`,
  `FtHeroValue` — and its tokens (`FtSpacing`, `FtSize`, `FtAlpha`, typography, the level palette). When an `Ft…`
  version of a Material component exists, use it; do not hard-code colours, alphas, dp sizes, shapes, elevations or text
  styles. Start from the "Which component" table in [docs/design/UI_STYLE_GUIDE.md](docs/design/UI_STYLE_GUIDE.md) and
  the gallery (`core/designsystem/.../FtGallery.kt`, rendered by the design-system screenshot tests).
- **Missing component?** Add it to `core/designsystem` with a gallery entry, a screenshot test and a style-guide row, then
  use it from there. Never build a feature-local card, row, header, legend, badge, banner or empty state.
- **Logic: use what exists.** Before writing a helper, search for it (`git grep`, [docs/MODULES.md](docs/MODULES.md)):
  formatting (`DoseFormat`, `UnitFormat`), chart helpers (`Series`, `Axis` in `:core:model`), geo maths, projections and
  coordinate checks (`:core:geo`), time (`Clock`), coroutine error handling (`runCatchingCancellable`), HTTP clients and
  request pacing, JSON/CSV/XML writers, byte and checksum helpers, preferences storage, and the detector connection and
  transport base classes. Extend a shared helper instead of copying it; put new shared code in the lowest module that all
  callers can depend on.
- **Same concern, one way.** If you find two implementations of the same thing while working, merge them (or list them
  in the PR) instead of adding a third.
- **Lint enforces part of this** ([docs/LINT_RULES.md](docs/LINT_RULES.md)); baselines only shrink. Reviews check the
  rest: a PR that adds a duplicate helper or a raw UI component where a shared one exists is sent back.

## Privacy (the repository is public)

- FieldTick promises "no data collected": no analytics, ads or crash SDKs, no developer server. Every network request the
  app makes is listed in `PRIVACY.md`, `PRIVACY.cs.md`, `PRIVACY.sk.md` (same sections, same effective date) and in the
  Data safety notes of docs/RELEASING.md. A new request means updating all of them in the same PR.
- No personal data in code, tests, docs, screenshots or commit messages: no real detector serials or Bluetooth MAC
  addresses, no maintainer device models, names, e-mail addresses or locations. Test fixtures use made-up values.
- `local-test-data/` (git-ignored) holds private real-world files (GPX layers, captures). Use them locally only: never commit,
  upload or publish them or anything derived from them (screenshots, excerpts, fixtures). The same applies to third-party
  data files the maintainer shares for debugging.
- Bug-report ZIPs from the app are anonymised (serials and addresses replaced by codes); keep them out of the repository.

## Devices

- Run and test on emulators (`adb -s emulator-NNNN …`). Do not install on, read from or change a physical phone or watch
  unless the maintainer explicitly asks for it in the current conversation, and then only for that task.
- Be polite to third-party services (map tile servers, community APIs): no bulk fetching, honour their usage rules.

## Releases

Releases are cut by merging the release-please PR; `release.yml` builds and attaches the signed APKs, Play bundles, mappings
and checksums, `store-assets.yml` the Play listing images. The full process is in docs/RELEASING.md. For every release:

1. Pre-flight: CI green on `main`, `checkDocs` passes, a personal-data check of the changes (text and new images).
2. Documentation pass: verify README, CONTRIBUTING, PRIVACY*, SECURITY, docs/ and the Play listing templates
   (`tools/readme-composer/store-listing/`) against the code; write the "What's new" texts (en/cs/sk, ≤ 500 characters) as `tools/readme-composer/store-listing/<locale>/changelogs/<version>.txt` and run `generateDocs`.
3. Maintainer approves the release PR; merge it (squash).
4. Watch the release workflows; verify the assets (same signing certificate for all, versionCodes phone …0 / watch …1 /
   faces …2, versionName = tag, no Android Auto in the Play bundle, SHA256SUMS).
5. Give the maintainer a "Manual steps for <tag>" list (Play Console uploads and declarations, listing changes, anything
   that needs their accounts or hardware).
