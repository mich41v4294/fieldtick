# Contributing to FieldTick

Thanks for contributing to FieldTick. The project is pre-release, so bug reports, reproducible examples, documentation improvements, and carefully tested changes are all welcome.

## Code of conduct

Please read and follow the [Code of Conduct](CODE_OF_CONDUCT.md).

## Reporting bugs and requesting features

Use the **Bug report** or **Feature request** issue form when opening an issue. Please search existing issues first and remove personal data, coordinates, credentials, tokens, and other secrets from reports.

For a security vulnerability, please use [the security policy](SECURITY.md) instead of opening a public bug report.

## Development

FieldTick uses JDK 21 and the Android SDK. After installing the prerequisites, run the normal build and test suite from the repository root:

```sh
./gradlew build
```

The generated Supported detectors documentation has its own checks; run them separately:

```sh
./gradlew :tools:readme-detectors:test checkSupportedDetectors
```

If you change README screenshots, regenerate and inspect them with:

```sh
./gradlew readmeScreenshots
```

See [Releasing FieldTick](docs/RELEASING.md) for release workflows, signing, and screenshot details.

## Pull requests

Keep pull requests focused and include tests for behavior changes. Before opening one, run the relevant checks and fill in the pull-request template. Do not commit keystores, passwords, access tokens, private GPX files, or personal location data.

The Supported detectors section of `README.md` is generated from driver metadata. Update the metadata and run `./gradlew generateSupportedDetectors` rather than editing that section by hand. See [Adding a detector](docs/drivers/ADDING_A_DETECTOR.md) for the metadata format.

## Privacy and responsible AI

FieldTick is designed to keep records private by default. Contributions should not expose personal data or require an unnecessary new data collection. AI-assisted code and text are welcome when the author has reviewed, understood, and tested them; please do not submit unreviewed generated content.

## Licence

By contributing, you agree that your contributions are licensed under the project's [Apache License 2.0](LICENSE).
