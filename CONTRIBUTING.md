# Contributing to FieldTick

Thanks for contributing to FieldTick. The project is pre-release, so bug reports, reproducible examples, documentation improvements, and carefully tested changes are all welcome.

## Code of conduct

Please read and follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Reporting bugs and requesting features

GitHub Issues is the place for bug reports, feature requests and detector-support requests. The app opens the right form for you (Settings › Help and feedback, or **Report on GitHub** after a crash or in Settings › Diagnostics), already filled in with non-personal facts such as the app version, phone model and detector model. You can also use the **Bug report**, **Feature request** or **New detector support request** form directly. Please search existing issues first and remove personal data, coordinates, credentials, tokens, and other secrets from reports. Detector-support requests work best with the capture ZIP the app creates (Settings › Help and feedback › Request support for a detector: read-only, redacted on the phone, reviewed by the user before sharing); maintainers turn it into a driver skeleton with `./gradlew :tools:capture-to-driver:generateDriver -Pcapture=<zip> -Pname=<Name>`, see [capture format](docs/drivers/CAPTURE_FORMAT.md) and [Adding a detector](docs/drivers/ADDING_A_DETECTOR.md).

For a security vulnerability, please use [the security policy](SECURITY.md) instead of opening a public bug report.

## Development

Requirements:
<!-- BEGIN GENERATED: build-requirements -->
- JDK 21 (Temurin in CI)
- Android SDK with platform `android-37.2` and build tools 37.0.0
- Gradle 9.9.4 (use the wrapper), Android Gradle Plugin 9.5.3, Kotlin 2.5.0
- compileSdk 37.2; phone minSdk 31, targetSdk 37; watch minSdk 30, targetSdk 36
<!-- END GENERATED: build-requirements -->

After installing the prerequisites, run the normal build and test suite from the repository root:

```sh
./gradlew build
```

Optional reports (never part of `build`): `./gradlew koverHtmlReportUnit -Pfieldtick.coverage=true` runs all unit tests with coverage
(report in `build/reports/kover/htmlUnit`), and `./gradlew buildHealth -Pfieldtick.dependencyAnalysis=true` lists unused or
misdeclared dependencies (`build/reports/dependency-analysis/build-health-report.txt`). See [Releasing](docs/RELEASING.md).

