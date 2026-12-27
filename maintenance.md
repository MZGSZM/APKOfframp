# Maintenance

How to check APK Offramp every couple of months, how to test a change, and where things are.

Last checked: not yet

## What can go stale

* The libraries and Gradle, in `gradle/libs.versions.toml` and `gradle/wrapper/gradle-wrapper.properties`. Old ones miss security fixes, and the longer they wait the harder the update gets.
* The actions in `.github/workflows`. Each is pinned to a commit, so none of them updates by itself. GitHub retires old ones, and then every workflow that uses them fails.
* The `ubuntu-latest` runner the workflows run on. GitHub moves it to a new Ubuntu every two years or so, and a tool the workflows need can go missing.
* The copyparty protocol in `app/src/main/java/com/mzgszm/apkofframp/core/copyparty`. It's a port of copyparty's own `u2c.py`. If a new copyparty changes how uploads work, they fail for everyone who updates their server.
* The workaround for repeated parts, `refuseUnsafeSplit` in `Up2k.kt`. Once copyparty fixes that bug, it can go.
* `targetSdk` in `app/build.gradle.kts`. Android adds rules for background work and network access nearly every year, and new ones only apply once this goes up.
* The cosign command and the oldest safe cosign versions in `README.md`. If they're out of date, people can't check a download, or the check misses something.
* The backup of the signing key. IF IT'S GONE, NOBODY CAN UPDATE OFFRAMP IN PLACE EVER AGAIN.

## Every couple of months

