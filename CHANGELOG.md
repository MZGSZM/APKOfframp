# Changelog

Format: [Better Changelogs](https://github.com/NullAngst/Better_Changelogs)

## 2026.12.28 - v1.2.0 - Safer uploads, password fixes, export and import settings - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.2.0)

* No changes to the app since v1.2.0-rc2.
* Changed the README's cosign command, since new cosign versions warn that one of its options is going away. It checks the same things as before.

Why: Testing rc2 turned up nothing to fix.

## 2026.12.27 - v1.2.0-rc2 - Export and import settings - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.2.0-rc2)

* Added Export settings. It saves the app settings, your destinations and your apps to a file, as a backup or to move to another phone. Apps keep their destination, folder, versions kept and last uploaded version, so the other phone does not upload everything again.
* Added a switch to put the passwords in that file. It is off by default, shows a warning, and asks for your screen lock, since the passwords in the file are not encrypted.
* Added Import settings. It shows every server address and app in the file before anything changes, and asks for passwords that are missing. A file that is damaged or has a wrong value in it is refused as a whole.
* Added "Password missing" for a destination that was imported without its password. Nothing is sent to it until you add one, so refused logins do not pile up on your server.

Why: Setting up another phone, or the same one after a reset, meant entering every destination and app again by hand.

## 2026.12.27 - v1.2.0-rc1 - Safer uploads, password fixes - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.2.0-rc1)

* BREAKING: Releases no longer come with a `.sha256` file. GitHub shows the SHA-256 next to each file on the release page, so compare your download with that.
* SECURITY: Fixed a way for Offramp to delete an app's whole folder on the server. An empty reply from something in front of copyparty was enough. Replies like that are refused now.
* SECURITY: Fixed passwords with a letter outside English, such as "ü", showing up in error messages, notifications and the history. They also work now, and the update removes them from errors already stored.
* SECURITY: Fixed the password following a redirect to another server, such as a login page in front of copyparty.
* SECURITY: Fixed a user name or password typed into the base URL being stored and shown. The update cleans up existing ones.
* SECURITY: Changed how releases are built. The signing key can sit behind an approval, the build does not use the cache other workflows fill, and every action is pinned to a commit.
* Added pre-releases, such as this one, so a version can be tried before it goes out to everyone.
* Added a request for access to local devices on Android 17, when your server has a local address. Without that, Android blocks the connection and it only looks like a timeout.
* Added a request for notifications after you add your first app, since the only button for that was deep in Settings.
* Added this changelog and a maintenance guide. Release notes now come from the changelog, since the list of commits they used before did not say much about what changed for you.
* Changed instant mode to come back by itself after an Offramp update, since it used to stay off until you opened the app.
* Changed small chunks to go out together, up to 16 MiB per request and never more than Maximum request size. A 100 MiB app over a connection with 60 ms delay took about 15 seconds before and 9 in testing. If your proxy refuses the larger requests, Offramp goes back to small ones.
* Changed how often a failed upload is tried again. One that will not pass by itself waits 6 hours and alerts once, instead of repeating every 30 minutes. Network trouble is retried for a day.
* Changed Cancel on the progress notification to last until you tap Retry or a newer version arrives, since the next sweep used to start the upload again.
* Changed apps with splits to be bundled straight from the install, so an app needs free space for one copy of itself instead of two. Nothing is copied for a server that is down or refuses the login.
* Changed a destination that refuses the login to be tried again every hour, and the apps waiting for it say why. Before, one refusal stopped it until you edited the destination, while its apps still said "Up to date".
* Changed Wi-Fi only and Charging only to apply to uploads that are already waiting. Upload now says what it is waiting for.
* Changed the version code, so every test release and then the full one count as an update. With the old numbering Offramp would have skipped 1.2.0 on a phone that had 1.2.0-rc1.
* Changed releases to be built by running the Release workflow by hand on a published release's tag, instead of on every pushed tag. If you have a fork with its own releases, the new steps are in the README.
* Changed the libraries the app is built with: Compose 1.13.1, AndroidX Core 1.20.0, Kotlin 2.5.0 and kotlinx.serialization 1.13.0. Building it yourself now needs the Android 37.1 SDK platform, Gradle 9.9.4 and Android Gradle plugin 9.5.3.
* Fixed the next update deleting the newest old version on the server instead of the oldest, on a new phone or after clearing the app's data.
* Fixed Retry, and Re-test and resume, doing nothing after a failed destination change or Upload now. The app said "Up to date" and the new place stayed empty.
* Fixed the update after an Upload now on a version that was already there. It archived that version as "unknown" and could delete it.
* Fixed an upload interrupted at the wrong moment keeping the new version under the old version's name and deleting the real one, on servers without `-e2d`. Tapping Upload now several times did the same.
* Fixed a connection lost in the middle of a chunk ending the upload, since copyparty keeps that chunk locked for about two minutes. Offramp now waits for it and goes on.
* Fixed a folder change during an upload blocking the new folder for up to a day. The upload is now finished there.
* Fixed a kept version's Copy link leading to the new version after an interrupted upload.
* Fixed servers with filekeys (the `fk` setting), which never worked.
* Fixed "Uploading 43%" staying on the screen after Android stopped the upload.
* Fixed Test connection never reporting a missing `r`, and Test request size failing on servers that do not allow deleting.
* Fixed removing an app leaving its versions and history behind, although the dialog said otherwise.
* Fixed the screens: rotating the phone cleared the destination form and opened the app from an old notification again, the keyboard and the navigation buttons could cover fields and switches, and the status bar icons ignored the theme picked in Settings.
* Fixed TalkBack not reading the switches with their labels.
* Fixed the README's cosign command, which rejected genuine downloads on current cosign versions.
* Removed the "Allow unencrypted HTTP" switch. It never worked, since Android blocks plain HTTP for this app, and that block also keeps your password from being sent in the open. Use an https address.

Why: A review of the whole app found ways to lose old versions on the server and to leak the password, and uploads gave up over problems that pass by themselves.

## 2026.10.29 - v1.1.0 - Pick a destination per app, moved apps upload right away - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.1.0)

* Added a destination choice to the Add app dialog when you have more than one, so the first upload already goes to the right server.
* Added which destination each kept version is on to the detail screen when you have more than one, since moving an app leaves its older files on the old server.
* Changed what happens when you change an app's destination or folder. The installed version is sent there right away, since the new folder used to stay empty until the app's next update. Anything still queued or running for the old place is cancelled.
* Changed the default destination's own Default switch to be locked on, since turning it off left apps set to Default with nowhere to upload. To move the default, turn it on for another destination.
* Fixed apps set to a destination other than the default uploading to the default one. The destination you picked could be reset while an upload was running, before or after you saved it.

## 2026.10.28 - v1.0.1 - Build provenance, certificate digest - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.0.1)

* Added a signed build provenance attestation (`.sigstore.json`) to each release, so you can check that the APK was built by this repository's release workflow and not on someone's laptop.
* Added the release certificate's SHA-256 to the README, so you can check the signature of a download.

## 2026.10.28 - v1.0.0 - First release - Release [here](https://github.com/MZGSZM/APKOfframp/releases/tag/v1.0.0)

* Added everything. This is the first release.
