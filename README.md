# VHS Cam

VHS Cam is an open-source Android camcorder that renders a deliberately imperfect analog-video look in real time. It is built for the Galaxy Z Fold family but uses ordinary Android/CameraX APIs and runs on Android 10 or newer.

## v0.1 features

- CameraX camera frames rendered through an OpenGL ES 3.0 shader at a 1920×1080 target.
- 4:3 picture area with black bars, horizontal luma blur, chroma bleed, color-under noise, head-switching distortion, intermittent tracking tears, grain, and vignette.
- H.264 recording from the exact same GL render surface, including the burned-in orange date/time, blinking `REC ●`, and `PLAY ▶` overlay.
- Clean mono AAC microphone track in the original MP4. Audio degradation is never destructive at capture time.
- A `.vhs.json` sidecar for each original in `Documents/VHSCam` (Android 11+ does not allow it beside the video), followed by an editable export dialog that makes a second MP4 with 6 kHz low-pass, subtle pitch wobble, and hiss.
- Photo shutter that reads the same rendered GL frame and saves a burned-in JPEG to `Pictures/VHSCam`.
- Resizable, full-sensor activity that keeps the camera and GL renderer alive across cover/inner screen, fold, and orientation configuration changes.

No storage permission is required on Android 10+: video, JSON, and JPEG files are written through MediaStore and appear in Gallery-compatible apps.

## Install the signed APK

1. Download or copy `vhs-cam-0.1.0-signed.apk` to the phone.
2. In **Settings → Security and privacy → More security settings → Install unknown apps**, allow the app used to open the APK (for example My Files).
3. Open the APK, choose **Install**, then grant camera and microphone access on first launch.
4. Updates must be signed with the same VHS Cam upload key. If Android reports a signature conflict, uninstall an unrelated build with package `cat.alysis.vhscam` first.

The release script writes its stable artifact to:

```text
app/build/outputs/apk/release/vhs-cam-0.1.0-signed.apk
```

## Use

- **ROTATE** turns the picture a quarter turn at a time. The choice is remembered separately for each way of holding the phone.
- **CLEAN** turns the look off: the plain camera picture fills the whole 1920x1080 (or 1080x1920) frame with no effect and no text. It can be switched during a recording and always starts off when the app opens.
- **FX** opens the look panel: frame shape (auto, wide 4:3, tall 3:4), preset looks in four groups (tape, film, TV and video, early digital), a slider for every picture effect, picture tone (colour, B&W, nightshot, sepia, cold, early red-blind B&W, amber and night-blue tints, two-colour film, pocket green) and the on-screen display (one switch for all text, corner label, date stamp and style, throwback year, tape counter, battery icon, viewfinder marks, title text, text colour). Everything is saved and is burned into photos and recordings.
- **PHOTO** captures the currently visible processed frame.
- **● REC** starts an MP4 with processed video and clean audio; **■ STOP** finalizes it.
- After finalization, adjust audio values and choose **EXPORT** for a processed-audio copy, or **Keep clean** to retain only the original. The JSON sidecar remains editable and documents the defaults used by the dialog.

The app intentionally records at 1080p: 1920x1080 with the wide frame, 1080x1920 with the tall frame. The camera picture is cropped to fill the frame, never stretched. Actual frame rate and codec profile depend on the device camera and hardware encoder; the Galaxy Z Fold target is 30 fps or better.

## Effect parameters

All real-time picture controls live in the single `VhsParameters` Kotlin data class; `LookControl` lists the slider ranges and `LookPreset` the presets. The first nine are the original look. The rest default to off: `glitchRate`, `saturation`, `warmth`, `fade`, `scanlines`, `trackingBar`, `dropouts`, `wobble`, `ghost`, `crtCurve` and `tone`. Film and digital looks add `contrast`, `frameRate` (looks slower than the camera show and record only the frames that are due, so a 16-frame look saves a 16-frame file), `flicker`, `scratches`, `dust`, `weave`, `gate`, `leak`, `pixelate` and `posterize`. The head-switch band is drawn at the bottom of the picture, where a real VHS deck puts it. Film and most digital presets hide the on-screen text; a tape preset brings it back unless it was turned off by hand.

| Parameter | Default | Meaning |
|---|---:|---|
| `lumaBlurPixels` | 1.6 px | Horizontal bandwidth loss in brightness |
| `chromaBleedPixels` | 5.5 px | Wider horizontal smear of I/Q color |
| `colorNoise` | 0.035 | Line-correlated color-under noise |
| `headSwitchHeight` | 0.075 | Fraction of the lower picture used by head switching |
| `headSwitchStrength` | 0.028 | Horizontal displacement in the bottom band |
| `verticalJitter` | 0.0025 | Occasional vertical tracking movement |
| `lineTearStrength` | 0.018 | Horizontal displacement of an intermittent line band |
| `grain` | 0.055 | Per-pixel luma noise |
| `vignette` | 0.28 | Edge darkening |

Audio export parameters live in `VhsAudioParameters` and are persisted in the sidecar.

| Parameter | Default | Meaning |
|---|---:|---|
| `lowPassHz` | 6000 Hz | Four-pole low-pass cutoff |
| `wobbleDepth` | 0.0015 | Fractional resampling depth |
| `wobbleRateHz` | 0.7 Hz | Pitch-wobble modulation rate |
| `hissLevel` | 0.004 | Added full-scale white-noise level |

## Build

Requirements: JDK 21 and Android SDK 36 with build-tools 36.0.0.

```bash
./gradlew testDebugUnitTest --tests cat.alysis.vhscam.AudioDspTest
./gradlew assembleRelease
```

A local signed build uses a private keystore that is deliberately outside the repository:

```bash
scripts/build-signed-release.sh
```

Override `VHSCAM_ANDROID_SDK`, `VHSCAM_KEYSTORE`, or `VHSCAM_KEYSTORE_PASS_FILE` when needed. Never commit signing material.

## Architecture

CameraX supplies a `SurfaceTexture` backed by an external OES texture. `VhsRenderer` draws it with one GLES 3 fragment pass both to the `GLSurfaceView` and to the H.264 encoder input surface. Overlay pixels are rasterized into a monospace bitmap texture and composited in that pass, so preview, video, and photo use the same result. `RecordingEngine` muxes that H.264 stream with unmodified AAC captured from `AudioRecord`. `AudioExportEngine` later copies H.264 without recompression while decoding, processing, and re-encoding only AAC.

## Licence

MIT. See [LICENSE](LICENSE) and [THIRD_PARTY.md](THIRD_PARTY.md).
