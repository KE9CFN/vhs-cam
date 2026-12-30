# Play Console notes

Package `com.ke9cfn.vhscam` (source namespace stays `cat.alysis.vhscam`).
- **Play app id:** 4975529324691947169
- **Developer:** 5143515538747175957 (`/console/u/2`)
- **Pricing:** Free (Phil, 2026-12-30)
- **Internal testing:** track id 4701313662893725836, tester list "KE9CFN test"
- **Opt-in link:** https://play.google.com/apps/internaltest/4701313662893725836

## Build and sign

```bash
export JAVA_HOME="/c/Program Files/Android/Android Studio1/jbr"
./gradlew testDebugUnitTest bundleRelease   # app/build/outputs/bundle/release/app-release.aab (~3 MB)
```

- **Upload key:** `%USERPROFILE%\vhscam-signing\vhscam-upload.jks`, password in `keystore.properties` beside it. Back up that folder.
- Bump `versionCode` in `app/build.gradle.kts` for every upload; the on-screen label in `MainActivity.kt` is a hardcoded string, change it too.

## Releases

| Date | Version | Track | Notes |
|---|---|---|---|
| 2026-12-30 | 5 (0.1.4) | Internal | First test build. Sidecar `.vhs.json` moved to Documents/VHSCam so recordings no longer fail on stop. Warnings only: no deobfuscation file, no native debug symbols. |
