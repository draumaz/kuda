# Android release packaging

Release builds use R8 and resource shrinking. Gradle takes the version from
`versionName` and writes `android/app/build/outputs/apk/release/kuda-<version>-release.apk`.
Use that filename for the GitHub asset and append `.sha256` for its checksum.

## Choosing a build

Publish the default **compressed universal** APK on GitHub. It supports all four
architectures. Use **compressed ARM64** for local Pixel 9 and Surface Duo installs.
For a device-specific build, check
`adb shell getprop ro.product.cpu.abilist` first. An ARM64-only APK cannot
run on a 32-bit ARM device or an x86 device without ARM64 translation.

Run one command from `android/`. Each build replaces the previous APK at the same path.

| Packaging | Command | APK size | Reduction |
| --- | --- | ---: | ---: |
| Universal, uncompressed | `./gradlew :app:assembleRelease -Pkuda.compressApk=false` | 54.66 MiB | — |
| Compressed universal (default) | `./gradlew :app:assembleRelease` | 22.54 MiB | 58.8% |
| ARM64, uncompressed | `./gradlew :app:assembleRelease -Pkuda.abi=arm64-v8a -Pkuda.compressApk=false` | 19.35 MiB | 64.6% |
| Compressed ARM64 | `./gradlew :app:assembleRelease -Pkuda.abi=arm64-v8a` | 9.39 MiB | 82.8% |

Measured with Kuda 1.0.0 and Android Gradle Plugin 9.5.2. These are APK file
sizes. The four copies of MapLibre’s native library account for 47.71 MiB
of the original 54.66 MiB. The app’s DEX accounts for 4.05 MiB and the
packaged Google Sans Flex font for 2.24 MiB.

Compression covers native libraries and DEX. Android extracts native
libraries at install time for compressed APKs. In the ARM64 emulator test,
the 9.39 MiB APK required about 12.5 MiB of extracted libraries in addition
to the APK. For lower installed storage on an ARM64 phone, prefer the
19.35 MiB ARM64 build, which loads native libraries directly from the APK.
Actual storage also depends on Android’s compiled code and app data.

See Android’s guidance on [architecture-specific APKs](https://developer.android.com/build/configure-apk-splits)
and [native library packaging](https://developer.android.com/guide/practices/page-sizes).

## Before publishing

- Increment `versionCode` and set `versionName` in `app/build.gradle.kts`.
- Configure the original release key through ignored `android/keystore.properties` or the
  `KUDA_STORE_FILE`, `KUDA_STORE_PASSWORD`, `KUDA_KEY_ALIAS`, and `KUDA_KEY_PASSWORD`
  environment variables. Without these, the project signs local builds with a debug key.
- Check the package, version and ABIs with `aapt dump badging`. Verify the APK with
  `apksigner verify --verbose --print-certs`. The v1.0.0 signing certificate SHA-256 is
  `3832d7ed3219fd3059874ad1ca465a693d2e8394fe9bd82762c4e67d4a3f2f5b`.
- Test an update over the previous public release and check that the map renders.
  Generate the checksum from the final signed APK in its output directory.
