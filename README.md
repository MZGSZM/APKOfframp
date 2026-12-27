# APK Offramp

APK Offramp copies app updates off a phone that has Play Services and uploads them to your own copyparty server, so a second device without Play Services can install them with ObtainX. It's for anyone who buys apps on one phone and uses them on another one without Google.

![APK Offramp](docs/social-preview.png)

It never talks to Google. The Play Store on your phone does the updating, and Offramp only reads the APK files that are already installed. No root, no Shizuku, no accessibility tricks. It talks to the copyparty destinations you add and nothing else: no analytics, no crash reporting, no update checks.

## How it works

1. A sweep (every 30 minutes by default) or instant mode sees that a monitored app's version code went up.
2. Offramp waits until two reads 30 seconds apart agree, since Play installs splits in several steps.
3. It asks the server whether the login and permissions are fine, so nothing is copied for a server that is down.
4. It copies a single APK into its private cache and checks the copy. Splits are zipped straight from the install, untouched and uncompressed, into one `.apks`. Either way the phone needs free space for one copy of the app.
5. The file goes up to copyparty in chunks under a hidden name, then rotation moves the old version into `older/`, puts the new one in place, and prunes.
6. You get a notification with a Copy link button, and the app's detail screen lists every version kept on the server with its link.

On the server it looks like this:

```
https://files.example.com/apks/com.example.app/
├── com.example.app.apk                  current release, stable name
└── older/
    ├── com.example.app_2.5.0_1230.apk   versionName_versionCode
    └── com.example.app_2.4.9_1228.apk
```

Split apps get `com.example.app.apks` instead. The current file always keeps the same name, so ObtainX can watch one URL forever.

## What you need

* A source phone on Android 8.0 or newer, with the apps you bought.
* A target device with ObtainX and, for split apps, an installer that takes `.apks` (InstallerX or App Manager).
* A copyparty server you control, reachable from the source phone over HTTPS with a certificate the phone trusts. Plain HTTP is not supported, since Android blocks it and it would send the password in the open.
* A copyparty account with `r`, `w`, `m` and `d` on the destination folder. `.` is recommended. The next section says what they are for.

## Set up copyparty

1. Add a private volume and an account for it. I run copyparty with one private volume for this, something like:

   ```
   copyparty -a username:yourpassword -v /srv/apks:apks:rwmd.,username -e2d
   ```

2. KEEP THE FOLDER PRIVATE. It holds copies of paid apps, and a copied link works for anyone who can read that folder.
3. Open the folder's address in a private browser window. It should list nothing until you log in.

This is what the permissions are for:

| Permission | Used for |
|---|---|
| `r` | Listing folders and checking file sizes |
| `w` | Uploading staged files, moving files into `older/` and into place |
| `m` | Moving files out of the main folder and out of staging |
| `d` | Pruning old versions, cleanup after Test connection |
| `.` | Seeing hidden staging files, to check their size and to clean up after interrupted uploads |

Rotation needs `r`, `w` and `m`, plus `d` unless versions kept is set to "all". If one is missing the app pauses and a notification names the letter. Fix it on the server, then tap **Retry** on the notification or **Re-test and resume** on the app.

`-e2d` turns on the file index. With it, Offramp confirms each upload by asking copyparty to find the file by its chunk hashes. Without it, Offramp falls back to comparing the size and the modified time.

## Install