1. Merge the open Dependabot pull requests that pass their checks. You want none left on the [pull requests page](https://github.com/MZGSZM/APKOfframp/pulls).
2. Run the tests on `main`: go to Actions, click **CI**, click **Run workflow**. It should end green. It installs the newest copyparty, so this is also the check that Offramp still works with it.
3. Do the same with **Emulator tests**. It should end green too.
4. Open both runs and look under Annotations. You want no warning that an action or the runner is about to be retired.
5. Look up the current Android version. `targetSdk` in `app/build.gradle.kts` should be at most one behind.
6. Download the newest release and run the cosign command from the [README](README.md#install) on it. It should print `Verified OK`.
7. Open [cosign's security advisories](https://github.com/sigstore/cosign/security/advisories). None should need a newer version than the ones the README names.
8. Get the offline backup of the signing key and run `keytool -list -v -keystore offramp-release.jks -alias offramp`. The `SHA256:` line should match the certificate in the README.
9. In the repository settings, open Environments, then `release`. You should be the required reviewer, `v*` the only tag rule, and all four `OFFRAMP_` secrets should be there.
10. In the repository settings, open Secrets and variables, then Actions. There should be no `OFFRAMP_` secret under Repository secrets, only the variable `OFFRAMP_CERT_SHA256`.
11. Change the "Last checked" date at the top.

## If something is wrong

* A Dependabot pull request fails: open the failed check and read the end of the log. If it says "Could not GET" or "429", run it again, since that's Maven Central turning GitHub's runners away. If the build asks for a newer Android SDK platform, raise `compileSdk` in `app/build.gradle.kts` in that same pull request.
* CI fails on `main` when nothing changed: it's most likely a new copyparty. Compare its `u2c.py` with the one before it, then fix `core/copyparty`.
* A warning about a retired action: check that Dependabot is still on, or look up the action's newest release and put its commit and version in the workflow.
* cosign says something other than `Verified OK`: check that the version is right in all three places. If it is, look up the options in `cosign verify-blob-attestation --help` and fix the README.
* The signing key's backup is missing: GitHub can't show you the secret again, so make a new backup from your own copy of `offramp-release.jks` right away.
* The Release workflow stops: its first job says what's wrong and how to fix it. If it stops later, fix the cause and run it again on the same tag, or delete the release and its tag if the fix has to go in the code.
* A release came out broken: make a new version with the fix. Then mark the old one `[PULLED]` in `CHANGELOG.md`, and leave its entry there.

## When you change something

1. Run the JVM tests: `REQUIRE_COPYPARTY=1 ./gradlew :app:testDebugUnitTest`. It should say `BUILD SUCCESSFUL`. They cover the version rules, naming, bundling and upload client, and they upload to a real copyparty, so they need `pip install copyparty`. Without `REQUIRE_COPYPARTY=1` those are skipped when it's missing. Set `COPYPARTY_PYTHON` if your Python isn't `python3`.
2. Open a pull request. CI and the emulator tests run on it, and both should pass. To run the emulator tests yourself, use `./gradlew :app:connectedDebugAndroidTest`. The full upload test needs two builds of the test app and a server, and the steps for that are in `.github/workflows/emulator.yml`.
3. If you changed a table in `data/Entities.kt`, raise the version in `OfframpDb.kt` and add a migration to `Migrations.kt`. WITHOUT ONE, THE APP CRASHES ON EVERY PHONE THAT UPDATES. Commit the new file in `app/schemas` with it.
4. If you added a setting, or anything else the user can change on a destination or an app, add it to `core/SettingsFile.kt` and `SettingsTransfer.kt` too. Otherwise it gets lost when someone moves to another phone. A test catches a missing setting, but not a missing field of a destination or an app.
5. Add an entry to `CHANGELOG.md`. After a test release is out, a new change goes in a new entry on top, never under the test release.

CI can't test these, so go through them on a test release before the full one:

1. Let the Play Store update a real app while Offramp is closed. It should upload by itself, and the link in the notification and on the detail screen should work.
2. Leave the phone overnight and restart it once, with battery optimization on and then off. New versions should still go up, later than usual at worst.
3. Upload a large app through your reverse proxy, tap both test buttons, and take a permission away on the server. The app should pause, and go on once it's back.
4. On the target device, install a normal app and a split app from the folder with ObtainX. Both should install.
5. Install the test release over the last full one. Your apps, destinations and history should still be there.
6. On Android 12 or later, change the wallpaper and turn on dark mode. The app should follow.
7. Export the settings with passwords and import them on another phone, or after clearing the app's data. It should ask for your screen lock before the export. Afterwards everything should be back, and nothing should upload again.
8. On Android 17 with a server on your home network, tap **Test connection**. It should ask for access to local devices, and work once you allow it.

## Where things are

```
app/src/main/java/com/mzgszm/apkofframp/
  core/          pure Kotlin: naming, URLs, up2k client, bundler, settle check, rotation (unit tested on the JVM)
  data/          Room tables and migrations, settings, Keystore-wrapped password
  system/        reading installed apps, extracting APKs, local network access, screen lock, the exported file
  work/          sweep, upload worker, instant mode, boot receiver
  notify/        channels, notifications, Copy link, Retry and Cancel
  ui/            Compose screens and theme
  SettingsTransfer.kt   export and import; core/SettingsFile.kt has the format and the checks
testapp/         tiny app the emulator test installs at two versions
design/          logo.svg plus generate_icons.py, which writes logo.svg and the launcher,
                 themed and notification icons from one geometry (needs: pip install shapely)
gradle.properties            offrampVersion, the app's version
tools/check_release.sh       checks the tag, its release, the version and the changelog
tools/check_release_apk.sh   checks the signed APK
tools/rehearse_release.sh    builds and checks a release APK with a throwaway key, in CI
tools/release_notes.sh       writes the title and notes from CHANGELOG.md
tools/gradle_retry.sh        runs Gradle again when a download fails
```

Three workflows use them:

* **CI**, on every push to a branch and every pull request: lint, the JVM tests, a debug build, and a rehearsal of the release build. The debug APK is attached to the run.
* **Emulator tests**, on pull requests and `main`: the instrumented tests on Android 15.
* **Release**, only when you run it on a tag: the checks, both workflows above on that tag, the signed build, then the attestation and the upload. The build is the only job that gets the key, and it can't write to the repository. The upload is the only job that can. The build also skips the cache the other workflows fill, so nothing they ran can end up next to the key. Attestations only work on public repositories, unless the account has GitHub Enterprise Cloud.

Two things in the code look odd but are on purpose:

* The settle check runs at the start of the upload job, not before the job is queued. Nothing gets copied until two reads agree either way.
* A staged file is checked by up2k and by its size, not with a hash search, since copyparty's search leaves out hidden files (checked with 1.20.26). The hash search runs after the final move, when the file is visible.
