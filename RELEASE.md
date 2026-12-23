# Release Process

Releases of the mParticle Android SDK (`com.mparticle`), its kits, and `com.rokt:rokt-sdk-plus` are prepared and
published by Rokt's SDK maintainers through Rokt's internal release pipeline. This repository runs no release or
publishing workflow and holds no publishing credentials.

Each release:

- Updates `VERSION` to `X.Y.Z` and adds a section for that version to `CHANGELOG.md`, generated from conventional commit
  pull request titles.
- Validates Maven local publication for the core SDK, aggregate kits, isolated kits (`urbanairship-20`, `braze-43`,
  `braze-44`, `ga-23`, and `ga4-23`), and `rokt-sdk-plus`, then publishes the signed artifacts to
  [Maven Central](https://central.sonatype.com/publishing).
- Tags the release commit with the bare version (`X.Y.Z`, no `v` prefix) and creates the GitHub release with that
  version's changelog section as its notes.

To try unreleased changes locally, publish the core SDK to your local Maven repository:

```sh
./gradlew publishMavenPublicationToMavenLocal --no-build-cache
```

## Post-release verification

After a release publishes, verify:

1. The GitHub release exists with the expected tag.
2. The SDK artifact is present in [Sonatype](https://central.sonatype.com/publishing).
3. The kit artifacts are present in [Sonatype](https://central.sonatype.com/publishing).
4. `urbanairship-20`, `braze-43`, `braze-44`, `ga-23`, `ga4-23`, and `rokt-sdk-plus` are present at the release version.
5. Every kit POM depends on `android-kit-base` at the exact release version.
