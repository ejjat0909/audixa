# Audixa

Audixa turns videos into MP3 — and pulls out just the voice dialogue with on-device AI.

- **Voice only (default):** separates speech from music and background sound with the MDX-Net `Voc_FT` model running fully offline on the phone, then saves an MP3 of the voice.
- **Full audio:** converts the whole soundtrack to MP3.
- Batch: pick several videos at once, or share videos into the app.
- Quality: 128 / 192 / 256 / 320 kbps.
- Runs in a foreground service, so conversion continues in the background and with the screen off (progress notification with a Stop button).
- Output goes to `Music/Audixa` on the phone; each finished file has Play and Share buttons.
- No internet permission is requested; nothing leaves the device.

## Design

![Audixa icon](design/icon-1024.png)

The mark is a geometric **A** whose crossbar is three audio bars, drawn in electric violet → blue → cyan on midnight navy. Source: `design/icon.svg`.

## Requirements

- JDK 17+ (JDK 21 used for release builds)
- Android SDK with platform 35 and build-tools 35/37
- Android NDK 29.0.14206865 (for the bundled LAME encoder)
- A `local.properties` with `sdk.dir=/path/to/android-sdk`

## Build

```sh
# 1. Fetch the voice model (~64 MB, not stored in git)
./tool/fetch-model.sh

# 2. Release APK (unsigned unless keystore/signing.properties exists)
./gradlew assembleRelease
```

Signing is read from `keystore/signing.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) — keep that file and the `.jks` out of git. Without it the release APK is unsigned; debug builds work with `./gradlew assembleDebug`.

## How it works

| Part | Where | Notes |
|---|---|---|
| Decode | `Converter.java` | `MediaExtractor` + `MediaCodec`: any video/audio the phone can decode, resampled to 44.1 kHz stereo. |
| Voice separation | `VoiceSeparator.java`, `Fft.java` | STFT (n_fft 7680, hop 1024) → MDX-Net ONNX model via ONNX Runtime Android → inverse STFT. Chunked with 50 % overlap, ~26 s per 9 s of audio on a fast desktop CPU. |
| MP3 encode | `jni/` + `Mp3Encoder.java` | LAME 3.100 compiled with ndk-build (`libaudioflowlame.so`); no FFmpeg dependency. |
| Background work | `ConvertService.java` | Foreground service (`mediaProcessing` type) with wake lock and progress notification. |
| UI | `MainActivity.java` | Stock Android views, no AndroidX; soft pastel theme. |

The model input is the complex STFT laid out as `[1, 4, 3072, 256]` (channel × re/im), output the same shape, scaled by 1.021 as in the UVR MDX pipeline.

## Project layout

```
app/src/main/java/com/ijat/audioflow/   Java sources (package kept from 1.0 for in-place updates)
app/src/main/jni/                       LAME + JNI wrapper
app/src/main/res/                       Layouts, drawables, launcher icons
app/src/main/assets/                    voc_ft.onnx goes here (fetch-model.sh)
design/                                 Icon source and 1024 px PNG
tool/fetch-model.sh                     Downloads the model
```

## Model and licences

- Voice model: UVR **MDX-Net Voc_FT** (`UVR-MDX-NET-Voc_FT.onnx`) from the Ultimate Vocal Remover model repository. Check its licence before redistributing.
- MP3 encoder: **LAME 3.100**, LGPL-2.1. Source is in `app/src/main/jni/lame/` to satisfy the LGPL.
- ONNX Runtime: MIT.

## Status

- Built and signed with `versionCode 4`, `versionName 1.3`, package `com.ijat.audioflow`, minSdk 29 (Android 10), ABIs arm64-v8a and x86_64.
- The separation code was checked on a desktop JVM against a reference run (outputs match). The full app flow — MediaCodec decode, service, and the on-device UI — has not yet been run on a physical phone.