1. Download `apkofframp-X.Y.Z.apk` from the [Releases page](https://github.com/MZGSZM/APKOfframp/releases).
2. Check the download: `sha256sum apkofframp-X.Y.Z.apk`. It has to print the same SHA-256 that GitHub shows next to the file.
3. Check the signing certificate: `apksigner verify --print-certs apkofframp-X.Y.Z.apk`. The `SHA-256 digest` line must match this one. `apksigner` prints it in lowercase without the colons, which is the same thing:

   `Release certificate SHA-256: 61:B6:41:BC:5D:4D:95:E1:18:3F:60:DA:4B:26:DB:81:21:6F:32:FE:BE:A9:EE:36:32:AE:37:BD:69:27:45:C6`

4. Optional: check the build provenance, which proves the APK was built by this repo's release workflow from the tagged commit and not on someone's laptop. Download `apkofframp-X.Y.Z.apk.sigstore.json` from the same release, then:

   ```
   cosign verify-blob-attestation \
     --bundle apkofframp-X.Y.Z.apk.sigstore.json \
     --new-bundle-format \
     --type slsaprovenance1 \
     --certificate-oidc-issuer https://token.actions.githubusercontent.com \
     --certificate-identity https://github.com/MZGSZM/APKOfframp/.github/workflows/release.yml@refs/tags/vX.Y.Z \
     apkofframp-X.Y.Z.apk
   ```

   Put the version in all three places. The one after `refs/tags/` makes sure that an older APK was not renamed to look like this version. You need [cosign](https://github.com/sigstore/cosign) 3.0.6 or newer, or 2.6.3 or newer if you are on 2.x, since [older ones do not check everything](https://advisories.gitlab.com/golang/github.com/sigstore/cosign/v3/CVE-2026-39395/). The binary from its releases page is the safe bet, since distro packages can lag behind. `Verified OK` means the signature checks out; anything else, do not install it.

   With the GitHub CLI, the same check is:

   ```
   gh attestation verify apkofframp-X.Y.Z.apk --repo MZGSZM/APKOfframp \
     --signer-workflow MZGSZM/APKOfframp/.github/workflows/release.yml \
     --source-ref refs/tags/vX.Y.Z
   ```

   Every attestation is also listed on the repository's Attestations page.

5. On the phone, allow your browser or file manager to install unknown apps, since that is how sideloading works.
6. Open the APK and install it.

Now APK Offramp is on your phone, and it does nothing until you set it up.

To keep Offramp itself updated, add `https://github.com/MZGSZM/APKOfframp` to ObtainX as a GitHub source. ObtainX picks up each new release from there.

## Set it up

1. Open Offramp, go to Settings, and tap **Add the default destination**.
2. Enter the base URL including the folder, such as `https://files.example.com/apks/`. Each app goes in a folder named after its package inside that.
3. Enter the password. copyparty wants the account password alone in the `PW` header, or `user:password` if your server runs with `--usernames`.
4. Set **Maximum request size** to whatever your reverse proxy allows. I use CrowdSec in front of mine, so in my case this is the proxy's body limit. It depends on your setup; 32 MiB is the default.
5. Tap **Test connection**. It writes, moves, lists and deletes a marker file and tells you which of `r w m d .` work, and whether hash verification works. If your server has a local address, such as `192.168.x.x`, Android 17 asks whether Offramp may reach local devices. Allow it, or uploads at home cannot connect.
6. Tap **Test request size** to push one request of the maximum size through your proxy.
7. Under Notifications and battery, exempt Offramp from battery optimization, since Android otherwise delays sweeps for apps you rarely open.
8. Go back to Apps, tap **+**, and pick an app from the installed list or type its package ID. On Android 13 and later, allow notifications when it asks after the first app. Uploads work without them, but you will not hear about failures.

Now Offramp checks your apps on its own, uploads each new version, and shows the links on each app's detail screen.

## Point ObtainX at an app

1. In ObtainX, add an app with the HTML source.
2. Use the app folder URL, such as `https://files.example.com/apks/com.example.app/`. The folder page lists only the current file, because `older/` shows up as a folder link.
3. Since the folder is private, add a request header with your copyparty password: `PW: yourpassword`, or `PW: user:password` if your server runs with `--usernames`. A separate read-only account for the target device is a good idea.
4. Split apps are `.apks` files. Current ObtainX versions find them without any setting. If yours does not, set the link filter to match `.apks`.

Now ObtainX sees each new version once Offramp has uploaded it.

## Settings

| Setting | Default |
|---|---|
| Sweep interval | 30 minutes (15 is the minimum Android allows) |
| Settle delay | 30 seconds |
| Wi-Fi only | On |
| Charging only | Off |
| Default versions kept | 3 |
| Instant mode | Off |
| Show system apps in the picker | Off |
| Theme | Follow system |
| Dynamic color | On (Android 12 and later) |

Instant mode keeps a permanent notification and reacts within seconds. It starts when you open the app, flip the switch, or update Offramp, never at boot, so after a reboot the sweep covers things until you open Offramp again.

**Upload now** follows Wi-Fi only and Charging only as well, and tells you when it has to wait. Changing either setting applies to uploads that are already waiting.

Each app can override the destination, the folder (relative to the destination URL), and how many older versions are kept.

## More than one destination

With two or more destinations, the Add app dialog asks which one the app uploads to, so the first upload already goes to the right server. Default means whichever destination is marked default.

Changing an app's destination or folder later sends the installed version to the new place straight away, since the new folder would otherwise sit empty until the app's next update. Anything still queued or running for the old place is cancelled. Files already on the old server stay where they are, and the detail screen shows which destination each kept version is on. An app that was only given a baseline and never uploaded just switches; its next update goes to the new place.

The default destination's own Default switch is locked on. To move the default, turn it on for another destination. That alone sends nothing: apps set to Default go to the new one with their next update, or when you tap **Upload now**.

## Move to another phone

This also works as a backup of your settings.

1. On the old phone, open Settings and tap **Export settings**.
2. To take the passwords along, turn on **Include passwords**. ANYONE WITH THAT FILE CAN READ, CHANGE AND DELETE EVERYTHING IN YOUR APK FOLDERS, since the passwords in it are not encrypted. Without them, you enter each one again in step 6.
3. Tap **Export** and pick where to save the file. With passwords, Offramp asks for your screen lock first.
4. On the old phone, turn off the switch of each app or uninstall Offramp, since two phones would otherwise upload to the same folders.
5. On the new phone, install Offramp, open Settings, tap **Import settings**, and pick the file.
6. Check that the addresses are yours, since your apps get uploaded there. Enter any password it asks for and tap **Import**.
7. Under Notifications and battery, allow both, since Android keeps those per phone.
8. If the file has passwords in it, delete it.

Now the new phone checks the same apps and uploads to the same places. It only uploads what is newer than the last upload in the file.

* The file is plain JSON. It has the app settings, the destinations, and each app with its destination, folder, versions kept and last uploaded version. Upload history, links to old versions and test results stay out.
* On a phone that already has some of it, the file wins. Destinations and apps that are only on the phone stay as they are.
* A destination that already has a password on the phone only keeps it when the address is the same.
* You can leave a password out and add it later in Settings. Until then nothing is sent to that destination.

## When an upload fails

* **Network trouble:** Offramp keeps trying for a day, a little less often each time, and picks up where it stopped. Android gives background jobs about ten minutes at a time, so a big app goes up in several rounds.
* **Anything else**, such as no free space or a request your proxy refuses: you get one notification, and it is tried again after 6 hours. **Retry** does it right away.
* **The server refuses the login:** uploads to that destination stop, so a wrong password is not sent over and over. The apps that are waiting say why. It is tried again every hour, in case it was a ban that passes.
* **Cancel** on the progress notification leaves that version alone until you tap **Retry** or a newer one arrives.

## Good to know

* **Upload now on a version already there.** If the server already has identical bytes at the stable path, nothing is uploaded or rotated, and history records it as Skipped. Without `-e2d`, the same size and modified time count as identical.
* **A file Offramp has no record of.** On a new phone, also after an import, or after clearing the app's data, the current file on the server is archived as `<package>_unknown_0`, and counts as the newest of the old versions when pruning.
* **Repeated parts.** copyparty (1.20.29) damages a file when two of its chunks are identical and each is sent in pieces, and its own hash check does not notice. Offramp refuses that combination and tells you which Maximum request size avoids it. At the default of 32 MiB it only concerns files over 8 GiB.
* **Split mismatch.** Splits copied from your phone fit your phone's CPU, screen density and language. On a very different target device an install can fail or miss resources.
* **Extraction.** Offramp reads `sourceDir` and `splitSourceDirs` with plain file reads. If an app's files cannot be read that way, it is marked failed with a clear message and not retried.

## Build it yourself

You need JDK 17 or newer (CI uses 21) and the Android SDK with the 37.1 platform. Android Studio brings both. The build uses the Gradle wrapper, so nothing else.

1. `git clone https://github.com/MZGSZM/APKOfframp.git`
2. `cd APKOfframp`
3. `./gradlew :app:assembleDebug`, since the debug build signs with your local debug key and installs beside a release build (it gets a `.debug` suffix).
4. Install the APK from `app/build/outputs/apk/debug/`.

The tests are in [maintenance.md](maintenance.md).

## Making a release

The version is `offrampVersion` in `gradle.properties`, without any `-rc`. `1.2.0` is right for `v1.2.0-rc1` and for `v1.2.0`.

1. On `main`, check that `offrampVersion` is the version you are releasing.
2. Check that the newest entry in `CHANGELOG.md` is for the exact tag you are about to make, headed like `## 2027.10.01 - v1.2.0 - Short description`, since the release's title and notes are made from it. A test release has its own entry, like `v1.2.0-rc1`. The full release gets a new one on top of it, and its notes include every entry below it down to the last full release. If nothing changed since the test release, it only says `* No changes since v1.2.0-rc1.`
3. Go to Releases, draft a new release, and create a new tag there on `main`, like `v1.2.0`. Leave the title and the notes empty, since the workflow writes both.
4. For a test release, use a tag like `v1.2.0-rc1` and tick **Set as a pre-release**. The next one of the same version is `v1.2.0-rc2`.
5. Publish it. There is no APK on it until the workflow has run.
6. Go to Actions, click **Release**, click **Run workflow**, pick that tag under **Use workflow from**, and run it.
7. Approve the `release` environment when it asks, which is after the tests, about ten minutes in. If it does not ask, the environment is not set up yet. See below.

Now the release has the signed APK, its attestation (`.sigstore.json`), a title and its notes.

The workflow stops before it builds anything, and says how to fix it, if you ran it on a branch, if the tag has no published release, if the pre-release box does not match the tag, or if `gradle.properties` or `CHANGELOG.md` is not at that version. If a test or the build fails, nothing gets attached. You can run it again on the same tag, which replaces the files, the title and the notes.

`v1.2.0-rc1` has the version code 100200001 and `v1.2.0` has 100200099, so a full release always installs over its test releases. That leaves room for 98 test releases per version.

### One-time signing setup

1. Make the release keystore: `keytool -genkeypair -v -keystore offramp-release.jks -keyalg RSA -keysize 4096 -validity 10000 -alias offramp`
2. Back it up offline, along with both passwords, somewhere that is not GitHub.

   IF YOU LOSE THIS KEYSTORE, NOBODY CAN UPDATE OFFRAMP IN PLACE EVER AGAIN. Android refuses an update signed with a different key, so every install would have to be removed and reinstalled.

3. Get its certificate digest: `keytool -list -v -keystore offramp-release.jks -alias offramp` and copy the `SHA256:` line.
4. Encode it: `base64 < offramp-release.jks | tr -d '\n' > keystore.b64`
5. In the repository settings, go to Environments and open `release`, or make it. Tick **Required reviewers** and add yourself. Under **Deployment branches and tags**, pick **Selected branches and tags** and add the tag rule `v*`.
6. Add these secrets to that environment: `OFFRAMP_KEYSTORE_BASE64` (contents of `keystore.b64`), `OFFRAMP_KEYSTORE_PASSWORD`, `OFFRAMP_KEY_ALIAS` (`offramp` here), `OFFRAMP_KEY_PASSWORD`.

   DO NOT ADD THEM AS REPOSITORY SECRETS. Any workflow on any branch could read those, without asking you. If you have them there from before, delete them once they are in the environment.

7. Add a repository variable `OFFRAMP_CERT_SHA256` with the digest from step 3. Colons and case do not matter. This one is not a secret.
8. Delete `keystore.b64`.
9. Make a release, using the steps above.

Now a release can only be signed after you approve it. The build deletes the key from the runner when it is done, and the workflow does not attach an APK whose certificate does not match `OFFRAMP_CERT_SHA256`.

## More

* [CHANGELOG.md](CHANGELOG.md): what changed in each update
* [maintenance.md](maintenance.md): what to check every couple of months, how to test, and where things are in the code

## License

MIT. The full text is in [LICENSE](LICENSE).
