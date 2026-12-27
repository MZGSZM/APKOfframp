# Changelog

All notable changes to this project will be documented in this file.

## [Unreleased]

## [1.2.0] - 2026-12-26

### Added

- This changelog. Release notes now come from it, since the list of commits they used before did not say much about what changed for you.
- Test builds can go out as pre-releases, such as 1.2.0-rc1, so a version can be tried before it is final.
- On Android 17, Offramp asks for access to local devices when your server has a local address. Without that, Android blocks the connection and it only looks like a timeout.
- It asks for notifications after you add your first app, since the only button for that was deep in Settings.
- Instant mode comes back by itself after an Offramp update, since it used to stay off until you opened the app.

### Changed

- Small chunks are sent together, up to 16 MiB per request and never more than Maximum request size. A 100 MiB app over a connection with 60 ms delay took about 15 seconds before and 9 in testing. If your proxy refuses the larger requests, Offramp goes back to small ones.
- An upload that failed for a reason that will not pass by itself is tried again after 6 hours instead of at every sweep, and alerts once. It used to repeat every 30 minutes. Network trouble is retried for a day.
- Cancel on the progress notification now lasts until you tap Retry or a newer version arrives, since the next sweep used to start the upload again.
- Apps with splits are bundled straight from the install, and nothing is copied for a server that is down or refuses the login. An app needs free space for one copy of itself instead of two.
- A destination that refuses the login is tried again every hour, and the apps waiting for it say why. Before, one refusal stopped it until you edited the destination, while its apps still said "Up to date".
- Changing Wi-Fi only or Charging only applies to uploads that are already waiting, and Upload now says what it is waiting for.
- Updated the libraries the app is built with: Compose 1.13.1, AndroidX Core 1.20.0, Kotlin 2.5.0 and kotlinx.serialization 1.13.0, to stay on current versions.
- Building it yourself now needs the Android 37.1 SDK platform, since Compose 1.13 does not build against 37.0. It also moves to Gradle 9.9.4 and Android Gradle plugin 9.5.3.
- Releases are built by running the Release workflow by hand on a published release's tag, instead of on every pushed tag. If you have a fork with its own releases, the new steps are in the README.

### Removed

- The "Allow unencrypted HTTP" switch. It never worked, since Android blocks plain HTTP for this app, and that block also keeps your password from being sent in the open. Use an https address.

### Fixed

- On a new phone, or after clearing the app's data, the next update deleted the newest old version on the server instead of the oldest.
- Retry, and Re-test and resume, did nothing after a failed destination change or Upload now. The app said "Up to date" and the new place stayed empty.
- After Upload now on a version that was already there, the next update archived it as "unknown" and could delete it.
- An upload interrupted at the wrong moment could keep the new version under the old version's name and delete the real one, on servers without `-e2d`. Tapping Upload now several times did the same.
- A connection lost in the middle of a chunk ended the upload, since copyparty keeps that chunk locked for about two minutes. Offramp now waits for it and goes on.
- Changing an app's folder during an upload blocked the new folder for up to a day. The upload is now finished there.
- A kept version's Copy link could lead to the new version after an interrupted upload.
- Servers with filekeys (the `fk` setting) never worked.
- "Uploading 43%" could stay on the screen after Android stopped the upload.
- Test connection never reported a missing `r`, and Test request size failed on servers that do not allow deleting.
- Removing an app left its versions and history behind, although the dialog said otherwise.
- Rotating the phone cleared the destination form and opened the app from an old notification again. The keyboard and the navigation buttons could cover fields and switches, and the status bar icons ignored the theme picked in Settings.
- TalkBack reads the switches with their labels.
- The README's cosign command rejected genuine downloads on current cosign versions.

### Security

- A password with a letter outside English, such as "ü", was shown in error messages, notifications and the history. It is no longer, it now works, and the update removes it from errors already stored.
- The password no longer follows a redirect to another server, such as a login page in front of copyparty.
- A user name or password typed into the base URL is no longer stored and shown. The update cleans up existing ones.
- An empty reply from something in front of copyparty could have made Offramp delete the app's whole folder on the server. Such replies are now refused.
- The release build does not use the cache that other workflows fill, every action is pinned to a commit, and the signing key can wait for approval in its own environment.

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

[Unreleased]: https://github.com/MZGSZM/APKOfframp/compare/v1.2.0...HEAD
[1.2.0]: https://github.com/MZGSZM/APKOfframp/compare/v1.1.0...v1.2.0
[1.1.0]: https://github.com/MZGSZM/APKOfframp/compare/v1.0.1...v1.1.0
[1.0.1]: https://github.com/MZGSZM/APKOfframp/compare/v1.0.0...v1.0.1
[1.0.0]: https://github.com/MZGSZM/APKOfframp/releases/tag/v1.0.0
