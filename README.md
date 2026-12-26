# TV Remote

A remote for a Fire TV Cube, a TV and a soundbar, for Android and Windows. It opens on the remote. The Chat button leads to
a box that takes typed or dictated commands, and the Remote button brings the controls back.

- `core`: the device protocols, the fixed list of actions and the phrase parser. Plain Kotlin, no Android.
- `app`: the phone app. Its screens and view model are in `src/shared`, and the Android parts are in `src/main`.
- `desktop`: the Windows app. It shows the same screens, and adds the `tv` command for scripts and AI assistants.

How each command travels:

| Command | Route |
| --- | --- |
| Buttons, volume, playback | Amazon's remote service on the Cube (port 8080, paired with a PIN) |
| Opening Stremio and IPVanish, VPN state, sleep | ADB on the Cube (port 5555, approved on the TV) |
| TV power and HDMI input | Infrared from the Broadlink RM4 Pro (UDP port 80) |

These commands stay on the home network. Titles are looked up in JustWatch's and Stremio's public catalogs, and requests in the
person's own words go to Gemini if they added a key.

A title opens in the first streaming service on the Cube that includes it, and in Stremio if none does. JustWatch's address is
unofficial and can change. If it doesn't answer, titles open in Stremio.

## Build

Needs JDK 17 or later, Gradle 8.14 and the Android SDK (platform 36), with `sdk.dir` in `local.properties`.

    gradle :core:test
    gradle :app:assembleRelease

Release builds are signed when `keystore.properties` exists, with `storeFile`, `storePassword` and
`keyAlias`. An update installs over an older version only when both were signed with the same key.

### Updates

The phone app looks for a new version on this repository's `updates` branch when it opens, at most once an hour. It downloads
the version and installs it once the app is out of sight. Android asks once whether the app may install apps. The list of
files there is signed with the app's key, and the app ignores a list or a file that doesn't match.

To publish a version, raise `appVersion` in `gradle.properties`, build the release, then run:

    release/publish.py "What changed" --android path/to/TV-Remote-VERSION.apk

### Windows

The installer can be built on Linux with `mingw-w64` and `nsis`. Java for Windows goes in with it, made by running
`jlink` on the `jmods` of a Windows JDK of the same version, with the modules `java.base`, `java.desktop`, `java.logging`,
`java.naming`, `java.management`, `jdk.crypto.ec`, `jdk.unsupported` and `jdk.accessibility`. Use `--compress zip-0`, because the installer compresses it better.

    gradle :desktop:test :desktop:windowsJars
    desktop/windows/package.sh 0.6.3 path/to/runtime path/to/output

Pairing and keys are in `%APPDATA%\TV Remote`, encrypted by Windows for the account that made them.
