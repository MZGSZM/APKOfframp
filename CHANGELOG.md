# Changelog

All notable changes to this project will be documented in this file.

## [Unreleased]

## [1.1.1] - 2026-12-26

### Added

- This changelog. Release notes now come from it, since the list of commits they used before did not say much about what changed for you.
- Test builds can go out as pre-releases, such as 1.2.0-rc1, so a version can be tried before it is final.

### Changed

- Updated the libraries the app is built with: Compose 1.13.1, AndroidX Core 1.20.0, Kotlin 2.5.0 and kotlinx.serialization 1.13.0, to stay on current versions. The app should work the same as 1.1.0.
- Building it yourself now needs the Android 37.1 SDK platform, since Compose 1.13 does not build against 37.0. It also moves to Gradle 9.9.4 and Android Gradle plugin 9.5.3. The app still targets API level 37, so Android treats it the same.
- Releases are built by running the Release workflow by hand on a published release's tag, instead of on every pushed tag. If you have a fork with its own releases, the new steps are in the README.

## [1.1.0] - 2026-10-29

### Added

- The Add app dialog asks which destination to use when you have more than one, so the first upload already goes to the right server.
- The detail screen shows which destination each kept version is on when you have more than one, since moving an app leaves its older files on the old server.

### Changed

- Changing an app's destination or folder sends the installed version there right away, since the new folder used to stay empty until the app's next update. Anything still queued or running for the old place is cancelled.
- The default destination's own Default switch is locked on, since turning it off left apps set to Default with nowhere to upload. To move the default, turn it on for another destination.

### Fixed

- Apps set to a destination other than the default no longer upload to the default one. The destination you picked could be reset while an upload was running, before or after you saved it.

## [1.0.1] - 2026-10-28

### Added

- Each release has a signed build provenance attestation (`.sigstore.json`), so you can check that the APK was built by this repository's release workflow and not on someone's laptop.
- The README lists the release certificate's SHA-256, so you can check the signature of a download.

## [1.0.0] - 2026-10-28

### Added

- First release.

[Unreleased]: https://github.com/MZGSZM/APKOfframp/compare/v1.1.1...HEAD
[1.1.1]: https://github.com/MZGSZM/APKOfframp/compare/v1.1.0...v1.1.1
[1.1.0]: https://github.com/MZGSZM/APKOfframp/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/MZGSZM/APKOfframp/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/MZGSZM/APKOfframp/releases/tag/v1.0.0
