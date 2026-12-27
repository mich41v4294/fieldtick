## Summary

<!-- What changed, and why? Link any related issue (Fixes #123). -->

The pull request title must follow Conventional Commits (`feat: ...`, `fix(map): ...`; see CONTRIBUTING.md, "Commit messages and releases"): it becomes the changelog entry when the PR is squash-merged.

## Checklist

<!-- Tick what applies, delete the rest, and add what you actually ran. -->

- [ ] Tests added or updated for behaviour changes; `./gradlew build` passes
- [ ] Generated docs are current: `./gradlew generateDocs` (check with `./gradlew checkDocs`); never edit generated regions by hand
- [ ] User-visible strings exist in English, Czech and Slovak (`values`, `values-cs`, `values-sk`)
- [ ] UI change: added the `update-screenshots` label (regenerates README screenshots) and checked the screenshot comparison in CI
- [ ] New or updated dependency: its licence is allowed (licensee) and NOTICE / third-party docs are regenerated
- [ ] No keystores, tokens, private GPX files, coordinates or other personal data in the change
- [ ] Device or integration testing where relevant (describe below)

## Notes

<!-- Screenshots, migration notes, privacy or security impact, and remaining risks. -->
