# Releasing FieldTick

GitHub Actions workflows build, check and release FieldTick:

| Workflow | Runs on | Does |
|---|---|---|
| [`ci.yml`](../.github/workflows/ci.yml) | every push to `main`, every pull request, by hand | Runs the generator tests and `checkDocs` (every generated documentation region), then `./gradlew build`: compiles everything, runs the unit, Robolectric and screenshot tests and lint. It also re-renders and compares the generated README screenshots (stale ones on a same-repository pull request start `update-screenshots.yml` automatically, unless the head commit is already the bot's), and checks that the Google Play configuration (`-Pfieldtick.playBuild=true`, see below) contains no watch-install code. Test and lint reports are uploaded when it fails. On `main` a separate job records the Roborazzi screenshot baseline (artifact `roborazzi-baseline`); on pull requests another compares against it (informational; changed and new screenshots, with a manifest, in the `screenshot-report` artifact, shown in a PR comment by `screenshot-comment.yml`). |
| [`update-screenshots.yml`](../.github/workflows/update-screenshots.yml) | started by `ci.yml` (`workflow_dispatch`) when a same-repository pull request has stale README screenshots; the `update-screenshots` label (same-repository branches) or by hand for forks and retries | Regenerates the generated docs and the README screenshots and commits them to the pull request branch, starts CI for the new commit and removes the label. See [Contributing](../CONTRIBUTING.md#screenshots). |
| [`screenshot-comment.yml`](../.github/workflows/screenshot-comment.yml) | `workflow_run`: after `ci.yml` completed for a pull request | Downloads the `screenshot-report` artifact, validates it as untrusted data, pushes the images to the `pr-screenshots` branch and creates or updates one sticky comment on the pull request with the before / after screenshots. Never checks out pull request code. See [Screenshots in pull requests](#screenshots-in-pull-requests). |
| [`screenshot-cleanup.yml`](../.github/workflows/screenshot-cleanup.yml) | a pull request is closed, weekly, by hand | Deletes the `pr-<number>/` image folders of closed pull requests from the `pr-screenshots` branch and squashes that branch when it has more than 100 commits. |
| [`release-please.yml`](../.github/workflows/release-please.yml) | every push to `main`, or by hand | Keeps one open **release pull request** ("chore: release x.y.z") with the next version (`version.txt`) and `CHANGELOG.md`, computed from Conventional Commits. Merging it creates the tag and the GitHub release, then calls `release.yml` to build and attach the files. |
| [`release.yml`](../.github/workflows/release.yml) | called by `release-please.yml`, a release published by hand, or by hand | Builds the phone and watch APKs (sideload; the watch APK embeds the watch faces) and the Google Play app bundles (`.aab`), regenerates the supported-detectors README and re-renders the screenshots. It attaches the release files and opens a pull request if the README files changed. |
| [`ci-retarget.yml`](../.github/workflows/ci-retarget.yml) | `pull_request_target` when a pull request's base branch is edited | Starts CI and the smoke tests for a ready pull request whose base was changed to `main` (a stacked pull request after its parent merged), which no other trigger covers; it runs no pull request code. |
| [`codeql.yml`](../.github/workflows/codeql.yml) | pull requests, `main`, weekly | CodeQL static analysis of the Kotlin/Java sources (manual build: compiles `:app` and `:wear` only) and of the workflow files. Results: Security > Code scanning. |
| [`dependency-review.yml`](../.github/workflows/dependency-review.yml) | pull requests | Fails a PR that adds or bumps a dependency with a known high or critical vulnerability. Licences are checked by licensee at build time, not here. |
| [`fgs-videos.yml`](../.github/workflows/fgs-videos.yml) | by hand, a published release, or the `fgs-videos` label | Play foreground-service declaration videos (see below). |
| [`smoke.yml`](../.github/workflows/smoke.yml) | pull requests that touch app code or build files (path filter), and `main` | Instrumented smoke suite on an emulator with the built-in simulator (first launch, live values, a survey, every Settings page, accessibility checks). Informational. |
| [`store-assets.yml`](../.github/workflows/store-assets.yml) | weekly when inputs changed, a release, the `store-assets` label, by hand | The Play listing images and filled texts (see [Play listing assets](#play-listing-assets)). |
| [`fuzz.yml`](../.github/workflows/fuzz.yml) | nightly on `main`, by hand | Coverage-guided fuzzing of the parsers and codecs in `core/fuzz`; never a pull-request check. |
| [`dependency-graph.yml`](../.github/workflows/dependency-graph.yml) | pushes to `main`, pull requests, by hand | Submits the resolved Gradle dependencies to GitHub's dependency graph (Dependabot alerts, dependency review). |

Two informational jobs of `ci.yml` are not part of the required check (`build` does not wait for them):

- **Coverage (informational)** runs on `main` and on pull requests labelled `coverage`. It runs every debug unit test with Kotlinx Kover
  (`-Pfieldtick.coverage=true`), writes a per-package-group table to the job summary and uploads the HTML and XML report as the
  `coverage-report` artifact. It is a separate job, not part of the test shards, because Kover's binary data needs the compiled
  classes of the same build and cannot be merged across shard jobs; this also keeps the required jobs as fast as before.
  Locally: `./gradlew koverHtmlReportUnit koverXmlReportUnit -Pfieldtick.coverage=true` (all modules' tests, so slow), output in
  `build/reports/kover/`. Exclusions (generated code, Room `_Impl`, previews, `R`/`BuildConfig`) are in the root `build.gradle.kts`.
  To add a ratchet later: add `reports { verify { rule { minBound(<percent>) } } }` there, run `koverVerifyUnit` in this job and add
  the job to `build`'s `needs`; raise the number as coverage grows.
- **Dependency health (informational)** runs `./gradlew buildHealth -Pfieldtick.dependencyAnalysis=true`
  (dependency-analysis-gradle-plugin) on `main` and on pull requests labelled `coverage`, and prints unused, misdeclared (`implementation` vs `api`) and
  undeclared-but-used dependencies in the job summary. It never fails; open findings are cleaned up gradually.

Both plugins are applied only when their `-Pfieldtick.*` property is set, so they are never on a runtime classpath, in the dependency
graph or the licensee export; normal builds only resolve them on the build classpath without applying them.

Dependency updates come from Renovate ([`renovate.json5`](../renovate.json5), see [Dependency updates](#dependency-updates)); GitHub-side setup is in [GitHub setup](GITHUB_SETUP.md).

The build workflows use [`.github/actions/setup-build`](../.github/actions/setup-build/action.yml) for setup:
- JDK 21 (Temurin);
- the Android SDK packages `platforms;android-37.2` and `build-tools;37.0.0`, cached;
- Gradle with its caches. Only `main` writes the Gradle cache.

### CI speed and job slots

The free plan limits concurrent hosted jobs, so with several pull requests open runs queue; the pipeline therefore
uses few jobs and skips heavy ones that cannot matter:

- **`changes`** (a few seconds, no Gradle; [`ci-changes.sh`](../.github/scripts/ci-changes.sh)) compares the pull request with its base.
  Only documentation, store listing, `tools/smoke` and `tools/fgs-videos`, git hooks, the other workflows and repository
  metadata are "not app". Changes to `ci.yml`, the `.github/actions`, the committed README screenshots and the
  privacy policy count as app changes. On `main`, release-branch runs and by-hand runs everything runs.
- **Skipped when not app:** *Release build (R8, lintVital)*, *Build configurations* and *README screenshots* (the screenshot
  comparison has its own, equivalent check; `smoke.yml` uses a path filter). Always running: the unit test shards (which also
  do the debug build and lint, one job per shard so the code is compiled once), *Generated docs, permissions and licences*,
  CodeQL, dependency review and graph.
- **Drafts and stacked pull requests get the fast checks only.** `changes` reports "not app" (so the three jobs above are
  skipped and accepted by the aggregate) and `screenshots` and `smoke.yml` are skipped, unless the pull request is ready for
  review (not a draft) AND its base is the default branch. `ci.yml` and `smoke.yml` run on `opened`, `synchronize`, `reopened`
  and `ready_for_review`, so marking a draft ready starts the heavy jobs. A ready pull request whose base is changed to
  `main` is handled by `ci-retarget.yml` (`pull_request_target` `edited`, only on a base change), which starts CI and the smoke
  tests by `workflow_dispatch` (without the screenshot comparison, which needs a pull request event: push or toggle draft to get it).
  Labels (`update-screenshots`, `fgs-videos`, `store-assets`) work on drafts as before.
- **Required checks never go missing.** Required jobs are not skipped at workflow level (a workflow that does not start
  leaves its required check "pending" forever). They always run and report: `Unit tests (core|feature|apps)`,
  `Analyze (actions)`, `Dependency review`. The aggregate **`Build, unit and Robolectric tests, lint`** runs with `if: always()`,
  needs every other job and accepts `skipped` only for the three jobs above and only when `changes` said "not app";
  a skipped job in any other case, a failure or a cancellation fails it.
- **Superseded runs are cancelled:** the concurrency group is the pull request number with `cancel-in-progress` for pull
  requests only; `main`, the release branch and by-hand runs get a group of their own (run id) and are never cancelled.
- **Gradle:** parallel projects and the build cache are on (`gradle.properties`); pull requests read the cache, `main` writes it.
  Test tasks use up to two forked JVMs (`maxParallelForks`, not for screenshot suites). The configuration cache is
  not enabled (CI jobs start on a clean runner, so it would be rebuilt every time).
- **Tests of `tools/*`** run in the `apps` shard (`readme-detectors`, `readme-composer`, `capture-to-driver`, and every
  module under `tools/` that gets `src/test`); the docs job only runs `checkDocs`.

Third-party actions are pinned to commit SHAs, with the version in a comment; Renovate keeps them current.

## Versioning and changelog

- **Source of truth: `version.txt`** (one line, e.g. `0.1.0`). The root `build.gradle.kts` reads it and gives `versionName` and
  `versionCode` to `:app`, `:wear` and `:wear-watchface`, so phone and watch always match. Do not edit it by hand.
- **`versionCode = (major * 1_000_000 + minor * 1_000 + patch) * 10 + form factor`**, where the last digit is 0 for the
  phone app, 1 for the watch app and 2 for the watch faces (0.1.0 → 10000 / 10001 / 10002). Play needs a unique code for
  every bundle in one listing, and the watch app ships in the phone app's listing. The watch faces are no longer uploaded to
  Play (they are bundled in the watch app), but their `…2` code stays: the watch app compares it with the installed face to
  decide when to update it. The code increases with every
  semantic version, which Google Play requires, and the build fails if minor or patch reach 1000. A pre-release suffix
  (`1.0.0-rc.1`) does not change the code, so never publish two builds that differ only by suffix.
- **Commit messages** follow Conventional Commits (CONTRIBUTING.md): `feat` bumps the minor version, `fix`/`perf` the patch
  version; before 1.0 a breaking change also bumps only the minor version. `docs`, `chore`, `ci`, `test`, `build`, `refactor`
  are kept out of the changelog.
- release-please ([config](../release-please-config.json), [manifest](../.release-please-manifest.json), release type `simple`) maintains
  the release pull request; the manifest holds the last released version.

## Cutting a release

1. Merge pull requests into `main` with Conventional Commit titles; release-please keeps the **"chore: release x.y.z"** pull request up to date.
2. Make sure `main` is green in CI, then review that pull request (version, `CHANGELOG.md`; edit the changelog in the PR if a line needs rewording) and **merge it**. Use *Squash and merge* or a merge commit, not rebase, so the title stays `chore: release x.y.z`.
3. release-please creates the tag `vX.Y.Z` and the GitHub release (with the changelog as notes) and `release.yml` starts automatically. When it finishes, the release has these files:
   - `fieldtick-phone-<tag>-arm64-v8a.apk`, `fieldtick-phone-<tag>-universal.apk` and `fieldtick-watch-<tag>.apk` (see [Which APK do I download?](#which-apk-do-i-download)). These are signed with the release key when the signing secrets are set; see below.
   - Without signing secrets, you get `…-unsigned.apk` release builds (`fieldtick-phone-<tag>-arm64-v8a-unsigned.apk` and so on) and `…-debug.apk` builds instead. The debug builds are installable, and phone and watch are signed with the same throwaway debug key of that CI run.
   - There are no separate watch-face files: `fieldtick-watch-<tag>.apk` and the watch bundle embed the face APKs (see [Watch face](#watch-face-watch-face-format)).
   - The Google Play app bundles, built with `-Pfieldtick.playBuild=true` (see [Uploading to Google Play](#uploading-to-google-play)): `fieldtick-phone-play-<tag>.aab`, and `fieldtick-watch-play-<tag>.aab`. Signed with the same key as the APKs, or named `…-unsigned.aab` without signing secrets (Play does not accept those). The R8 mappings are attached as one archive, `fieldtick-mappings-<tag>.zip`, containing `fieldtick-<phone|watch>-play-<tag>-mapping.txt` for the bundles (Play already gets them inside the bundle, see [Uploading to Google Play](#uploading-to-google-play)) and `fieldtick-<phone|watch>-<tag>-mapping.txt` for the sideload APKs (both phone APKs share it).
   - `fieldtick-screenshots-<tag>.zip`, the README images.
   - `fieldtick-licenses-<tag>.zip`, the project `LICENSE`, `NOTICE`, and full third-party licence texts.
   - `SHA256SUMS.txt`, including checksums for the APKs, bundles, screenshots, and licence archive.
4. If the README screenshots or generated Supported detectors section differ from `main`, a pull request **"docs: README updates for <tag>"** opens from the branch `automation/readme-screenshots`. Review the changes and merge it. The pull request is created only when those files differ, so an unchanged release does not create one.

First release: the manifest starts at `0.1.0` and history before the first tag is mostly not Conventional Commits. To make the first
release exactly `0.1.0` (or any other version), add `"release-as": "0.1.0"` to the package in `release-please-config.json` for that one
release and remove it afterwards; the pull request then lists only the Conventional Commits it finds.

To try the build without a release, run *Actions › Release › Run workflow* with an empty tag: it builds everything and uploads the files as workflow artifacts (`release-files`, `readme-screenshots`, `readme`) and touches no release. With a tag of an existing release it rebuilds and re-attaches the files of that release (for example after a failed run).

### Repository settings the release workflows need

- *Settings › Actions › General › Workflow permissions*: allow **"GitHub Actions to create and approve pull requests"**. Without it neither the release pull request nor the README pull request can be opened.
- The workflow token has read-only rights by default. Only the jobs that need more ask for it: `release-please` (contents, pull-requests, actions), `attach` (`contents: write`, uploads to the release), `screenshots-pr` (`contents` and `pull-requests: write`). The `build` job, which runs Gradle, stays read-only.
- Pull requests opened with the workflow token **don't trigger CI**; this is a GitHub rule. `release-please.yml` therefore starts `ci.yml` itself with `workflow_dispatch` on the release branch (the same trade-off and remedy as `update-screenshots.yml`); the README pull request needs a close/reopen or a pushed commit.
- A release created with the workflow token also starts no `release: published` workflows, which is why `release-please.yml` calls `release.yml` directly. If you ever switch release-please to a personal access token or a GitHub App token, drop that `release` job, otherwise the build runs twice.
- Required status checks and branch protection: see [GitHub setup](GITHUB_SETUP.md).

## Dependency updates

[Renovate](../renovate.json5) opens pull requests weekly (Monday, before 06:00 UTC): grouped AndroidX, Compose, Wear OS, Kotlin (+ KSP), the Android Gradle Plugin (alone), screenshot-testing libraries, and GitHub Actions (digest-pinned, `# vX.Y.Z` comment kept). Only **patch updates of test-only dependencies** are
automerged, after the required checks pass. Everything else needs a human review. Versions live in `gradle/libs.versions.toml`, which Renovate edits directly.

Licences and generated docs interplay with updates, deliberately:
- `licenseeAndroidRelease` (part of `./gradlew build`) fails when an updated or new **transitive** dependency carries a licence that is not allowed in the root `build.gradle.kts`. Do not just allow it: read the licence, and if acceptable add it (a per-artifact `allowDependency` with a reason for exceptions).
- Any change to the shipped library set also makes `checkDocs -Pdocs.full` fail (NOTICE, `third_party_licenses` and the About list are generated). Add the **`update-screenshots`** label to the Renovate PR: that workflow regenerates the docs and commits them to the branch. Renovate branches live in this repository, so the label works.
- Kotlin, KSP, the Compose compiler plugin and the AGP are tightly coupled; they are why those groups exist. If a group PR fails, fix forward or pin in `renovate.json5`.
- Pinned GitHub Action SHAs are updated only through Renovate PRs; review the upstream release notes.

## Signing

Phone and watch **must be signed with the same key**: the Wear Data Layer only connects apps with the same application ID *and* signature. Both modules read one signing configuration, defined in the root `build.gradle.kts`. It takes these values from Gradle properties or from environment variables:

| Gradle property | Environment variable | Value |
|---|---|---|
| `fieldtick.signing.storeFile` | `FIELDTICK_KEYSTORE_FILE` | Path to the keystore (`.jks` / `.p12`) |
| `fieldtick.signing.storePassword` | `FIELDTICK_KEYSTORE_PASSWORD` | Keystore password |
| `fieldtick.signing.keyAlias` | `FIELDTICK_KEY_ALIAS` | Key alias |
| `fieldtick.signing.keyPassword` | `FIELDTICK_KEY_PASSWORD` | Key password |

If all four values are missing, release builds are **unsigned** and nothing else changes. If only some
are present, the release workflow stops with an explicit error before building, so artifact collection
cannot accidentally look for a signed APK that Gradle produced as unsigned. Debug builds always use the
normal debug key. Relative keystore paths are resolved from the repository root, not from the `app` or
`wear` module directory. **Never commit a keystore or its passwords.**

### GitHub secrets

Add these under *Settings › Secrets and variables › Actions*:

| Secret | Required | Content |
|---|---|---|
| `FIELDTICK_KEYSTORE_BASE64` | for signed releases | The keystore file, base64-encoded: `base64 -i release.jks \| pbcopy` (macOS) or `base64 -w0 release.jks` (Linux) |
| `FIELDTICK_KEYSTORE_PASSWORD` | for signed releases | Keystore password |
| `FIELDTICK_KEY_ALIAS` | for signed releases | Key alias |
| `FIELDTICK_KEY_PASSWORD` | for signed releases | Key password |
| `FIELDTICK_DRIVE_CLIENT_ID` | optional | Only used when the repository *variable* `FIELDTICK_DRIVE_SYNC` is `true` (the opt-in Drive build, see [Google Drive sync build flag](#google-drive-sync-build-flag)): OAuth client ID passed as `-PfieldtickDriveClientId`. The client must be registered for the release key's SHA-1. See [`drive_setup_guide.md`](../core/drive/src/main/res/raw/drive_setup_guide.md). |

All four signing secrets must be set together for a signed release; a partially configured set fails
the workflow before the build. With none set, the unsigned/debug fallback is used. The workflow decodes
the keystore to `$RUNNER_TEMP` and never writes it into the workspace.

To make a key once:
```sh
keytool -genkeypair -v -keystore release.jks -alias fieldtick -keyalg RSA -keysize 4096 -validity 10000
```
Keep the keystore and passwords in a password manager. If you lose them, existing installs can't be updated.

### Signed builds locally

```sh
FIELDTICK_KEYSTORE_FILE=$HOME/keys/release.jks \
FIELDTICK_KEYSTORE_PASSWORD=… FIELDTICK_KEY_ALIAS=fieldtick FIELDTICK_KEY_PASSWORD=… \
./gradlew :app:assembleRelease :wear:assembleRelease
```
The signed APKs are `app/build/outputs/apk/release/app-release.apk` and `wear/build/outputs/apk/release/wear-release.apk`. Add `-Pfieldtick.abiSplits=true` to get the per-processor phone APKs the release publishes (`app-arm64-v8a-release.apk` and `app-universal-release.apk`).

### Testing the shrunk release build

Release builds of the phone and watch apps are shrunk by R8: unused library code and resources are removed, nothing is renamed
(`-dontobfuscate`), and every class and member of FieldTick itself (`app.fieldtick.**`) is kept whole. The rules, each with its reason,
are in `app/proguard-rules.pro` and `wear/proguard-rules.pro`. Debug builds are not shrunk, so after adding or upgrading a dependency
(especially one that uses reflection, JNI or `ServiceLoader`), test a release build before releasing:

```sh
# Release build signed with your local debug key (installs over a debug build, pairs with a debug-signed watch).
./gradlew :app:assembleRelease :app:assembleReleaseAndroidTest :wear:assembleRelease -Pfieldtick.releaseTest=true
adb -s <phone> install -r app/build/outputs/apk/release/app-release.apk
adb -s <watch> install -r wear/build/outputs/apk/release/wear-release.apk
tools/smoke/run.sh <phone> app/build/outputs/apk/release/app-release.apk \
    app/build/outputs/apk/androidTest/release/app-release-androidTest.apk out
```

`-Pfieldtick.releaseTest=true` is for local testing only, never for a published build: besides the debug signature it points the
instrumented tests at the release variant and adds `app/proguard-release-test.pro`, which keeps the library classes the test APK
borrows from the app (androidx.test needs `androidx.tracing`, the accessibility checks need androidx.core and Guava). So the hand-run check of
exactly what ships is a walk through the app on a release build without the property (signed with the release key, see
[Signed builds locally](#signed-builds-locally)). Watch `adb logcat` for `ClassNotFoundException`, `NoSuchMethodError`, `NoSuchFieldError` and
`Serializer for class … not found`.

R8 writes `mapping.txt`, `seeds.txt` (what the rules kept), `usage.txt` (what was removed) and `configuration.txt` (all merged rules,
including the ones libraries ship) to `<module>/build/outputs/mapping/release/`. A dependency that refers to classes missing from
the classpath fails the build with "Missing classes detected"; read the classes in `missing_rules.txt`, find out why they are absent
(usually an optional dependency) and add a `-dontwarn` with that reason. Never paste the whole generated file. Resources are shrunk too: one that no code references but something reads by name (like `@array/android_wear_capabilities`,
which Play services reads to pair phone and watch) must be listed in `res/raw/fieldtick_keep.xml` of that module; `tools:keep` in a
`values/` file is ignored. `resources.txt` in the same folder says which resources were removed ("is not reachable").

## Which APK do I download?

The sideload phone app carries native libraries (maps and others) for four processor types, which makes one universal APK about 80 MB (the arm64-v8a one is about 43 MB). The release therefore publishes two phone APKs, built with `-Pfieldtick.abiSplits=true` (AGP ABI splits, release build only):

| File | For |
|---|---|
| `fieldtick-phone-<tag>-arm64-v8a.apk` | Almost every phone made since about 2016. Smaller, so download this one first. |
| `fieldtick-phone-<tag>-universal.apk` | Old 32-bit (armeabi-v7a) phones, x86 devices and emulators, or when the arm64 APK says it cannot be installed. Larger. |

There is no separate armeabi-v7a APK: such phones are rare, and the universal APK covers them. Both APKs have the same `versionCode` (they never go to Google Play, so there is no per-ABI code scheme), the same signature and the same package name. Debug APKs from unsigned releases stay universal. The Google Play bundles are not split by us, because Play delivers the right ABI to each device by itself, and the split setting never applies when `-Pfieldtick.playBuild=true`. The watch APK is a single file: its native code is only a few megabytes.

## Google Drive sync build flag

Users back up with the Android share sheet (*Share backup…*), *Save to…*, the automatic folder backup, and restore
with *Restore from file…* (the system file picker). No account or Google Cloud project is involved.

The direct Google Drive sync (Google sign-in through AppAuth, the Drive REST client, a WorkManager uploader and its
Settings › Backup section) is an opt-in build feature, **off by default**:

```sh
./gradlew :app:assembleRelease -Pfieldtick.driveSync=true -PfieldtickDriveClientId=1234567890-abc.apps.googleusercontent.com
```

(or `fieldtick.drive.clientId=…` in `local.properties`; see [`drive_setup_guide.md`](../core/drive/src/main/res/raw/drive_setup_guide.md)).
The flag composes with `-Pfieldtick.playBuild=true`; all four combinations compile. Modules pick their source set from it:

| Without the flag (default) | With `-Pfieldtick.driveSync=true` |
|---|---|
| `:core:drive` is not a dependency (no AppAuth, Drive client, OAuth redirect activity, `dataSync` foreground service, `fieldtick_drive_client_id` resource) | `:core:drive` and its manifest are added |
| `:app` compiles `src/nodrive` (inert `DriveSupport`) | `:app` compiles `src/drive` (installs the Drive transport) |
| `:feature:settings` compiles `src/nodrive`: no Drive section, dialogs, strings or AppAuth notice | `src/drive`: the "Advanced: direct Google Drive sync" section, its strings and the AppAuth notice |
| The AppAuth entry (between `[Drive sync builds only]` and `[End of Drive-sync-only text]` in `NOTICE`) is left out of the APK's `NOTICE` asset | Included |

`:core:drive-api` (the plain `DriveBackup` contract types, no Google dependency) and `:core:data`'s Keystore cipher
(`app.fieldtick.data.secret`, also used for MQTT credentials) are always present. CI checks that the default merged manifest
and runtime classpath contain nothing Drive-related and that the flag build compiles and passes the Drive tests.
The release workflow builds the default configuration unless the repository variable `FIELDTICK_DRIVE_SYNC` is `true`.

## Android Auto build flag

The Android Auto car app (Car App Library service, its manifest entries, car notifications, strings and the `androidx.car.app`
dependency) is controlled by `-Pfieldtick.androidAuto=true|false`. **Default: on for sideload builds, off for Google Play
builds** (`-Pfieldtick.playBuild=true`) until the app is ready for Play's car app review. `-Pfieldtick.playBuild=true
-Pfieldtick.androidAuto=true` builds a Play bundle with Android Auto, `-Pfieldtick.androidAuto=false` a sideload build
without it. The phone's own car mode (`CarModeActivity`) is in every build. Details, the source-set layout and the
Desktop Head Unit checklist: [ANDROID_AUTO.md](ANDROID_AUTO.md). Before enabling it for Play, do the car app checklist
below. The licence inventory follows the flag (`exportLicensee` names its configuration `play-auto` / `sideload-noauto`
when the flag differs from the default).

## Watch face (Watch Face Format)

The watch faces are Watch Face Format (WFF) packages in the `:wear-watchface` module: resource-only APKs
(`hasCode=false`). They are **not separate apps**: the watch app (`:wear`, `app.fieldtick`) embeds them and installs them with
**Watch Face Push** (`androidx.wear.watchfacepush`, Wear OS 6 = API 36+). Wear OS 6 blocks code-based (AndroidX
`WatchFaceService`) faces, so those were removed from `:wear` entirely. On Wear OS 5 and older the watch app has no Watch faces page
and the faces cannot be installed (the watch app, tile and complications still work there).

- **One flavour of `:wear-watchface` = one watch face.** The package name must be `app.fieldtick.watchfacepush.<face>` (Watch Face Push
  rejects anything else; the build checks it). A new face = a new flavour and its sources (see the face generator); nothing in `:wear`
  changes: the flavours are discovered.
- **Build pipeline (`wear/build.gradle.kts`, task `bundleWatchFaces<Variant>`, one per `:wear` variant).** It depends on the *release*
  build of every flavour (debug face builds keep a `classes.dex`, which the validator rejects), copies each APK to
  `assets/watchfaces/<face>.apk` with its `preview.png` as `<face>.png`, runs Google's **validator CLI**
  (`com.google.android.wearable.watchface.validator:validator-push-cli`, a build-time-only dependency from Google Maven, version in
  `gradle/libs.versions.toml`, never shipped) against the APK and `app.fieldtick`, and writes `assets/watchfaces/faces.json`
  (package, versionCode, token, localised names). The build fails when validation fails. Tokens never expire; the task is cacheable
  and configuration-cache friendly, so an unchanged face is not re-validated. `R8` does not matter: assets are untouched.
- **Signing.** The face APKs must be signed (with a v1 signature as well, the validator requires it) and are signed with the release key
  when the signing secrets exist, otherwise (and with `-Pfieldtick.releaseTest=true`) with the debug key, so the embedded faces are
  always installable. Google's guide suggests a key different from the marketplace app's; we use the release key (open question, see
  the PR).
- **Runtime (`app.fieldtick.wear.faces`).** Wear OS 6 gives an app **one slot**, so one FieldTick face is installed at a time; choosing
  another face updates the slot. The Watch faces page (last page of the watch app, API 36+ only) shows each face with preview and
  status; *Install*/*Use* adds or updates the slot, then asks for the runtime permission `SET_PUSHED_WATCH_FACE_AS_ACTIVE` (asked once; the
  system allows one refusal, and setting the active face works once) and sets the face active, otherwise it tells the wearer to pick it in the
  watch-face picker. An update of the watch app updates the installed face (the `MY_PACKAGE_REPLACED` receiver, and at every app start)
  when the bundled versionCode is higher.
- **Permissions and Play.** `com.google.wear.permission.PUSH_WATCH_FACES` and `com.google.wear.permission.SET_PUSHED_WATCH_FACE_AS_ACTIVE`
  in `:wear`. Read the current [Watch Face Push policy](https://developer.android.com/watch-face-push-policies) before each release; the
  watch app's listing (Wear OS form factor) must describe the bundled faces. No network request: the faces ship in the app and are
  pushed locally, so PRIVACY.md does not change.
- `res/raw/watchface.xml` of each flavour is generated by the face generator in `wear-watchface/tools` (commit the result). Manual
  validation: `java -jar validator-push-cli-<version>.jar --apk_path=<face>.apk --package_name=app.fieldtick`.
- The Status complication also exposes the alarm level as a RANGED_VALUE (0..5, see `ComplicationFactory`);
  the faces colour the status text and the bezel band from it.

## Google Play build (no "update the watch from the phone")

Sideload builds (the default, and what CI and the release workflow produce) can install or update the
watch app from the phone: Settings › Watch › **Install on watch**. You pick the watch APK, and FieldTick first
checks that it is the FieldTick package and is signed with the same key as the phone app. Then:

- **FieldTick already on the watch:** the APK is sent over the Wear Data Layer in chunks and committed on the
  watch through `PackageInstaller`; the wearer confirms the install on the watch.
- **FieldTick not on the watch yet:** the phone installs it over ADB-over-Wi-Fi (Wireless debugging; the phone
  discovers the watch and pairs with the pairing code shown on the watch).

Google Play keeps installs and updates with Play, so the Play build leaves all of it out:

```sh
./gradlew :app:assembleRelease :wear:assembleRelease -Pfieldtick.playBuild=true
```

`-Pfieldtick.playBuild=true` (read in the root `build.gradle.kts`) changes nothing about task names. Each module
then compiles `src/play` instead of `src/sideload`:

| Module | Left out of the Play build |
|---|---|
| `:app` | the Install-on-watch dialogs and installers (`WatchApkInstaller`, the ADB wizard), the `:core:adb` dependency (ADB client with its own SPAKE2 implementation), `ft_settings_watch_install_*` / `ft_adbinstall_*` strings |
| `:feature:settings` | the "Install on watch" button and its label |
| `:core:wearbridge` | `ApkTransfer`, `ApkPusher`, `ApkAssembler` (the APK-over-Data-Layer transfer) |
| `:wear` | `WatchApkReceiver` / `ApkInstallResultReceiver`, the `REQUEST_INSTALL_PACKAGES` permission, the receiver declaration, the install-confirm notification and strings |

CI compiles and tests this configuration and fails if the merged release manifests still contain
`REQUEST_INSTALL_PACKAGES` / `ApkInstallResultReceiver` or the phone's runtime classpath contains `:core:adb`. The release workflow builds both: the sideload APKs first, then the Play bundles (`bundleRelease`, see [Uploading to Google Play](#uploading-to-google-play)). Locally, do not mix the two
configurations in one build directory without running the other configuration's build again afterwards.

### Uploading to Google Play

The release workflow builds the Play bundles with `-Pfieldtick.playBuild=true` (Play source set, no phone-to-watch install, Play permission set) and
`-Pfieldtick.androidAuto=false` (set the repository variable `FIELDTICK_ANDROID_AUTO=true` to include the car app for the Android Auto review track). They are
signed with the same key as the APKs. Locally: `./gradlew :app:bundleRelease :wear:bundleRelease -Pfieldtick.playBuild=true`
(`app/build/outputs/bundle/release/app-release.aab`, `wear/build/outputs/bundle/release/wear-release.aab`; the watch faces are inside
the watch bundle, there is no separate face bundle).

| File | Goes to | versionCode (0.2.0) |
|---|---|---|
| `fieldtick-phone-play-<tag>.aab` | the FieldTick listing (`app.fieldtick`), phone form factor | 20000 |
| `fieldtick-watch-play-<tag>.aab` | **the same listing**, Wear OS form factor (Play Console > Release > Advanced settings > Form factors) | 20001 |

The versionCodes are unique within a listing (the last digit is the form factor, see [Versioning](#versioning-and-changelog)). There are no watch-face apps in Play any more. Upload the phone and watch bundles to the same release of the same track.

- **Signing and Play App Signing.** Google Play must use **our own key** as the app signing key, so that the Play builds and the GitHub APKs share
  one signature (and the Wear Data Layer keeps pairing phone and watch). First-time setup, per app: Play Console > Test and release > App integrity (Setup >
  App signing) > choose **"Use a different key"** > **"Export and upload a key from a Java keystore"**. This runs Google's PEPK tool with the same keystore
  file (`fieldtick-release.jks`) and the alias `fieldtick`, and uploads an encrypted copy of the key. After that no separate upload key is
  needed (you may add one later). **A lost key can't be recovered from Google** (Play stores it, but only to sign; it will not give it back), so the
  two-copies backup of the keystore and its password is essential. The keystore is PKCS12 (the `keytool` default), so the key password is the same as the keystore password:
  `FIELDTICK_KEY_PASSWORD` gets the same value as `FIELDTICK_KEYSTORE_PASSWORD`. 
- **Mapping files.** Release builds of the phone and watch apps are shrunk by R8 (see [Testing the shrunk release build](#testing-the-shrunk-release-build)). Class and method names are not obfuscated, so crash reports are readable without it, but R8 inlines and moves code and writes `r8-map-id-…` in place of the source file name, so files and line numbers are only exact with the mapping. For a stack trace from a sideload APK (a GitHub issue, a crash report shared from the app), unzip `fieldtick-mappings-<tag>.zip` and run `retrace fieldtick-phone-<tag>-mapping.txt trace.txt` (`retrace` is in the Android SDK command-line tools) with the mapping of that release. The Gradle plugin puts the mapping inside each bundle (`BUNDLE-METADATA/com.android.tools.build.obfuscation/proguard.map`), so Play
  picks it up with the upload and there is nothing extra to do; it is never delivered to devices. Check it once in Play Console > the release > the bundle's
  App bundle explorer > Downloads ("Deobfuscation file" is listed). If it is missing, upload `fieldtick-phone-play-<tag>-mapping.txt` (from `fieldtick-mappings-<tag>.zip`) / `fieldtick-watch-play-<tag>-mapping.txt` there (Upload deobfuscation file); use the `-play-` files, the sideload ones belong to the GitHub APKs. (The embedded watch faces are code-free and have no mapping: R8 is on for them only to strip the generated `R` classes.) The phone bundle contains prebuilt native libraries from dependencies; Play may note that no native debug symbols were uploaded, which can be ignored.
- **Testing first.** Upload to **internal testing** first (available within minutes, no review), install through the opt-in link on a phone and a paired
  watch, then promote to closed testing and later production. Never upload `…-unsigned.aab`: it is a build without signing secrets, for checking only.
- **Android Auto closed track.** The default Play bundle has no car app. For the Android Auto review, rerun the release workflow with `FIELDTICK_ANDROID_AUTO=true`
  (or build locally with `-Pfieldtick.androidAuto=true`), upload that bundle to a **closed** track, and read the review email before promoting (blocking on open
  testing and production, see [Android Auto](#android-auto-car-app)). Do not publish the car-app bundle to production before it passes.
- **Declarations.** Check the Data safety form, the full-screen intent declaration and the foreground-service declarations below before the first production release.

Play release checklist:

- [ ] The release workflow finished and the release has the four `…-play-<tag>.aab` files (not `-unsigned`) in `SHA256SUMS.txt`.
- [ ] The phone and watch bundles go to the same listing and release. The watch faces are inside the watch bundle.
- [ ] Play App Signing uses our own key (first release only), and the keystore has two backups.
- [ ] Internal testing: install on a phone and a paired watch, check pairing and the Play permission set (no install-on-watch).
- [ ] Listing texts and images for this release (`play-listing-assets.zip`), Data safety, full-screen intent and foreground-service declarations are current.
- [ ] Android Auto only on a closed track, see above.

### Runtime permissions and battery optimisation (Play policy)

- Every runtime permission is asked just in time, at the first use of its feature, after a short in-context
  explanation sheet (`app/.../ui/permissions`). Onboarding ("What FieldTick may ask for, and why") only describes
  them and never shows a system dialog. "Try with simulator" needs no Bluetooth or location; as a survey starts it
  asks for notifications (Android 13+) only.
- **Battery optimisation:** the app does **not** declare `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` and never opens the
  direct "ignore battery optimisations" request. Google Play restricts that permission to apps whose core function
  breaks without it and flags apps that request it automatically. Instead, a dismissible recommendation card on the
  Live tab (shown once a survey has run for 20 minutes) and the setup checklist open the system's battery
  optimisation list (`ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, no permission needed); the user decides there.
  Do not reintroduce an automatic request or the permission without a Play Console declaration.

### Play Console: Watch Face Push permissions

The watch app (`:wear`) declares `com.google.wear.permission.PUSH_WATCH_FACES` and
`com.google.wear.permission.SET_PUSHED_WATCH_FACE_AS_ACTIVE`. Check the current
[Watch Face Push policy](https://developer.android.com/watch-face-push-policies) when uploading: the listing of the watch app should say that
it installs the FieldTick watch faces bundled in the app (no faces from elsewhere, no network). The faces have no Play listing of their
own, so the former per-face apps (`app.fieldtick.watchface.*`) are not created in Play Console; if some were created already, they stay unpublished.

### Play Console declarations: full-screen intent

The watch app (`:wear`) declares `USE_FULL_SCREEN_INTENT`; the phone app does not. In Play Console > App content >
Sensitive permissions > Full-screen intent, declare the **alarm** use case: the full-screen alarm screen opens
over the watch face / with the screen off when a radiation alarm (dose rate at warning level or above) fires or
when the watch stops receiving detector readings ("connection lost" guard alarm). Both are alarms the wearer asked
for by arming the guard. Reminders and prompts (for example "open FieldTick to arm the guard") use a normal
high-priority heads-up and never a full-screen intent (`WatchNotifications.postArmGuard`). On Android 14+ the
grant can be revoked; the watch then degrades to a heads-up and Status offers the system toggle.

## Android Auto (car app)

FieldTick ships a templated Android Auto app (`app/src/auto/.../carapp`, Android for Cars App Library 1.8.0, Apache-2.0), declared in the **IoT** car app category: the connected detector's dose rate and level, Start/Stop survey, Mark spot, last alerts and alarm notifications on the car screen. Design, category decision, risks and the DHU test recipe: [docs/design/CAR_MODE.md](design/CAR_MODE.md), section "Android Auto".

- **Opt-in on Google Play is separate from the app listing.** Play Console > Advanced settings > Form factors > Add form factor > Android Auto; release a build that contains the car app to a testing track first. Every artifact with the car app is reviewed against the car app quality guidelines: not at all on internal testing, non-blocking on closed testing (you get an email, the release still goes out), **blocking on open testing and production**. Use a closed track first and read the review email before promoting. The review can take longer than a phone-only review.
- **Category risk:** Google has no category for measuring devices; IoT ("view device state, one-touch on/off, notifications") is the honest fit, but every official IoT example is a home device and a reviewer may decline it. If the car form factor is refused, either explain the "connected detector" use in the review notes or ship without Android Auto: build with `-Pfieldtick.androidAuto=false` (the default of Play builds), which leaves out the service, the manifest entries and the library. Never switch the category to Navigation, POI or Weather to get approved.
- **Quality rules to re-check before each release** (DHU, with `restrict all`): at most five templates per task (we use two), no animation or scrolling text, buttons answer within 2 s, the car app opens within 10 s, readable in day and night, notifications only for things the driver needs (the notification rate limit is `CarAlertGate`), and nothing on the car screen that needs the phone screen except the "use the phone" message that tells the driver to look at the phone only when it is safe.
- **Release vs. debug host check:** `FieldTickCarAppService` accepts only Google's Android Auto hosts in release builds; debug builds accept any host so the Desktop Head Unit works. Test the release build on a real head unit or Android Auto on a phone before publishing.
- **Play builds** do not contain Android Auto by default (`-Pfieldtick.androidAuto` defaults to off with `-Pfieldtick.playBuild=true`); pass `-Pfieldtick.androidAuto=true` for the car app review track.
- **Sideload builds:** the same APK works with Android Auto when the user enables "Unknown sources" in Android Auto's developer settings. The library is plain AndroidX (no Play services), so the sideload configuration is unaffected.
- **Notifications:** alarm notifications are extended with `CarAppExtender` and posted through `CarNotificationManager` (`AndroidAlarmNotifier`). Pop-ups only for warning and worse, at most 10 an hour (`CarAlertGate`); a tap in the car opens the car app home screen (content intent -> `CarNotificationReceiver` -> `CarContext.startCarApp`), never the phone UI.

### Manual test: Desktop Head Unit (owner, needs a phone with Android Auto from Play)

The emulators of this project are `google_apis` images without Android Auto, so the DHU cannot be driven there. On a real phone:

1. Phone: Android Auto app > Settings > tap "Version" 10 times > menu (three dots) > Developer settings > "Start head unit server". Debug builds accept the DHU host; for a release build also tick "Unknown sources" (Developer settings) if it is sideloaded.
2. Computer: SDK Manager > SDK Tools > "Android Auto Desktop Head Unit Emulator". Connect the phone by USB, `adb forward tcp:5277 tcp:5277`, then run `$ANDROID_HOME/extras/google/auto/desktop-head-unit` (add `--usb` for a wired phone). In the DHU console: `day` / `night` toggles light and dark; `restrict all` simulates driving restrictions (type `restrict none` to lift them).
3. Developer settings > "Enable debug overlay" to see the step counter of the template task.
4. In the launcher of the DHU open "FieldTick" (category IoT). Check, in order:
   - Opens in under 10 s with no detector: "No survey running", "Not connected", "None"; both buttons visible.
   - Press Start survey with no detector: one "Use the phone" message that tells the driver to look at the phone only when it is safe; Back returns home.
   - Connect a detector on the phone, press Start survey: toast "Starting survey...", the value appears and updates (never faster than every 3 s); the step counter stays at 1 or 2 while the value changes for several minutes.
   - Raise the level (use the simulator or a test source): the level word (Normal/High/...) and the colour change within about 1 s; the text stays readable in `day` and `night`.
   - Mark spot: toast "Spot marked" (or "No position yet" without GPS); works with `restrict all` active.
   - Alerts: list shows the latest alerts, newest first, never more than the host limit; Back returns.
   - `restrict all` while on the home screen: nothing disappears, nothing needs typing; there is no text input anywhere.
   - Switch the phone to another app and back: the car screen shows the live state again (EP-2).
   - Kill the app on the phone (swipe it away) while the car screen is open: the car app reconnects or shows an error that goes away on re-open; no crash dialog.
5. Notification: trigger a warning (lower the warning threshold on the phone). A pop-up appears on the car screen once; tapping it opens the FieldTick car home screen, not the phone UI. A second warning inside a minute does not pop up again (only in the notification centre). A "notice" level never shows in the car.

### Manual test: real car / real Android Auto (before Play production)

Install the release build (signed with the release key, from the closed testing track), connect the phone to the car (USB or wireless Android Auto) and repeat step 4 and 5 above while parked, then once more driving (passenger operates, or only look at the notification pop-up): the pop-up must not repeat, and the car must not show any phone-only prompt. Confirm FieldTick appears in the Android Auto launcher under the IoT apps, and that other apps' notifications are not affected. Check the Play Console "Android Auto" pre-launch / review email before promoting to production.

- **Not covered:** Android Automotive OS (cars with Google built in) needs its own `app-automotive` module, `uses-feature automotive`, a dedicated track and screenshots; it is not part of this build.

## Foreground service declaration videos

Play Console (App content > Foreground service permissions) wants a short video per foreground-service type
showing the user-facing feature that needs it. They are generated, not recorded by hand: the instrumented
tests tagged `@DemoVideo` (`app/src/androidTest/.../demo`, `wear/src/androidTest/.../demo`) walk a real user
journey on an emulator with the built-in simulator (no detector, phone or network service), paced with
on-screen captions. `tools/fgs-videos/record.sh` records each one with `adb -s <serial> shell screenrecord`.

**Trigger:** Actions > *FGS declaration videos* > *Run workflow* (also runs when a release is published, or on a
pull request labelled `fgs-videos`). It builds the Google Play configuration (`-Pfieldtick.playBuild=true`).
**Where:** the run page, Artifacts: `fgs-videos-phone` and `fgs-videos-watch` (90 days). The watch job is
`continue-on-error` because Wear OS images are the least reliable part on hosted runners; if it fails, record
it locally. Locally (emulators only, never a real phone; the serial is required):

```sh
./gradlew -Pfieldtick.playBuild=true :app:assembleDebug :app:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5554 install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
tools/fgs-videos/record.sh emulator-5554 phone out            # add a demo name to record just one
# watch: :wear:assembleDebug :wear:assembleDebugAndroidTest, install on the Wear OS emulator, then
tools/fgs-videos/record.sh emulator-5556 wear out
```

| Video | Foreground service type | What it shows |
|---|---|---|
| `phone-connected-device.mp4` | `connectedDevice` | Simulated detector connected, live reading, ongoing notification, app in the background, back via the notification, Stop |
| `phone-location.mp4` | `location` | Survey started by the user, GPS track growing on the Map (mock GPS), notification with the survey running, Stop |
| `phone-microphone.mp4` | `microphone` | Audio-input detector: Connect > Audio, microphone permission prompt, user starts counting, indicator + notification, Stop |
| `wear-watch-guard.mp4` | `specialUse` (watch) | Phone relays readings, the watch guard arms (Status: Armed, ongoing notification), phone goes silent, guard alerts the wearer. (Wear OS does not list ongoing foreground-service notifications in the stream, so the video shows the guard through Status: Armed.) |

`dataSync` is not declared: it belonged to the optional Google Drive sync, which is off unless a build passes
`-Pfieldtick.driveSync=true` (the Drive module's manifest adds it). Do not upload a Drive build to Play without
declaring it (video: "Back up now" from Settings > Backup, not the automatic backup).

Declaration text to paste (adjust if features change):

- **connectedDevice.** FieldTick keeps a continuous link (Bluetooth LE / Classic, USB, LAN or audio cable) to a
  radiation detector the user connected. While a survey runs the service holds that link, shows the live dose
  rate in an ongoing notification and raises alarms. If it were interrupted the user would lose the live
  reading and the alarms while the phone is in a pocket or the screen is off; the user can stop it any time
  from the notification.
- **location.** While the user's survey runs, the service records the GPS track and tags every reading with its
  position, so the dose map and finds are correct with the screen off or another app in front. It starts only
  from a user action with the app visible, never in the background on its own, and shows the ongoing
  notification. Location stays on the device. If it stopped, the track would have gaps.
  The same `location` type is used a second time, by `GroupPositionService`: a member of a group outing who has no
  detector running can switch on "Share my position" in the Group screen; the service then passes the phone's GPS
  position to the other group members' phones (end-to-end encrypted, never to a server) until the user taps Stop in
  the notification, the outing ends or the phone leaves it. Started only from that user action with the app visible.
  No new foreground-service type or permission is needed, so the existing `location` declaration covers it (add
  this sentence to the declaration text and show it in `phone-location.mp4` if Play asks). Battery: continuous GPS,
  roughly the cost of a navigation app with the screen off; the Group screen says so next to the switch.
- **microphone.** For audio-input detectors (a Geiger counter's output into the headset jack / USB-C audio
  adapter, or its clicks picked up by the microphone) the user starts counting in Connect > Audio. The service
  analyses the audio input only while counting, in memory, and nothing is recorded, stored or sent. It starts
  only from the foreground after the user granted the microphone permission; the system microphone indicator
  and the notification are visible. If it stopped, counting would silently end with the screen off.
  The same microphone permission is used for **voice notes** on finds, but not through the service: the app records
  a note (up to 2 minutes) only while the user holds or taps the record button and the app is on screen, and
  stops and saves it when the app goes to the background. The `.m4a` stays in the app's private storage and
  leaves the device only through a backup or a trip the user shares with "Include voice notes" ticked. The optional
  transcription uses only Android's on-device recognizer. For the Play Data safety form: audio is not collected
  (it is not transmitted off the device).
- **specialUse (watch).** While a survey runs on the paired phone, the watch guard service shows the live reading
  and alerts the wearer when the phone stops relaying detector readings (out of range, phone off), so a lost
  link is not mistaken for "no radiation". It stops itself when the survey ends or the user stops it
  (Actions > Stop guard). Subtype property: `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` in the watch manifest.

The tests need the emulator to allow mock locations for the app (`record.sh` and the location demo set the
`appops` entry themselves) and take `pm clear` first, so every video starts from a fresh first run.

## SPAKE2 interop check

Re-run after any change to `core/spake2` `Spake2.kt` / `core/adb` `AdbPairing.kt`: build the test classes
(`./gradlew :core:adb:testClasses :core:spake2:classes`) and run `core/adb/interop/run-interop.sh` (needs JDK 25 and the
real `adb`; the harness is a local fake pairing server, no device involved). The right code must
print "Successfully paired to 127.0.0.1:<port> [guid=InteropServer]", a wrong one must fail. Details:
`core/adb/README.md`.

## Supported detectors README

The **Supported detectors** section is generated from JSON metadata beside each production driver;
there is no central README detector list. After adding a driver or changing its metadata, run:

```sh
./gradlew generateDocs
./gradlew checkDocs
```

The first command rewrites only the regions between a BEGIN GENERATED and an END GENERATED comment, the supported-detectors
section among them. The second exits non-zero when one is stale and is run by CI together with
`:tools:readme-detectors:test`. (`generateSupportedDetectors` and `checkSupportedDetectors` remain as aliases.) The release workflow runs the
generator before collecting release files and includes `README.md` in its conditional README pull
request, alongside the screenshots. Every metadata entry must provide either a valid `documentation`
link or an intentional `documentationNote`; the generator checks both the link target and the required
entry. See [Adding a detector](drivers/ADDING_A_DETECTOR.md) for the metadata format.

## Screenshots in pull requests

Every pull request that changes what the screens are rendered from gets one sticky comment (marker `<!-- fieldtick-screenshots -->`) with a collapsible section per screenshot: **changed** screens as the Roborazzi compare image (reference | diff | new), **new** screens (no reference image in that baseline, although Roborazzi still writes a compare image for them) as the actual image alone. `roborazzi-report.py --self-test` covers the classification and runs in CI. If nothing changed, an existing comment is updated to "No screenshot changes"; no comment is created for that.

Flow:

1. `ci.yml`, job `screenshots` (pull requests only): compares against the `roborazzi-baseline` that `main` recorded for the commit the pull request is merged onto (`HEAD^1` of the merge commit; `roborazzi-fetch-baseline.sh` waits up to 15 minutes for that commit's recording job, and if there is no artifact for it records the baseline from that same commit; never a newer or older one, so changes of other pull requests do not show up; the comparison names the baseline used), then `.github/scripts/roborazzi-report.py` builds the artifact `screenshot-report` (14 days): `manifest.json` (`pr`, `head_sha`, `items[] {name, kind: changed|new, file}`) and `images/NNN-<name>.png` (at most 40 images of at most 2 MB each; the rest is listed as omitted). It stays informational and never fails the pull request. Pull requests that change only docs, store listing, workflows (other than `ci.yml`/scripts) skip the comparison and get no comment.
2. `screenshot-comment.yml` (`workflow_run` after `CI`, runs in the context of the default branch): downloads the artifact, validates it, looks up the pull request through the API and publishes. Images go to the orphan branch **`pr-screenshots`** as `pr-<number>/<sha7>/NNN-<name>.png` (only the latest SHA of a pull request is kept; commits are by `github-actions[bot]`), and the comment links them by the commit SHA of that branch (`raw.githubusercontent.com/<repo>/<commit>/...`), so each link is immutable.
3. `screenshot-cleanup.yml` removes `pr-<number>/` when the pull request is closed and weekly; once the branch has more than 100 commits the weekly run replaces its history with one commit. Comments on still open pull requests may then show broken images until the next CI run of that pull request. If a ruleset protects every branch, exempt `pr-screenshots` for `github-actions`.

Security: the workflow is triggered by `workflow_run` precisely so that fork pull requests work (their own token is read-only). It checks out only the default branch (its own scripts), never pull request code, and treats the whole artifact as untrusted: only `manifest.json` and `images/NNN-*.png` files are accepted (no symlinks, PNG signature, size and count limits, names restricted to `[A-Za-z0-9._/ -]`), the manifest's `pr` must be an open pull request whose head SHA equals the SHA of the CI run (stale runs and forged manifests are ignored), and the comment is only ever updated when it was written by `github-actions[bot]`. Event data reaches the script through `env`, never through `run:` interpolation. Permissions: `actions: read`, `contents: write` (the `pr-screenshots` branch only), `pull-requests: write`.

The screenshots come only from Robolectric screenshot tests with made-up fixture data (never real captures). A new screen appears in the comment only when it has a screenshot test (`captureRoboImage`); a screen without one is invisible here.

## README screenshots

The images in [`docs/screenshots/readme/`](screenshots/readme/) are rendered from the app's own Compose and tile code with fixed demo data. There is no device, no account and no personal data.

```sh
./gradlew readmeScreenshots
```

CI runs the same renderer and fails if any tracked or newly generated file under
`docs/screenshots/readme/` differs from the committed images, so a stale screenshot cannot pass unnoticed.

This does two things:

1. It runs only the `*ReadmeShots` Robolectric test classes:
   - `feature/live`, `feature/spectrum`, `feature/sessions`, `feature/settings`, `feature/detectorinfo`: each renders its screen from the module's own preview data;
   - `app`: Map tab, Live alarms;
   - `wear`: watch screens and tile.

   Raw PNGs go to `build/readme-screenshots/raw/<module>/`. Phones are 412 × 892 dp at 2×; the watch is 225 dp round.
2. It runs `tools/readme-composer`, a small JVM program using `java.awt` and ImageIO. It adds:
   - the phone frame and soft shadow;
   - the round watch case and bezel;
   - the rounded share card;
   - the light and dark hero banners.

   It downscales the images and writes palette PNGs (about 1.2 MB in total) to `docs/screenshots/readme/`.

Everything that could vary is pinned:
- the clock (2026-12-23 15:00 Europe/Prague), zone and locale;
- dynamic colour (off; brand palettes are used);
- animations;
- the watch clock (`LocalWatchTimeSource`).

The composer draws no text. Two runs on the same machine produce byte-identical files. Fonts render slightly differently on Linux (CI) than on macOS, so the first release after images were committed from a Mac opens a screenshot pull request even when nothing visible changed.

A few details of how the suite works:
- **Normal builds skip it.** Every test task excludes `*ReadmeShots`, so `./gradlew build` doesn't run it. `readmeScreenshots` switches the test tasks of the modules listed in `tools/readme-composer/build.gradle.kts` to *only* those classes.
- **Rendering one module:** add `-Pfieldtick.readmeShots`, for example `./gradlew :feature:live:testDebugUnitTest -Pfieldtick.readmeShots`.
- **The map is a stand-in.** MapLibre needs OpenGL, which Robolectric doesn't have, so the Map shots use the schematic renderer over an invented topographic backdrop (`drawTopoBackdrop`, enabled only with `LocalSchematicTopoBackdrop`). The overlays are drawn by the app's own code: track, finds, position and community layers. The README says the background is a stand-in.
- **Edge-to-edge as on a phone.** Robolectric has no system bars. `SimulatedSystemBars` gives the screens real status- and gesture-bar insets, so top app bars extend behind the status bar exactly as with `enableEdgeToEdge()`. `StatusBarTest` (app) checks this for every screen.
- **Tile renderer.** The tile is rendered through `DoseTile`'s production layout in a real Robolectric window and captured with the hardware renderer, as in its own tests. The software canvas would draw the round buttons as squares.

### Adding or changing a shot

1. Add a `@Test` to the module's `*ReadmeShots` class. For a phone screen, use `compose.readmePhone("phone_x", PhoneTab.…) { Screen(...) }`. A new module also needs its `testDebugUnitTest` listed in `tools/readme-composer/build.gradle.kts`, and `testImplementation(project(":tools:screenshot-kit"))`.
2. Map the raw name to an output name in `tools/readme-composer/…/Composer.kt`. The composer fails if a raw image is missing or rendered twice, and deletes outputs it no longer produces.
3. Run `./gradlew readmeScreenshots`, look at every image, and reference it in `README.md`.

### Future work: real-device screenshots

A separate job could take screenshots on an emulator with the real MapLibre map. It would use `reactivecircus/android-emulator-runner` on a KVM Ubuntu runner, install the debug app, start the simulator through a debug-only deep link, and run `adb exec-out screencap`. This isn't done yet: emulator boot times, network map tiles and the simulator's random walk make it too flaky to gate a release. The Robolectric suite covers everything except the base map tiles.

## Play listing assets

The Google Play listing (texts and images) lives in the standard fastlane `supply` layout under
[`fastlane/metadata/android/`](../fastlane/metadata/android/), one directory per listing language: `en-US`, `cs-CZ`, `sk`.

| What | Where | Tracked in git |
|---|---|---|
| Title, short description (80 characters), full description (4000) | `<locale>/title.txt`, `short_description.txt`, `full_description.txt` | yes, generated from the templates in `tools/readme-composer/store-listing/<locale>/` (edit those, then `generateDocs`) |
| Release notes (500 characters) | `<locale>/changelogs/<versionCode>.txt` | yes, generated from `store-listing/<locale>/changelogs/<version>.txt` |
| Feature graphic 1024 x 500, icon 512 x 512 | `<locale>/images/featureGraphic.png`, `icon.png` | no, generated |
| Phone screenshots 1080 x 2160 (2 to 8) | `<locale>/images/phoneScreenshots/1.png` ... | no, generated |
| Wear OS screenshots 512 x 512 | `<locale>/images/wearScreenshots/1.png` ... | no, generated |

The images are **not committed to `main`**: they are large, binary and fully reproducible, so they are CI artifacts (the `fastlane/.../images/`
directories are git-ignored) and, for the README gallery, a single force-pushed commit on the orphan branch `store-assets` (below). The texts are reviewed in pull requests like code. Copy rules: factual and concrete, no hype
words, no emoji, no health or safety claims, "not a certified dosimeter" stated, no data collected. `checkStoreAssets` enforces
the limits and a list of banned words.

### How the images are made

The phone screenshots are the real app screens: the same Robolectric `*ReadmeShots` renders the README uses (demo data, pinned
clock, brand colours, see [README screenshots](#readme-screenshots)). `tools/readme-composer` (package
`app.fieldtick.readme.store`) frames each one in a Material 3 Expressive caption layout:

- background: the app's own `primaryContainer` (light or dark, matching the screen), read from `FieldTickPalettes` so it cannot drift;
- a headline of at most two lines (Roboto Flex 34 sp, wght 640, wdth 96, opsz 36) and up to two supporting lines (16 sp, wght 400), left aligned, localised in the
  three languages (Czech and Slovak use the formal "vy");
- the screen in a rounded container (32 dp, the M3 Expressive extra-large-increased corner) with a soft shadow; no device frame,
  no stock imagery;
- layout on an 8 dp grid at 420 dpi (2.625 px per dp). The canvas is 1080 x 2160, which is Play's tallest accepted ratio (2:1).

The feature graphic is the launcher icon (drawn from the vector in `app/src/main/res`), the wordmark and one tagline on the same
container colour, with a wide safe margin. The Wear OS images are the Robolectric watch captures and the emulator watch-face
captures (`docs/screenshots/emulator`), round on black. Captions are localised; the app UI inside the screenshots is English
(one Czech Live shot exists but is a different scene, so it is not substituted).

Listing texts are templates in `tools/readme-composer/store-listing/<locale>/`, and the release notes in its `changelogs/` folder (see [Release notes](#release-notes-whats-new)); the tracked `fastlane/.../*.txt` are generated from them by `generateDocs`. Captions, the order of the shots and the taglines are in `tools/readme-composer/.../store/Captions.kt`. **Group mode:** the list has
an entry `phone_group` (image 2), rendered by `GroupReadmeShots` (`phone_group` / `phone_group_dark`). It is marked optional, so it is skipped with a note
if a raw image of that name is ever missing.
A shot with `enabled = false` stays in the list (its captions are still checked) but is not rendered into the listing: use it for a candidate while the list is at Play's limit of eight.

### Generating

```sh
tools/store-shots.sh   # renders the screens in en, cs and sk (three Robolectric passes), then composes and validates
```

Every locale's screenshots show that locale's UI (the suite is run with `-Pfieldtick.shotLocale=<lang>`, raw images go to
`build/readme-screenshots/raw[-cs|-sk]`). The typeface is Roboto Flex 3.200 (OFL), fetched by the `prepareStoreFonts` task from a
pinned URL with a SHA-256 check into `build/store-fonts`, so local and CI output use the same font; it needs `python3`
(fontTools 4.61.1 cuts the static instances, because Java2D cannot set variable-font axes) and network access the first time.
The font is a build input only and is not part of any artifact. If the download is blocked, place the file
`RobotoFlex-3.200.ttf` (SHA-256 `94a7ea95...ffe63`) in `build/store-fonts/` yourself.

CI does this in `.github/workflows/store-assets.yml`: weekly (Monday 03:23 UTC, only when the inputs changed since the images on the `store-assets` branch were made), at release time (the
zip is attached to the release as `play-listing-assets.zip`), on the `store-assets` label on a pull request and by hand (workflow_dispatch). It does not run on every push to `main`. Download the `play-listing-assets`
artifact; it is the `fastlane/metadata/android` tree.

### The `store-assets` branch and the README gallery

The weekly run (Monday 03:23 UTC) compares the inputs (app UI, captions, listing texts, driver metadata; paths in the workflow) with the commit recorded in the file `SOURCE_SHA` on the `store-assets` branch and regenerates only if they changed since; the release-time call and a manual dispatch always regenerate. When it regenerates on `main` or at release time, its `publish` job force-pushes the images as **one orphan commit** to the branch `store-assets` with layout
`<locale>/featureGraphic.png`, `<locale>/phone/1..8.png`, `<locale>/wear/1..5.png`. The branch never grows and is never merged;
do not commit to it and do not protect it. Branch protection or rulesets must not block the bot's force-push (see
[GitHub setup](GITHUB_SETUP.md#the-store-assets-branch)). The README section "Google Play listing" is generated
(`store-gallery`, rendered by `generateDocs` from the file layout only) and links to `blob/store-assets/...?raw=true`, which works
while the repository is private (for viewers with access) and when it is public. The repository name is a single constant in
`tools/readme-detectors/.../StoreGallerySection.kt`. Until the first run on `main` the gallery images are broken links.

### Description templates, detector models and release-time filling

The listing texts are **templates** in `tools/readme-composer/store-listing/<locale>/` with `{placeholders}` (documented, with their
sources, in that folder's `README.md`): detector models, detector families, examples, app languages, LiDAR regions and the release
version. Nothing is typed by hand. The number of **detector models** counts every model the production drivers name (RC-101,
RC-102, RC-103, RC-103G, RC-110, GMC-280 to GMC-800, FS-600/1000/5000, KC761 A/B/C/CN and so on), supported and experimental
alike, simulators excluded, a model named by two drivers counted once. The models come from the `models` array (with a
`modelsSource` saying which driver table or doc it comes from) in each `core/**/*-driver-metadata.json`; generic user-configured
drivers list none. Add the array when you add a driver (the README detector section shows it as "Models"). Czech and Slovak plural
forms (1 | 2-4 | 5+) are chosen per number with `{name#form1|form2|form3}`.

- `./gradlew generateDocs` writes the tracked `fastlane/metadata/android/*/*.txt`; `checkDocs` (also the pre-commit hook) runs
  `checkStoreListing` and fails if they are stale, if a template or caption contains a literal count, or if a placeholder is unknown
  or undocumented. The tracked outputs stay (reviewable in pull requests, and `fastlane supply` reads them); they only change when a
  template or a fact changes, because `{version}` is not used by default.
- **At release time** `release-please.yml` calls `store-assets.yml` with the new tag (a release created with `GITHUB_TOKEN` starts no
  `release` event; a hand-published release triggers it directly). The job fills the templates with `-Pstore.version=<tag>`, renders the
  screenshots, and attaches `play-listing-assets.zip` (filled texts + images) to the release and the texts and images to the
  `store-assets` branch, so the Play upload uses texts filled for that exact release.

### Uploading

Either upload by hand in the Play Console (Main store listing, and Translations for `cs-CZ` and `sk`), or with
[fastlane supply](https://docs.fastlane.tools/actions/supply/) from the downloaded tree:

```sh
fastlane supply --package_name <application id> --metadata_path <download>/android --skip_upload_apk --skip_upload_aab \
  --json_key <service-account.json>
```

### Release notes ("What's new")

The notes of each release live in the repository, like the other listing texts: one file per release and language,
`tools/readme-composer/store-listing/<locale>/changelogs/<versionName>.txt` (for example `en-US/changelogs/0.2.0.txt`), at most
**500 characters**, written for users (what they can now do, not commit subjects). `generateDocs` copies them to
`fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt` for the phone app (`…0`) and the watch app (`…1`), which are
uploaded to the same listing and release, so `fastlane supply` finds the notes of every bundle it uploads. (Upload the watch
faces, which are their own apps, with `--metadata_path` of a folder whose `changelogs/<versionCode>.txt` is the same text under the
face's code `…2`, or paste the notes in the Play Console.) Without `--skip_upload_changelogs` supply sends them with the bundles
or to the track you name; for a release already on Play, upload only the notes with `--skip_upload_metadata --skip_upload_images
--skip_upload_screenshots --skip_upload_apk --skip_upload_aab` and `--version_code`.

**Each release adds one file per language.** `checkDocs` fails when a text is over 500 characters, when the languages differ, when
a tracked `changelogs/<versionCode>.txt` is stale, and when the newest notes are older than `version.txt`, so the release pull
request (which bumps `version.txt`) cannot pass CI without notes for its version. Write the notes ahead of the bump, in the
documentation pass of the release (see AGENTS.md), and run `./gradlew generateDocs`.

Before a release, re-read the listing texts and the captions against the shipped features (group mode, spectra along the walk, geology overlay, sound profiles, dose comparisons, nuclide facts, bGeigie log export).

## Privacy policy and Play Data safety

The policy is [`PRIVACY.md`](../PRIVACY.md) (+ `PRIVACY.cs.md`, `PRIVACY.sk.md`). The app bundles all three as assets
(`assets/privacy/`, copied by `copyLicenceTexts`) and shows the one for the device language under Settings › About › Privacy
policy, with an "Open online version" link.

**Public URL (Play Console › App content › Privacy policy).** https://github.com/mich41v4294/fieldtick/blob/main/PRIVACY.md
(`privacy_policy_url` in `feature/settings/src/main/res/values/privacy_url.xml` is the single place the app reads it from).
The repository is public since the first release (0.1.0), so this URL is reachable; use it in Play Console. The interim
gist used for pre-release testing tracks is no longer needed and can be deleted.

### Data safety answers (default build, Play)

Play Help ("Provide information for Google Play's Data safety section") defines: *"Collect" means transmitting data
from your app off a user's device*; *"Sharing" refers to transferring user data collected from your app to a third
party*, with exemptions for service providers, legal purposes, **"a specific user-initiated action, where the user
reasonably expects the data to be shared"**, and anonymised data; on-device-only processing is not collection.

| Question | Answer | Why |
|---|---|---|
| Does the app collect or share any of the required user data types? | The developer collects nothing: there is no developer server, no analytics/ads/crash SDK and no account. | Policy section 2 |
| Data **shared** with third parties | None declared | Exports, backups and shares go only where the user sends them (user-initiated, expected: exempt from "sharing") |
| Data encrypted in transit | Yes | HTTPS for map and community requests; TLS for MQTT when enabled; group mode payloads are end-to-end encrypted |
| Group mode (design decision D10) | Still "No data collected" and "No data shared" | Position, dose and finds go only to the phones of group members the user invited, over Nearby/LAN, encrypted with keys only members hold; no developer server or relay can read them, and the user starts it (create/join + outing). Re-read the exact Data safety wording at submission: it must still say data that is end-to-end encrypted so that nobody but sender and recipient can read it is not "collected", and a user-initiated transfer is not "sharing". Google Play services' own Nearby handling is Google's. Foreground service declaration for `connectedDevice` adds: "also keeps a direct encrypted link to friends' phones during a user-started group outing". |
| Map search (online place search, on by default) | Still "No data collected" and "No data shared" | The text typed into the map search (3+ characters, debounced) and the map-view centre go to Photon (photon.komoot.io; Nominatim only on an explicit submit after Photon failed) as a direct, user-initiated request, in the same class as map tile requests: the user reasonably expects a place search to ask a geocoder, nothing goes to the developer, no identifier is sent and results are cached in memory only. The switch in the search panel ("Online place search") turns it off; places are then looked up in the bundled GeoNames list only. Re-read the Data safety wording at submission; if Play treats typed search text as "collected", the declaration is "Search history: not collected, processed ephemerally, sent to a third-party geocoder on user action". |
| BfS ODL dose-rate layer (Layers › Advanced › Community, off by default) | Still "No data collected" and "No data shared" | With the layer on and the map idle, the map area (bounding box, as WFS `bbox`) goes to www.imis.bfs.de (Bundesamt für Strahlenschutz) for the hourly ambient dose rate of the German probes: a direct, user-initiated, read-only request in the same class as map tiles and the other community layers. Nothing else is sent (no point ids, no identifier), an answer is cached on the device for an hour, nothing is polled in the background, and nothing goes to the developer. Listed in PRIVACY*.md section 3. Licence: Datenlizenz Deutschland – Namensnennung – Version 2.0, credited in the map attribution and the detail sheet. |
| Geology overlay and tap-to-identify (Layers › Advanced › Geology & radiation, off by default) | Still "No data collected" and "No data shared" | With the layer on, tiles come from tiles.macrostrat.org (tile coordinates only); a tap on the map sends the tapped latitude and longitude and the zoom to macrostrat.org/api, a direct, user-initiated request in the same class as map tiles and place search. Nothing goes to the developer, no identifier is sent, nothing is prefetched, and answers are kept only in a capped on-device cache (300 places). Listed in PRIVACY*.md section 3. National Czech/Slovak geological services are not used (licence unverified, see docs/MAP_LAYER_SOURCES.md). |
| Historic imagery layer (Layers › Background › Historic, off by default) | Still "No data collected" and "No data shared" | With the layer on, tiles come from geoportal.cuzk.gov.cz (archival orthophoto, one WMS layer per year) and ags.cuzk.gov.cz (current orthophoto) and gis.cenia.cz (CENIA: the II. and III. military surveys and the historical orthophoto of the 1950s, published only in S-JTSK, so the phone requests the few source tiles a visible tile needs and warps them on the device): tile coordinates of the area shown and the chosen year (zoomed out, the other archive years of the same period for the same tiles, so that their patchy coverage adds up), plus (so that the timeline lists only years with imagery in the view) one 32 × 32 px test image of the area shown per archive year after the map rests, at most three at a time, answers kept in memory only; read-only, a direct request in the same class as map tiles. Nothing goes to the developer, no identifier is sent, tiles are not prefetched or part of offline packs. Listed in PRIVACY*.md section 3. Licences: ČÚZK open data, attribution "© ČÚZK"; CENIA military surveys without conditions (courtesy credit "© CENIA (podklad © VGHMÚř)"); CENIA historical orthophoto CC BY 4.0 with the mandatory credit line shown in the layers sheet. |
| Protected areas overlay (Layers › Advanced › Nature & land, off by default) | Still "No data collected" and "No data shared" | With the layer on, WMS tiles come from gis.nature.cz (AOPK ČR; tile coordinates only, Czechia only); a direct, user-initiated request in the same class as map tiles. Nothing goes to the developer, no identifier is sent, tiles are not part of offline regions or packs. Listed in PRIVACY*.md section 3. |
| Cadastral parcels and Contour lines overlays (Layers › Advanced › Nature & land, off by default) | Still "No data collected" and "No data shared" | With a layer on, WMS tiles come from services.cuzk.cz (ČÚZK cadastral map, zoom 16 and closer) or ags.cuzk.gov.cz (ZABAGED contour lines, zoom 14 and closer): tile coordinates only, Czechia only, read-only; a direct, user-initiated request in the same class as map tiles. Nothing goes to the developer, no identifier is sent, tiles are not part of offline regions or packs. Listed in PRIVACY*.md section 3. Licence: ČÚZK open data, attribution "© ČÚZK". |
| Photos linked in imported GPX files | Still "No data collected" and "No data shared" | When the user opens one imported point's details, its photos are fetched over HTTPS straight from the host the file names, a direct, user-initiated request in the same class as map tiles; nothing is fetched in the background or for points not opened, and nothing goes to the developer. Other links open in the browser. Policy section 3 lists it |
| Brother label printing (Settings › Printers) | Still "No data collected" | Labels go only from the phone to a printer the user set up, over the local network (raw port 9100) or Bluetooth; nothing is sent to the developer or to any internet service. The label shows the details the user ticked (location off by default). Needs the existing local-network (Android 17) and Bluetooth-connect permissions; no new permission. |
| QR label scanner (camera permission) | Still "No data collected" | The live camera image is analysed in memory on the device and never stored or transmitted; a printed label holds only a random find ID (no location, name or reading). `CAMERA` is not a restricted permission and needs no Play declaration; it is also asked before *Take photo* because Android requires it once declared. |
| Users can request deletion | Not applicable (nothing is held by the developer); the policy explains in-app delete / uninstall | Policy section 6 |

**Decision (2026-12-26): declare "No data collected".** Nothing is collected unless the user opts in for debugging
(*Capture raw data*, off by default, and the bug-report ZIP), and even then the files stay on the device until the user shares
them; nothing is shared automatically. Requests the user triggers straight to third-party services (map tiles, Žhavá místa,
BfS ODL probe reads (the map area only), Safecast reads (the map area, plus individual point details by id for the rows of an open list, at most 20 per list, to show real names), photos linked in an imported GPX point the user opens, the user's own MQTT broker) go to those services, never to the developer, and the policy (section 3) lists them.
Safecast/Žhavá místa/BfS are read-only; the app uploads no measurements anywhere.
