# AKAcam — cloud development preview (0.1.0)

An original professional Android camera app by Abu Kaiser. This repository is the first development milestone, not a complete release or a verified APK.

## Build

- Kotlin and Jetpack Compose, CameraX 1.4.1.
- Android 10 (API 29) minimum; compile/target API 35.
- JDK 17, Gradle 8.9, Android SDK platform 35.
- Run `gradle :app:assembleDebug :app:lintDebug :app:testDebugUnitTest`.
- APK output: `app/build/outputs/apk/debug/app-debug.apk`.
- No Gradle wrapper is bundled: GitHub Actions installs the pinned Gradle distribution.
- CI builds every main push, PR and manual run. Successful pushes to main create a numbered debug-signed prerelease APK automatically. Version tags (e.g. v0.1.0) also create prereleases after the build passes.
- Production distribution requires a stable private signing key, stored securely outside the source repository. Debug APKs are development previews and are not suitable for Play Store publishing or reliable in-place upgrades across different CI signing keys.

## Milestone 1 — source implementation (not yet compiled or device-tested)

- Live camera preview, JPEG photo capture and MP4 video to shared device storage.
- Front/rear switching, flash modes, torch, pinch/slider zoom, tap autofocus and exposure compensation, as supported by the device.
- Photo countdown and grid; gallery of captures with image and video playback.
- Optional microphone permission; no audio when permission is unavailable.
- Original charcoal and lime interface, temporary vector launcher icon.
- Media stays on the device. No account, backend, tracking or automatic upload.

## Full requested scope

| User requirement | Current milestone |
| --- | --- |
| Photo capture, video recording, front/rear camera, flash/torch, zoom | Source implemented; needs build and phone testing |
| Timer and grid | Source implemented; needs phone testing |
| Built-in gallery | Basic capture history and playback source implemented |
| Manual ISO and exposure | Exposure compensation only; manual sensor ISO/shutter pending |
| Manual focus | Tap autofocus only; manual distance pending |
| Photo filters | Pending |
| Beauty mode | Pending |
| Portrait mode | Pending; check supported camera extensions |
| Night mode | Pending; check supported camera extensions |
| Photo and video editing | Pending |
| Watermark | Pending |
| GPS tagging | Pending; explicit opt-in and runtime location permission |
| RAW capture | Pending; only devices supporting RAW/DNG |

## Development phases

1. Build and test the basic camera preview on an actual Android phone; correct CI/device issues.
2. Build PRO mode using Camera2 capabilities with manual ISO, shutter and focus, RAW/DNG support where reported.
3. Add night/portrait via vendor extensions where supported; implement filters and adjustable beauty controls.
4. Add photo editing, video trim/export, optional watermark and opt-in GPS metadata.
5. Test permission denial, recording interruption, storage, orientation, lens availability, device variability, gallery and exports; sign a versioned release.

## GitHub setup

Intended repository: https://github.com/abukaiser/AKAcam

Connect authorized repository access first. Inspect existing files/default branch before merging or pushing this project. The workflow requires permission to create releases for tags. No passwords or signing keys should be included in Git.

## Known limitations

This preview was written in a cloud environment without Gradle/Android SDK; it has not been compiled, linted, installed or hardware-tested. Camera capabilities and device-specific APIs require verification. The project uses a portrait UI and stores only the media URIs created by this app for its in-app gallery.
