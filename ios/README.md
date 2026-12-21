# Embodent for iPhone

SwiftUI app plus a home screen widget. The Xcode project is generated:

```bash
cd ios
echo "{}" > project.local.yml   # once; your own signing settings can go here (gitignored)
xcodegen generate
```

## Release (App Store)

### Version and build number

Both are in one place, `project.yml`: `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION`
(the build number). The app and the widget read the same values. Raise the build number for
every build that goes to Apple, then run `xcodegen generate` and commit.

### What the Mac needs

- An "Apple Distribution" certificate of the team, with its private key, in the login keychain.
- Two App Store profiles installed in Xcode, one for each target:

| Target | App id | Profile name |
| --- | --- | --- |
| App | `io.openorcha.mobile` | `Embodent App Store` |
| Widget | `io.openorcha.mobile.widgets` | `Embodent Widgets App Store` |

Both app ids need the app group `group.io.openorcha.mobile.fx6lq4m698`. Other names can be given with
`EMBODENT_SIGN_IDENTITY`, `EMBODENT_APP_PROFILE` and `EMBODENT_WIDGET_PROFILE`.

### Build

```bash
ios/scripts/appstore-build.sh <commit> <empty-output-folder>
```

The script builds a clean copy of the commit, signs it, exports `Embodent.ipa` and checks it
with `check_appstore_build.py`: certificate, rights, profiles, ids, versions, encryption
answer and privacy manifests. `build-info.txt` has the commit, the version and the SHA-256.

It does not change the Apple account and does not upload. Do not add
`-allowProvisioningUpdates`: with that flag Xcode can create certificates and app ids.

Without a certificate, `--unsigned` builds the release archive and checks only its content.

### Privacy manifest

`Orcha/PrivacyInfo.xcprivacy` and `Widgets/PrivacyInfo.xcprivacy` list the Apple APIs that
need a reason. Today that is only `UserDefaults`: the app's own settings (`CA92.1`) and the
app group that the app shares with the widget (`1C8F.1`). When you start to use another API on
[Apple's list](https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api),
add its reason there and in `REASONS` in `check_appstore_build.py`.
