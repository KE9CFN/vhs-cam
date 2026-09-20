# Third-party notices

VHS Cam contains an original implementation informed by the following open-source projects. No source tree or binary dependency from these projects is vendored.

## dazz-retro-camera

- Source: <https://github.com/ganjmeng/dazz-retro-camera>
- Licence: MIT
- Material consulted: the Android CameraX/external-OES OpenGL pipeline under `flutter_app/android/app/src/main/kotlin/com/retrocam/app/camera/`, especially `CameraGLRenderer.kt` and `CaptureGLProcessor.kt`.
- Use here: architectural reference for connecting a CameraX surface to a GLES renderer and keeping capture effects consistent with preview.

Copyright © the dazz-retro-camera contributors. Used under the MIT Licence.

## ntsc-rs

- Source: <https://github.com/ntsc-rs/ntsc-rs>
- Licence: MIT OR Apache-2.0
- Material consulted: `crates/ntscrs/src/filter.rs` and the project's analog-video filtering model.
- Use here: conceptual reference for bandwidth-limited luma/chroma, line-correlated noise, and cascaded low-pass filtering. VHS Cam's Kotlin DSP and shader are independent implementations.

Copyright © ntsc-rs contributors. Used under the MIT/Apache-2.0 dual licence.

## libretro glsl-shaders — VHS shader

- Source: <https://github.com/libretro/glsl-shaders/blob/master/vhs/shaders/vhs.glsl>
- Licence: repository shaders are distributed under their individual notices; this file credits hunterk and adapts ompuco's AV-distortion ShaderToy.
- Material consulted: YIQ separation, horizontal chroma smear, and time-varying tracking displacement concepts.
- Use here: ideas were re-expressed as an original GLES 3.0 external-texture fragment shader, with separate parameterization and overlay/crop behavior.

The upstream file header and repository licence terms remain the authoritative notice for that reference.
