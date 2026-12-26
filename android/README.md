# Orcha Android

Native Android companion for a local Orcha stack.

This first slice is intentionally read-only and uses only endpoints that exist in
the running Orcha `/openapi.json`:

- `GET /api/containers`
- `GET /api/containers/{cid}`
- `GET /api/tasks/{tid}/messages`

QR pairing, auth, and write actions are not faked here. They should land only
after the server exposes those contracts.

## Build

```bash
cd android
# Gradle 8.13 needs JDK 17 or 21. Newer Android Studio ships Java 25, which Gradle 8.13 refuses.
export JAVA_HOME="/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME="$HOME/Library/Android/sdk"
export ANDROID_SDK_ROOT="$HOME/Library/Android/sdk"
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug
```

The debug APK is written to:

```text
android/app/build/intermediates/apk/debug/app-debug.apk
```

## Release (Google Play)

The app targets API 36 (Play requires it for new apps). Release builds are signed
with an **upload key** that lives outside this repo. Never commit keys, passwords,
or the Play service-account JSON.

### Local release settings

Gradle reads `~/Embodent-Android-Keys/release.properties` (override with
`-Pembodent.releaseProperties=/path/to/release.properties`; a relative path is read
from the `android/` folder. `scripts/play-upload.sh` takes the override from
`EMBODENT_RELEASE_PROPERTIES`, relative to the folder you run it from):

```properties
storeFile=/Users/<you>/Embodent-Android-Keys/embodent-upload.jks
storePassword=<password>
keyAlias=embodent-upload
keyPassword=<password>
playServiceAccountJson=/Users/<you>/Embodent-Android-Keys/play-service-account.json
```

Paths may be absolute or relative to the folder that holds `release.properties`.
Without this file, debug builds and tests work as before; only `bundleRelease`
stops, with a message that names the missing file or keys.

To make a new upload key (only once per app; keep the folder `chmod 700`):

```bash
keytool -genkeypair -keystore ~/Embodent-Android-Keys/embodent-upload.jks \
  -storetype PKCS12 -alias embodent-upload -keyalg RSA -keysize 4096 -validity 10000
```

### Build a signed bundle

```bash
cd android
./gradlew :app:bundleRelease
```

The signed bundle is written to:

```text
android/app/build/outputs/bundle/release/app-release.aab
```

Check the signature with `jarsigner -verify -verbose -certs app-release.aab`.

### Upload to the internal testing track

```bash
android/scripts/play-upload.sh
```

This builds the signed bundle and uploads it with
[Gradle Play Publisher](https://github.com/Triple-T/gradle-play-publisher) to the
`internal` track. The version code is set automatically to one above the highest
version code already on Play. Extra flags go to the publish task, for example
`--release-status draft` while the Play app is still a draft.

Before the first scripted upload, the Play Console owner must:

1. Create the app in Play Console (package `io.openorcha.mobile`).
2. Upload the first `.aab` by hand. The Play API cannot create a new app.
3. Create a Google Cloud service account, enable the Google Play Android
   Developer API, and give the account release access in Play Console. To
   upload the store listing too (see below), also give it the **Manage store
   presence** permission for this app.
4. Save its JSON key as the `playServiceAccountJson` path above.

### Store listing

The Play store page text and images are in `app/src/main/play/listings/en-US/`,
in the [Gradle Play Publisher listing layout](https://github.com/Triple-T/gradle-play-publisher#publishing-listings):

- `title.txt`, `short-description.txt` (80 characters or fewer) and
  `full-description.txt` (4000 characters or fewer)
- `graphics/icon/` - 512x512 PNG, rendered from the launcher icon vectors
- `graphics/feature-graphic/` - 1024x500 PNG without transparency
- `graphics/phone-screenshots/` - 1080x1920 PNG screenshots of the release build,
  taken against a demo server with invented data only

These files do not go into the app. `scripts/play-upload.sh` uploads only the
bundle, so it does not change the store page. To upload the listing, run this
from the `android/` folder. It uses the same Play credentials as the bundle
upload, and the service account also needs the **Manage store presence**
permission for this app (release access alone cannot edit the store page):

```bash
./gradlew :app:publishReleaseListing
```

You can also enter the same text and images by hand in Play Console
(Grow > Store presence > Main store listing).

The QR-code scanner uses Google ML Kit, which sends Google diagnostic and usage
data (see the [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure)).
Summaries made on the phone use Gemini Nano through the ML Kit Prompt API. The texts and the summaries stay
on the phone; Google gets the same kind of usage data. The
[ML Kit GenAI terms](https://developers.google.com/ml-kit/genai-terms) also bar apps for people under 18 and
ask you to tell people about this data: the app says so one time on Home, before a model is loaded, and always in Settings.
Keep the store description, the privacy policy and the Play Console **Data
safety** form consistent with that disclosure.

### Back up the upload key

Back up `~/Embodent-Android-Keys/` (the keystore and `release.properties`) to a
safe place such as a password manager. The app uses **Play App Signing**: Google
keeps the app signing key, and this keystore is only the upload key. If the
upload key is lost, the Play Console owner can ask Google to reset it, but
uploads stop until the reset is done.