Generated documentation and screenshots have their own checks; see [Generated documentation](#generated-documentation) below.

Draft pull requests and pull requests whose base is not `main` (stacked pull requests) get the fast checks only (unit test
shards, debug build and lint, generated docs, CodeQL, dependency review). The heavy jobs (emulator smoke tests, screenshot
comparison, release build with R8, build configurations, README screenshots) run when the pull request is ready for review
and targets `main`, and on `main`: mark it ready before you ask for a merge, and expect those results then.
Of those, CI runs the release build, build configurations and README screenshots only for pull requests that can
affect the app, so a documentation-only pull request is checked in a few minutes; a new push cancels the previous run of the
same pull request, and `main` always runs everything. The tests of every module (including `tools/*`) run in the
`Unit tests (core|feature|apps)` jobs, which also do the debug build and lint. Details: [CI speed and job slots](docs/RELEASING.md#ci-speed-and-job-slots).

See [Releasing FieldTick](docs/RELEASING.md) for release workflows, signing, and screenshot details.

### Architecture lint rules

Custom Android Lint checks (`tools/lint-rules`) enforce the conventions from AGENTS.md and the style guide in every module's `lintDebug`. What each rule means, how to fix a finding and how the baselines shrink: [docs/LINT_RULES.md](docs/LINT_RULES.md).

### Fuzzing

Every file importer, archive reader, wire codec and detector protocol has a Jazzer fuzz target in `core/fuzz`. `./gradlew :core:fuzz:test` replays the checked-in seed inputs in seconds and is part of `./gradlew build`. `./gradlew :core:fuzz:fuzz --continue` runs real coverage-guided fuzzing, 30 to 60 seconds per target and about 40 minutes for all of them; run one target with `:core:fuzz:fuzz<Class><Method>`. If you change a parser, add a seed for the new format to the target's directory under `core/fuzz/src/test/resources/`. If fuzzing finds a crash, commit the crashing input there together with the fix.

## Generated documentation

Facts that live in code are generated into the docs, so they cannot drift. A generated region sits between a
BEGIN GENERATED and an END GENERATED HTML comment carrying the region's id (look at the Building section of
`README.md` for an example); never edit it by hand. The generators live in `tools/readme-detectors`
(`AllSections.kt` lists them):

| Region | Source of truth | Where |
|---|---|---|
| Supported detectors | `*-driver-metadata.json` beside each driver | `README.md` |
| Driver index | the same metadata | `docs/drivers/README.md` |
| Build requirements | `setup-build/action.yml`, `libs.versions.toml`, module build files, Gradle wrapper | `README.md`, `CONTRIBUTING.md` |
| Import size limits | `ImportSizeCaps`, `GpxReader`, `CustomLayerLoader` | `docs/IMPORT_FORMATS.md` |
| Database schema, Room version | `core/data/schemas/**` (newest version) | `docs/DATABASE.md`, `PLAN.md` |
| Play listing texts | the templates in `tools/readme-composer/store-listing/<locale>/` (and the detector metadata, languages and LiDAR table they count) | `fastlane/metadata/android/<locale>/*.txt` |
| Play listing gallery | the file layout of the `store-assets` branch | `README.md` (Google Play listing) |
| Module graph | `settings.gradle.kts` and module build files | `docs/MODULES.md` |
| Permissions | merged release manifests (default and Google Play) plus `docs/permissions.rationale.json` | `docs/PERMISSIONS.md` |
| Settings reference | `SettingsRegistry` (`core/model`; `UiPrefs` defaults come from it) and the English strings | `docs/SETTINGS.md` |
| Third-party libraries | licensee reports of `:app`, `:wear`, `:wear-watchface` in the four build configurations | `NOTICE` (library section), `third_party_licenses/README.md`, and the in-app Settings > About list (generated at build time) |

```sh
./gradlew generateDocs     # rewrite every region (fast: no Android build)
./gradlew checkDocs        # fail if one is stale; CI runs it
```

A new permission needs a reason in `docs/permissions.rationale.json`, otherwise the check fails. The permissions table
needs the merged manifests, which CI exports; to regenerate it locally run
`./gradlew exportMergedManifests` and `./gradlew exportMergedManifests -Pfieldtick.playBuild=true -Pdocs.manifestVariant=play`
and add `-Pdocs.full` to `generateDocs`/`checkDocs`. The licence sections need the licensee reports of all four build
configurations: `.github/scripts/export-licensee.sh` exports them (`./gradlew exportLicensee` once per combination of
`-Pfieldtick.playBuild` / `-Pfieldtick.driveSync` / `-Pfieldtick.androidAuto`), then run `./gradlew generateDocs -Pdocs.full`. The easiest way to refresh everything, including the screenshots, is
the label below. `generateSupportedDetectors` and `checkSupportedDetectors` remain as aliases.

**Adding a dependency:** declare it as usual; `licenseeAndroidRelease` fails when its licence is not allowed (root
`build.gradle.kts`, `licensee { allow(...) }`) - review the licence, allow it (add a per-artifact `allowDependency` with a
reason for exceptions), and regenerate the docs. NOTICE, the third_party_licenses inventory and the About list then
follow without a hand edit. Non-Maven credits (data sources, ported code, protocol references) stay in `NOTICE` and in
`feature/settings` `CuratedNotices.kt`. **Adding a setting:** add the field with its default, one descriptor in
`SettingsRegistry` (`core/model`), then `./gradlew generateDocs`; `SettingsRegistryTest` and `UiPrefsRegistryTest` fail
until the registry, the stored key and the default agree.

To add a generator, implement `Section` in `tools/readme-detectors`, add it to `ALL_SECTIONS`, put its marker pair into the
target document and add a test.

### Optional pre-commit hook

`./gradlew installGitHooks` (opt-in, once per clone) points git at `.githooks`. The pre-commit hook runs the fast
`checkDocs` and, if something is stale, regenerates it and asks you to stage the result. It never renders screenshots.
Skip it once with `git commit --no-verify`; CI stays the authority.

## Screenshots

There are two kinds, and both are rendered **only in CI** (the pinned runner and JDK): font rendering differs between
macOS and Linux, so images recorded on a laptop never match. Do not run `record*` tasks locally.

- **README screenshots** (`docs/screenshots/readme`, tracked because the README shows them). Rendered by
  `./gradlew readmeScreenshots`; CI re-renders them and fails if they differ from the committed ones. To update
  them, do nothing for a pull request from a branch of this repository: when CI finds them stale it starts the regeneration
  itself (the check stays red for that commit, the bot commit gets a green run; if the bot's own commit is still stale
  the rendering is not reproducible and it stops). For a pull request from a fork a maintainer adds the
  **`update-screenshots`** label (or runs the workflow by hand). The
  *Update generated docs and README screenshots* workflow regenerates the docs and screenshots, commits them to
  your branch, starts CI for the new commit and removes the label. It can also be started by hand from the Actions tab.
  The **watch-face** images (two or three per face) are the exception: the Watch Face Format faces cannot be rendered in Robolectric, so
  their raw images are captures from a Wear OS **emulator** (`docs/screenshots/emulator/`), framed by the same composer.
  Refresh them after changing a face (the device serial is required; it refuses anything but an emulator):
  `./gradlew :wear:assembleDebug :wear-watchface:assembleDebug && tools/wff-shots.sh emulator-5556`, then
  `./gradlew readmeScreenshots` (or the `update-screenshots` workflow, which reuses the committed captures). Every face flavour
  needs `watch_face_<face>.png` and `watch_face_<face>_alarm.png`; an optional `watch_face_<face>_night.png` (a face set to a Night theme,
  captured by hand) is picked up too, and listed in the README once `readmeScreenshots` has framed it (the region never links an image that is not in `docs/screenshots/readme`). The README "Watch faces" region is generated from the flavours and these files (`generateDocs`).
- **Regression goldens** (Roborazzi) are not stored in git. A push to `main` records them and publishes them as the
  `roborazzi-baseline` workflow artifact (kept 90 days). Pull requests download the newest one and *compare* against it
  (if it has expired, the baseline is recorded from the merge-base): the job summary lists the changed screenshots and
  the `screenshot-report` artifact has the reference / diff / new images (and the screenshots of screens that are new).
  The same images appear in a **comment on the pull request** (one sticky comment, a collapsible section per screen:
  *reference | diff | new* for changed screens, the image alone for new ones), also for pull requests from forks, so
  reviewers see before / after without opening the Actions tab. Only Robolectric screenshot tests with made-up data
  feed it: a new screen shows up only if you add a screenshot test for it (`captureRoboImage`). See
  [Screenshots in pull requests](docs/RELEASING.md#screenshots-in-pull-requests). This check is informational and never fails the
  pull request, because only `main` can accept a new baseline; an intended UI change simply becomes the next baseline
  when it is merged. Review the diffs before merging. Locally, `./gradlew :feature:live:compareRoborazziDebug` shows
  differences from whatever baseline you have downloaded into `<module>/build/roborazzi-baseline`.

- **Google Play listing images** are generated by the *Play listing assets* workflow (label `store-assets`, a release, or a
  push to `main` that touches UI, captions, listing texts or driver metadata) from the same Robolectric renders, in
  English, Czech and Slovak. They are never committed to `main`: a push to `main` force-pushes them as one commit to the
  orphan branch `store-assets` (the README gallery links there). Do not merge or commit to that branch. The listing texts
  (`fastlane/metadata/android/*/*.txt`) are generated from `tools/readme-composer/store-listing/` by `generateDocs`, so edit
  the templates and run `./gradlew generateDocs`. See [Play listing assets](docs/RELEASING.md#play-listing-assets).

## Pull requests

Keep pull requests focused and include tests for behavior changes. Before opening one, run the relevant checks and fill in the pull-request template. Do not commit keystores, passwords, access tokens, private GPX files, or personal location data.

Generated documentation regions (the Supported detectors section among them) are rewritten by `./gradlew generateDocs`, never by hand; see [Generated documentation](#generated-documentation) and [Adding a detector](docs/drivers/ADDING_A_DETECTOR.md) for the metadata format.

## Commit messages and releases

Versions and the changelog are generated from commit messages, so they follow [Conventional Commits](https://www.conventionalcommits.org):
`type(optional scope): short description`, for example `fix(live): keep the alarm armed after a reconnect`. Pull requests are
squash-merged, so **the pull request title is what counts**; a CI check is not enforced, the maintainer fixes titles when merging.

| Type | Use for | Version | Changelog |
|---|---|---|---|
| `feat` | a new user-visible capability | minor (before 1.0: minor) | Features |
| `fix` | a bug fix | patch | Bug fixes |
| `perf` | a performance improvement | patch | Performance |
| `docs`, `refactor`, `test`, `build`, `ci`, `chore` | everything else | none | hidden |

Add `!` after the type (`feat!: ...`) or a `BREAKING CHANGE:` footer for an incompatible change (before 1.0 this bumps the minor
version). Useful scopes mirror the modules: `live`, `map`, `records`, `settings`, `watch`, `drivers`, `export`, `integrations`, `deps`.
Do not edit `version.txt` or `CHANGELOG.md`; the release pull request created by release-please does. How a release is cut
is described in [Releasing FieldTick](docs/RELEASING.md).

Commits made before the conventional-commit rule (the early history) are not valid Conventional Commits; release-please skips them
through `bootstrap-sha` in `release-please-config.json` and never reads them. Every commit after that point must follow the format
above, otherwise release-please logs "commit could not be parsed" and leaves the commit out of the changelog.

Dependency updates arrive as Renovate pull requests (weekly). A new or changed library licence that licensee does not allow, or a
changed library set, fails CI on purpose; see "Adding a dependency" above and [Releasing FieldTick](docs/RELEASING.md#dependency-updates).

## Privacy and responsible AI

FieldTick is designed to keep records private by default. Contributions should not expose personal data or require an unnecessary new data collection. AI-assisted code and text are welcome when the author has reviewed, understood, and tested them; please do not submit unreviewed generated content.

## Licence

By contributing, you agree that your contributions are licensed under the project's [Apache License 2.0](LICENSE).
