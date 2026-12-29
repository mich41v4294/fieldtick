# Google Play description templates

`<locale>/title.txt`, `short_description.txt` and `full_description.txt` are **templates** for the Play listing (locales `en-US`,
`cs-CZ`, `sk`). They contain `{placeholders}` that are filled at build time from the real source of truth, never typed by hand.
The filled output is `fastlane/metadata/android/<locale>/*.txt`: `./gradlew generateStoreListing` (part of `generateDocs`) writes
it, `checkStoreListing` (part of `checkDocs`) fails when it is stale. At **release time** the release workflow fills the
templates again with the release version (`-Pstore.version=<tag>`) and attaches the texts with the images to the release.
Screenshot captions and the feature-graphic tagline (`Captions.kt`) use the same placeholders.

## Syntax

- `{name}` is replaced by the value.
- `{name#one|few|many}` is for numbers: the number followed by the right plural form. English takes two forms (1 | other);
  Czech and Slovak take three (1 | 2-4 | 5 and more, as the number needs, for example after "s" the instrumental case).
  `{detector_models#model|modely|modelů}` gives "1 model", "3 modely", "38 modelů".
- An unknown placeholder, a plural form list of the wrong length, a literal number in front of "detector", "model", "region" and
  the like, an undocumented placeholder and a documented placeholder that does not exist all fail the build.

## Placeholders

| Placeholder | Value | Source |
|---|---|---|
| `{detector_models}` | Number of distinct detector models (RC-101, RC-110, GMC-320, FS-5000 and so on); a model listed by two drivers counts once; simulators and generic user-configured drivers add none | the `models` array (with `modelsSource`) in each `core/**/*-driver-metadata.json` |
| `{detector_families}` | Number of production drivers (detector families), simulators excluded | the same metadata files |
| `{detector_examples}` | "RadiaCode, Raysid, GQ GMC, Rad Pro, ScintiCore and KC761" (checked to exist in the metadata) | `ListingFacts.EXAMPLES` |
| `{detector_list}` | Every family's display name, comma separated | `displayName` in the metadata |
| `{languages}` | The app's UI languages, named in the listing's own language | `app/src/main/res/values-*` directories with a `strings.xml`, plus English |
| `{languages_count}` | Number of those languages | the same |
| `{lidar_regions}` | Number of countries and regions with a LiDAR terrain source | the rows of the source table in `docs/LIDAR_SOURCES.md` |
| `{version}` | Release version without the leading `v` | `-Pstore.version` (release tag) or `version.txt` |

`{version}` is not used by the default templates on purpose: the tracked `fastlane/**/*.txt` must not change on every release
(release-please bumps `version.txt` and `checkDocs` would fail). Use it only if you accept regenerating the tracked texts in the
release pull request.

Adding a placeholder: implement it in `ListingFacts` (`Detectors.kt`), add its name to `NAMES`, and document it in the table above.

## Release notes

`<locale>/changelogs/<major.minor.patch>.txt` holds the "What's new" text of one release (at most 500 characters; no placeholders,
the text is copied as written). `generateStoreListing` copies each to `fastlane/metadata/android/<locale>/changelogs/<versionCode>.txt`
for the phone (last digit 0) and the watch app (1); `checkStoreListing` fails on a text over 500 characters, differing languages, stale
copies, and when the newest notes are older than `version.txt`. Add one file per language for every release.
