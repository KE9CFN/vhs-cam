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
- Bump `versionCode` in `app/build.gradle.kts` for every upload; the version shown at the foot of the look panel is read from the installed package.

## Releases

| Date | Version | Track | Notes |
|---|---|---|---|
| 2026-12-30 | 5 (0.1.4) | Internal | First test build. Sidecar `.vhs.json` moved to Documents/VHSCam so recordings no longer fail on stop. Warnings only: no deobfuscation file, no native debug symbols. |
| 2026-12-30 | 6 (0.2.0) | Internal | Picture upright and unstretched in portrait and landscape, ROTATE button, frame shape choice, look panel with presets, effect sliders and on-screen display options. |
| 2026-12-30 | 7 (0.3.0) | Internal | Film, TV and early-digital looks, CLEAN no-effect mode, head-switch band at the bottom, app name removed from the camera view. |
| 2026-12-31 | 8 (0.3.1) | Not uploaded yet | Fix for the crash on REC: the encoder now shares the screen's graphics config, and a recording that fails ends with a message. |
