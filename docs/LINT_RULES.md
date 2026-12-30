# Architecture lint rules

`tools/lint-rules` holds FieldTick's own Android Lint checks. They turn conventions from [AGENTS.md](../AGENTS.md) and
[the UI style guide](design/UI_STYLE_GUIDE.md) into build failures for new code. The root `build.gradle.kts` (section "Custom lint checks") adds `lintChecks(project(":tools:lint-rules"))` to every Android module, so `./gradlew lintDebug`, which CI
runs for all modules, reports them like any other lint issue. The lint API version is `lintApi` in `gradle/libs.versions.toml`
(AGP version + 23.0.0; bump it together with `agp`).

## Rules

| Id | Severity | What it flags | How to fix |
| --- | --- | --- | --- |
| `ToastInCompose` | error | `Toast.makeText` inside a `@Composable` function or composable lambda (callbacks written in a composable count) | Send a message from the ViewModel and show it with the design-system snackbar host (`FtScreenScaffold` / `FtSnackbarHost`). Services, widgets and non-Compose activities may keep `Toast`. |
| `RunCatchingSuspend` | error | `runCatching { }` whose block calls a suspend function or collects a Flow: it catches `CancellationException` | Rethrow cancellation (`.onFailure { if (it is CancellationException) throw it }` or a `try`/`catch`); a shared `runCatchingCancellable` helper is planned and the message will name it once it exists. Synchronous `runCatching { parse() }` is fine. Work started in `launch`/`async`/`flow { }` inside the block is not counted. |
| `MissingNbspBeforeUnit` | error | A number or numeric placeholder, an ordinary space and a unit (`µSv/h`, `cps`, `km`, `min`, `%`, `°C`, `dB`, `MB`, ...) in string resources of any `values*` folder, and in Kotlin string literals, templates and concatenations | Use `\u00A0` (quick fix available), or better a shared formatter (`DoseFormat` etc.). Single-letter units (`s`, `m`, `h`) are only recognised after a numeric placeholder, because `s` is also the Czech/Slovak preposition. `I18nResourcesTest` already checks string resources in unit tests; the lint rule adds the editor warning and quick fix and covers Kotlin code. |
| `RawMaterialDialog` | warning | Material 3 `AlertDialog` / `ModalBottomSheet` called outside `core/designsystem` | Use `FtAlertDialog` / `FtModalSheet` (or `FtMapSheet` over the map). Every site is migrated and the baselines hold no entry for this rule; it stays a warning only until the open pull requests that still add raw dialogs have merged, then it can become an error. `DatePickerDialog` and the `Dialog` of full-screen viewers are not flagged (see the style guide). |
| `GraphFromComposable` | warning | `context.app.graph` (any read of `FieldTickApp.graph`) inside a composable | Give the screen a ViewModel or a small port interface and build it in the route instead of reaching into the service locator. |
| `DirectSharedPreferences` | error | `Context.getSharedPreferences` (also through `Application`, `ContextWrapper`) in any file outside `core/prefs` | Open the file with `SharedPreferencesKeyValueStore.open(context, PrefsFiles.X)` and use the `KeyValueStore` API (`edit { }`, `getStringSet(key)`, `observe { }`); register a new file name in `PrefsFiles` (never rename an existing one). Unit tests use `InMemoryKeyValueStore` from the `:core:prefs` test fixtures. No baseline: the rule starts at zero findings. |

Composable detection is lexical: inside a function annotated `@Composable`, or in a lambda passed to a `@Composable` parameter, a
parameter named `content`, or `setContent { }`. A nested class or object ends the search.

## Baselines

Existing violations are recorded per module in `<module>/lint-baseline.xml`; lint reports only findings that are not in the
file. A module without the file has no baseline, so any finding there fails its lint run (errors) or shows up in the report
(warnings).

- Fixing a baselined finding needs no extra step. Shrink the file with
  `./gradlew updateLintBaseline -Pfieldtick.updateLintBaseline=true`, and delete a baseline that becomes empty.
- Moving or renaming a file makes its baselined findings look new (entries are matched by file path and message, not by line).
  Regenerate the baseline in the same pull request, and check the diff only removes entries or re-paths them.
- Never add entries for new code: fix it instead. A baseline is a debt list, not a suppression mechanism. For a genuine
  exception use `@Suppress("RuleId")` with a reason.

## Changing a rule

Each detector has tests with positive and negative cases in `tools/lint-rules/src/test` (`./gradlew :tools:lint-rules:test`).
The tests use small stubs (`Stubs.kt`) instead of the Android SDK and Compose, so keep new cases self-contained.
