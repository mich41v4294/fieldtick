# Releasing FieldTick

Two GitHub Actions workflows build FieldTick:

| Workflow | Runs on | Does |
|---|---|---|
| [`ci.yml`](../.github/workflows/ci.yml) | every push to `main`, every pull request, by hand | Runs the supported-detectors generator tests and stale-README check, then `./gradlew build`: compiles everything, runs the unit, Robolectric and screenshot tests and lint. It also re-renders and compares the generated README screenshots. Test and lint reports are uploaded when it fails. |
| [`release.yml`](../.github/workflows/release.yml) | a **published** GitHub release, or by hand | Builds the phone and watch APKs, regenerates the supported-detectors README and re-renders the screenshots. It attaches the release files and opens a pull request if the README files changed. |

Both use [`.github/actions/setup-build`](../.github/actions/setup-build/action.yml) for setup:
- JDK 21 (Temurin);
- the Android SDK packages `platforms;android-37.2` and `build-tools;37.0.0`, cached;
- Gradle with its caches. Only `main` writes the Gradle cache.

Third-party actions are pinned to commit SHAs, with the version in a comment. Update them deliberately.

## Cutting a release

1. Make sure `main` is green in CI.
2. If you want a new version number, bump `versionCode` and `versionName` in **both** `app/build.gradle.kts` and `wear/build.gradle.kts`. Phone and watch should carry the same version.
3. On GitHub, go to *Releases › Draft a new release*:
   - create a tag such as `v0.2.0` on `main`;
   - write the notes;
   - click *Publish release*.
4. The **Release** workflow starts. When it finishes, the release has these files:
   - `fieldtick-phone-<tag>.apk` and `fieldtick-watch-<tag>.apk`. These are signed with the release key when the signing secrets are set; see below.
   - Without signing secrets, you get `…-unsigned.apk` release builds and `…-debug.apk` builds instead. The debug builds are installable, and phone and watch are signed with the same throwaway debug key of that CI run.
   - `fieldtick-screenshots-<tag>.zip`, the README images.
   - `fieldtick-licenses-<tag>.zip`, the project `LICENSE`, `NOTICE`, and full third-party licence texts.
   - `SHA256SUMS.txt`, including checksums for the APKs, screenshots, and licence archive.
5. If the README screenshots or generated Supported detectors section differ from `main`, a pull request **"docs: README updates for <tag>"** opens from the branch `automation/readme-screenshots`. Review the changes and merge it. The pull request is created only when those files differ, so an unchanged release does not create one.

To try the workflow without a release, run it by hand: *Actions › Release › Run workflow*. It builds everything and uploads the files as workflow artifacts (`release-files`, `readme-screenshots`, `readme`). It doesn't touch any release and doesn't open a pull request.

### Repository settings the release workflow needs

- *Settings › Actions › General › Workflow permissions*: allow **"GitHub Actions to create and approve pull requests"**. Without it, the README pull request can't be opened. The APKs are still attached.
- The workflow token has read-only rights by default. Only the jobs that need more ask for it:
  - `attach` gets `contents: write`, to upload to the release;
  - `screenshots-pr` (the README pull-request job) gets `contents: write` and `pull-requests: write`.
  - The `build` job, which runs Gradle, stays read-only.
- Pull requests opened with the workflow token **don't trigger CI**; this is a GitHub rule. To get a CI run on the README PR, close and reopen it, or push a commit to its branch.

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
| `FIELDTICK_DRIVE_CLIENT_ID` | optional | OAuth client ID for *direct Google Drive sync*, passed as `-PfieldtickDriveClientId`. The client must be registered for the release key's SHA-1. See [`drive_setup_guide.md`](../core/drive/src/main/res/raw/drive_setup_guide.md). Without it, that section stays hidden, as in local builds. |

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
The signed APKs are `app/build/outputs/apk/release/app-release.apk` and `wear/build/outputs/apk/release/wear-release.apk`.

## Supported detectors README

The **Supported detectors** section is generated from JSON metadata beside each production driver;
there is no central README detector list. After adding a driver or changing its metadata, run:

```sh
./gradlew generateSupportedDetectors
./gradlew checkSupportedDetectors
```

The first command rewrites only the marked README section. The second exits non-zero when the section
is stale and is run by CI together with `:tools:readme-detectors:test`. The release workflow runs the
generator before collecting release files and includes `README.md` in its conditional README pull
request, alongside the screenshots. Every metadata entry must provide either a valid `documentation`
link or an intentional `documentationNote`; the generator checks both the link target and the required
entry. See [Adding a detector](drivers/ADDING_A_DETECTOR.md) for the metadata format.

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
