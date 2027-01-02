# AKAcam — cloud development preview (0.10.7)

An original professional Android camera app by Abu Kaiser. This repository contains the development previews, not a complete production release.

## Build

- Kotlin and Jetpack Compose, CameraX 1.5.0.
- Android 10 (API 29) minimum; compile/target API 35.
- JDK 17, Gradle 8.9, Android SDK platform 35.
- Run `gradle :app:assembleDebug :app:lintDebug :app:testDebugUnitTest`.
- APK output: `app/build/outputs/apk/debug/app-debug.apk`.
- No Gradle wrapper is bundled: GitHub Actions installs the pinned Gradle distribution.
- CI builds and tests debug APKs on main pushes, PRs and manual runs. Only verified release-signed APKs are published for main and version-tag builds or manual runs of main. No debug APK is published by the release job.
- Owner must configure the permanent signing key once: [Release signing setup](docs/RELEASE_SIGNING.md). The signing job fails closed if secrets are absent or the certificate fingerprint does not match.

## Milestone 1 — camera foundation (v0.1.0 build passed; device testing pending)

- Live camera preview, JPEG photo capture and MP4 video to shared device storage.
- Front/rear switching, flash modes, torch, pinch/slider zoom, tap autofocus and exposure compensation, as supported by the device.
- Photo countdown and grid; gallery of captures with image and video playback.
- Optional microphone permission; no audio when permission is unavailable.
- Original charcoal and lime interface; v0.3.1 replaces the temporary icon with Abu Kaiser's supplied logo.
- Media stays on the device. No account, backend, tracking or automatic upload.

## Milestone 2 — Pro camera (v0.2.0)

- Dedicated camera session with capability-gated manual ISO, shutter speed and focus, grid, zoom and JPEG/RAW selector.
- Exposure controls use Android Camera2 request options. Long exposures are limited to one second where possible for responsive preview.
- RAW capture uses CameraX DNG support and is stored in Pictures/AKAcam. The gallery identifies DNG and can launch an installed RAW-compatible viewer; it does not develop RAW images internally.
- Manual sensor values are requests; actual settings and image quality must be confirmed on a real device. A rejected request disables capture until settings are changed or the session is reopened.
- Debug APK updates may require uninstalling the earlier debug build if the runner signs with a different key. Uninstalling removes app settings/history; shared captures generally remain.

## Milestone 3 — Creative camera (v0.3.0)

- A dedicated MODES screen provides Portrait (Bokeh), Night, Beauty (Face Retouch) and HDR through CameraX OEM extensions. Each mode is enabled only on lenses that expose that extension; unavailable modes are marked N/A. The phone manufacturer's actual algorithms and quality vary.
- Filters mode works independently of extensions: Original, Mono, Warm, Cool, Vivid, Fade, Sepia, Low-light lift and Soft tone; adjustable intensity from 0–100%.
- Android 12+ attempts live color-filter preview on a compatible texture-backed view. Saved JPEG filtering is available on Android 10+. Native extensions do not support the color filters simultaneously.
- Filtered output is a newly encoded JPEG, capped at 4096 pixels on the long edge to manage memory, with original orientation applied at decoding. Original-mode and OEM extension captures do not use the filter export path. Filtered exports do not preserve every original EXIF field.
- Low-light lift and Soft tone are general color transformations, not computational night capture or facial retouching. Actual Night, Portrait and Beauty require OEM support.
- Unit tests check interpolation/clamping of filter presets and export image dimensions.

## Branding (v0.3.1)

The supplied silver folded-A and pastel camera artwork is used as the launcher icon and camera-screen logo. The launcher asset is a 512 × 512 WebP conversion of the provided square image; Android launcher masks may change the visible outline.

## Milestone 4 — Built-in media editor (v0.4.0)

- Open Gallery → select a captured photo/video → Edit; or use Import to pick media through Android's system photo picker. No broad media access permission is required.
- Photo editor: filters with intensity, brightness/contrast/saturation, centered aspect-ratio crop, 90° rotation, mirror, optional custom bottom-right text watermark, reset and live rendered preview.
- Save Copy creates a new JPEG in Pictures/AKAcam (max 3072px on the long edge for memory). Source is never overwritten; original metadata is not preserved in the re-encoded JPEG. RAW/DNG development is not supported by the internal photo editor.
- Video editor: single-clip trim with start and end selection, selected-clip playback, mute audio, 90° rotations at export, cancel and reset. Media3 Transformer creates a new H.264 MP4 (AAC audio if retained) in Movies/AKAcam. Codec/format availability depends on device hardware. Rotation is applied in export, not clip preview. No multi-track timeline, speed effects or transitions in this milestone.
- The original photos/videos remain unchanged; new exports are added to AKAcam's gallery history. Camera is paused while browsing/editing to release resources. Video exports need temporary free storage and should complete with the app open.
- Unit tests cover centered crop and trim boundaries.

## Full requested scope

| User requirement | Current milestone |
| --- | --- |
| Photo capture, video recording, front/rear camera, flash/torch, zoom | Source implemented; needs phone testing |
| Timer and grid | Source implemented; needs phone testing |
| Built-in gallery | Basic capture history and playback source implemented |
| Manual ISO and exposure | Pro mode: manual ISO and exposure time where supported; EV in regular camera |
| Manual focus | Pro mode: manual lens focus distance where supported; tap autofocus in normal mode |
| Photo filters | Creative modes: local JPEG color filters with intensity |
| Beauty mode | OEM Face Retouch where supported |
| Portrait mode | OEM Bokeh where supported |
| Night mode | OEM Night where supported |
| Photo and video editing | Non-destructive JPEG photo editing and single-clip MP4 trim, rotation and mute |
| Watermark | Optional custom text on edited photos; capture watermark and video watermark pending |
| GPS tagging | Pending; explicit opt-in and runtime location permission |
| RAW capture | Pro mode: DNG on RAW-capable lenses; JPEG fallback |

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

The first four previews passed GitHub Actions build and lint checks. The media editor update requires CI and physical-device testing. Camera capabilities and device-specific APIs require verification. The project uses a portrait UI and stores only the media URIs created by this app for its in-app gallery.

## Signing migration (v0.4.1)

The application ID remains `com.abukaiser.akacam` and version code is 6. Signed releases will use the owner's same private key and a pinned certificate fingerprint. A one-time uninstall of previous debug-signed versions may be necessary; back up media first. Signing setup and physical-device upgrade testing are pending.

## Launcher icon sizing (v0.4.2)

The launcher now uses an adaptive icon with a white background and the original silver A/camera artwork sized to occupy more of the launcher tile. In-app branding is unchanged. The package and signing key remain unchanged; version code is 7. Actual launcher masking and icon size vary by device.

## Camera quality and interface (v0.5.0)

- Main camera screen uses an original graphite/mint layout, a large aspect-ratio-aware preview, quick zoom buttons, recording timer, thumbnail gallery button, and a collapsible tools panel. Existing Pro, filters, gallery and editing are retained.
- MAX photo requests CameraX high-resolution outputs and quality-first JPEG capture. STANDARD uses the normal output-size list; incompatible high-resolution stream combinations fall back to a compatible setting. Actual saved dimensions and megapixels are displayed when readable. No artificial upscaling. A 50 MP sensor does not guarantee 50 MP third-party output.
- Video exposes MAX and supported CameraX SDR recording profiles (UHD/4K, FHD, HD, SD); profiles and final recorded dimensions depend on device/encoder/preview compatibility. CameraX 1.5.0 does not expose a dedicated QHD quality constant; 1440p is not promised. MAX does not mean 4K on all models.
- Night shortcut opens native Night where advertised. Otherwise Night Assist requests a high-quality JPEG, preserves the original and creates a separate shadow-enhanced, edge-aware denoised copy (long edge limited to 4096 px for memory). Night Assist is single-frame software processing, not native multi-frame fusion, infrared, or detail reconstruction. Android 12+ may show a brighter preview; hardware low-light boost is attempted only where exposed on Android 15+. Native Night and other OEM modes control their own available resolution.
- Video Tools includes Night video: hardware low-light boost when supported, otherwise exposure-compensation assist where supported. Higher exposure can increase noise/motion blur; no promise of enhanced footage in total darkness. Torch and low-light boost are not used together.
- Android 10 (API 29) remains the minimum, including older device fallback; the Tecno Camon 30, other devices, output resolution and upgrade behavior require physical testing. The same signing key and application ID are retained.

## Advanced media editor (v0.5.1)

- Photo: exposure, brightness, contrast, saturation, warmth, tint, highlights, shadows, sharpening and vignette, original/edited comparison, movable crop, filters, 90-degree rotation and mirror. Watermark position, size and opacity are adjustable. Export 2048/3072/4096-pixel maximum long edge and JPEG quality 85–100; never upscale. Original files are untouched. High-resolution export depends on device memory.
- Video: trim, speed presets (0.5× to 2×), synchronized audio speed processing when audio is retained, mute, rotate and mirror, brightness/contrast/saturation, centered custom title, and source/HD/FHD/4K maximum output size (no upscaling). Playback previews trim, speed and mute; color, title, rotation, mirror and resolution are export effects. H.264/AAC MP4 only. No multi-track timeline, transitions, object removal or AI retouching.
- Unit tests cover crop position and no-upscale export dimensions. Physical playback, audio synchronization, codec/export performance and editor layout on older devices must be checked on an Android phone.

## v0.5.2 — refined capture interface

- Original monochrome camera layout with a larger, correctly proportioned viewfinder, restrained gold highlights, compact line icons, a minimal mode rail and a dedicated shutter.
- Settings overlay keeps quality, timer, microphone, night video, zoom and exposure available without permanently shrinking the preview. Flash and torch have separate top-bar controls.
- Neutral dark theme and explicit foreground colors across capture and editor screens. Existing capture capabilities, Android 10 minimum and release signing are unchanged. Device-level visual and camera testing remains pending.

## v0.6.0 — framing and native high-resolution capture

- 4:3, 16:9, 1:1 and Full photo framing using the CameraX viewport and fill-center preview. Full is a crop, not an increase in megapixels. Video keeps its normal 16:9 framing.
- Native tap focus with a focus-point indicator and nearby EV +/- controls; animated zoom selection, shutter flash and mode highlight; temporary capture feedback with real saved dimensions; distinguishable flash off, on and auto icons.
- Standard requests a 4000×3000-class JPEG, Auto max requests the best CameraX stream. Actual output depends on the camera and the selected crop.
- The active lens is inspected for normal/high-resolution JPEG streams and, on Android 12+ where advertised, maximum sensor pixel mode. A separate native Camera2 high-resolution JPEG session is offered only when an eligible high-res 4:3 format and metering stream are reported. Sensor mode uses 1×, flash/torch off and auto exposure, with a bounded metering phase and 12-second timeout. Unsupported combinations restore CameraX and tell the user to retry; no software upscaling or guaranteed 50 MP claim. Tecno Camon 30 and other phones require real-device validation.
- Android 10 minimum, application ID and permanent signing unchanged.

## v0.7.0 — computational night photography and camera diagnostics

- Night Auto uses a device Night extension if supported; otherwise opens the ordinary-camera stack mode. Night Stack takes 3 JPEGs, Night Ultra 5, Tripod 6; the last frame requests a negative-EV highlight bracket when supported. No forced positive EV. Device auto white balance is preserved; the fallback processing reduces chroma noise, gently lifts shadows and limits highlight clipping.
- Translation alignment, local motion rejection, bounded running fusion, spatial luminance/chroma denoising and modest sharpening. This does not recover clipped or absent scene detail; strong motion and failed capture frames are rejected, and the result reports the number used. The first original JPEG is saved separately; processed exports are memory-bounded (up to 4096 pixels on long edge, lower on low-memory phones). No upscaling or ML-generated details. Processed files do not retain all EXIF metadata.
- Tripod requests a lower ISO/longer shutter from the first metered JPEG's EXIF only on manual-sensor capable cameras, with bounded 0.5 s target; falls back to automatic exposure otherwise. Night Pro opens existing manual controls with night-oriented starting ISO/shutter values, not guaranteed hardware settings. Device testing is required.
- Resolution settings include copyable diagnostics for publicly available camera IDs: regular/slow/high-resolution JPEG options, maximum sensor pixel map, request flags, physical ID metadata and eligible native capture mode. Same-facing alternate public camera IDs may offer genuine sensor output with an explicitly labeled alternate lens; field of view may differ from the live preview. A sensor pixel array by itself does not prove high-resolution JPEG access. No private-camera bypass or artificial 50 MP enlargement.
- Android 10 minimum, signed updates and existing application ID unchanged.

## v0.7.1 — one saved night photo per shutter press

Night Stack, Ultra and Tripod now keep all source JPEGs in temporary storage during processing and publish only the processed image. If processing fails after a successful capture, the app publishes one unprocessed fallback JPEG instead. Successfully captured partial bursts remain usable. Temporary files are removed after processing. Existing gallery entries remain untouched; Android 10 minimum and release signing are unchanged.

## v0.8.0 — experimental Super Resolution

Open Modes → Super Res, or photo settings → Super Resolution. Select 25, 50 or 100 MP. Four neutral-exposure JPEGs are captured at 1×; coarse/fine translation registration and phase-weighted fusion with local motion rejection reduce noise and can recover detail when the frames contain useful subpixel offsets. A bounded-memory strip encoder saves a single high-quality computational JPEG and keeps source frames temporarily in app storage. Insufficient alignment, memory or storage falls back to a single original JPEG. Hold still; moving scenes may not benefit. The reported output dimensions are computational, not native sensor resolution; 100 MP is not a promise of 100 MP of optical detail. Processing can be slow and source resolution may be reduced on older/low-memory phones. Computed output does not retain all EXIF/GPS metadata. Android 10 minimum and signing unchanged. Device testing still required.

## v0.9.0 — in-app updates

- Camera three-dot menu → Updates, with manual checks, optional daily foreground checks, release history and sharing. Automatic checks only retrieve metadata; the user approves downloading and Android installation separately.
- Public GitHub releases include metadata generated from the signed APK's actual version and SHA-256. Update selection compares Android version codes, supports signed previews, rejects downgrades and verifies size, SHA-256, package name, version and the installed signing certificate before handing a private FileProvider URI to Android's installer.
- On Android 10+, allow app installs from AKAcam when prompted, then return and tap Install update. No silent installation. Existing photos and settings are retained with matching signatures. The first updater-enabled build must be installed manually; previous releases without metadata appear in history but are not eligible for in-app installation.

## v0.9.1 — dedicated APK distribution repository

The update checker, downloads, release history and sharing now use the public `abukaiser/AKAcam-realease` repository. The full source changelog remains in `abukaiser/AKAcam`. Signed APK distribution must be synchronized to the dedicated repository before in-app updates can become available there.

## v0.9.2 — in-app update verification release

- Correct dark-mode contrast in the Updates screen: white headings, readable row labels, gold automatic-check toggle and readable download confirmation. Shorter description on small screens.
- Increment the Android version code so v0.9.1 can discover and install this signed update from the dedicated `AKAcam-realease` repository. Camera features and signing key are unchanged. On-device installation remains to be tested.

## v0.9.3 — reliable update discovery

- Read the public `updates.json` index from `AKAcam-realease` via GitHub raw content first; fall back to the releases API if the index is unavailable or invalid. The mirror workflow refreshes metadata only after the signed APK is available in the distribution repository. No GitHub login or API token on the phone.
- Show a direct official releases browser link for network failures. Existing SHA-256, APK package, version code and signing-certificate verification remain unchanged. Android 10 minimum and permanent signing remain unchanged. The old v0.9.1 updater cannot use the new index, so install this signed fix manually once before testing another in-app upgrade.

## v0.9.4 — in-app upgrade test

- Version 0.9.3 successfully checked for updates on the owner's TECNO Camon 30. This version increments the Android version code to 19 for a full in-app download, verification and installation test from the `AKAcam-realease` distribution repository.
- No changes to camera features, permissions, application ID, update verification, minimum SDK or permanent signing key. Physical download and installation testing remains pending.

## v0.9.5 — accessible update controls

- Fixed header and action footer with Android safe-drawing insets keep download, cancel and install actions above the system navigation area. Only the middle content scrolls.
- Show available signed release first, compact settings rows and collapsed release notes with expand/collapse and a full release link. Gold primary actions, download progress percentage and explicit verification status.
- Preserve confirmation, SHA-256, package/version and permanent signing-certificate verification. No camera changes or new permissions. Android 10 minimum unchanged. Phone layout and end-to-end upgrade require physical-device testing.

## v0.9.6 — download and install test

- Signed test update for v0.9.5 on the TECNO Camon 30: check, download, verify and install from within AKAcam.
- Android version code 21. No changes to the updater, camera features, permissions, minimum Android version or permanent signing key.

## v0.9.7 — update buttons inside the release card

- Move Download, Install, Cancel and progress into the top of the scrollable update card, before release notes. Remove the bottom footer entirely; fit the dialog to system bars and add 64 dp scroll-end spacing. Return to the top after update checks.
- Preserve permanent signing, verification, permissions and Android 10 minimum. A physical-device installation and a subsequent update are needed to validate the new layout.

## v0.9.8 — immersive main camera viewfinder

- Full-screen photo and video preview by default, with translucent top and bottom control overlays, gold active modes, and the status bar hidden on the main camera; restore it for gallery, editor, updates and other camera screens.
- Retain photo framing choices and add a switch for full-screen video preview. Full framing can crop the preview and captured field of view; use 4:3 or native sensor/Super Resolution modes for maximum sensor framing. No changes to image processing or signing.
- Keep v0.9.7's top-card update controls. Android 10 minimum unchanged. Real-device viewfinder, capture framing, and update testing remain necessary.


## v0.9.9 — full-detail photo capture

- Separate full-screen viewfinder crop from saved JPEG: Full and 4:3 save the full available JPEG stream at the selected zoom, without the screen-shaped crop. Explicit 16:9 and 1:1 still crop intentionally.
- Request HAL-advertised high-quality noise reduction, edge processing and chromatic aberration correction. Natural retains the camera JPEG; optional Enhanced applies conservative edge-aware denoising at full dimensions with memory fallback. Optional Motion priority requests fixed 30 fps when supported; exposure remains device-controlled.
- One published JPEG per shutter, transactional MediaStore save. Keep the existing full-screen UI, updater, Android 10 minimum and signing. Actual native resolution, image quality, shutter speed and low-light performance depend on the device; no claim of native 50/100 MP or stock-camera equivalence. Physical testing pending.


## v0.10.0 — computational image quality

- Default Smart photo mode captures three full-resolution JPEGs when flash/torch and Motion priority are off in Full or 4:3 framing. Adds a darker highlight exposure when the first frame has both bright highlights and dark regions and EV compensation is supported. Natural remains original JPEG; Enhanced uses single-frame adaptive processing; cropped/flash/motion-priority Smart uses single-frame enhancement.
- Coarse and fine translation alignment, block and pixel motion rejection, exposure normalization, adaptive luma/chroma denoising, conservative neutral tint correction, shadow tone and highlight roll-off. JPEG output retains reference dimensions and essential EXIF. No simulated sensor pixels or automatic ISO guarantee. Moving subjects may still produce artifacts; use Motion priority or Natural for fast action. A low-memory or failed processing path keeps the original JPEG.
- Night Stack/Ultra/Tripod now use the same memory-bounded full-dimension pipeline. Existing native Night, Super Resolution, Pro, video and updater remain available. Android 10 minimum, package and permanent signing unchanged. One published JPEG per capture. Live-device quality and processing speed require physical testing.


## v0.10.1 — Intelligent Selfie Engine

- Front-camera Smart and Enhanced photo modes use local face detection, optional face-aware AE (auto exposure when EV is zero and no recent manual tap), face-local shadow recovery and restrained cool-cast correction. Smart may request a highlight bracket for uneven face lighting. No face recognition or uploads.
- Front camera settings: face-aware processing on by default, mirror saved selfies off by default, optional edge-aware beauty at 0–100% (default 0%). Natural preserves original JPEG pixels; optional mirror uses EXIF without recompression. Unsupported detection/metering falls back to existing processing.
- One gallery JPEG per shutter, full available native resolution in Full/4:3. Separate Pro, native sensor and creative modes are unchanged. Physical device testing required; no claim of OEM-equivalent quality.


## v0.10.2 — adaptive image quality for both cameras

- Smart and Enhanced photos automatically select daylight, indoor or low-light processing from sampled image luminance, tonal range and captured ISO. Spatially consistent near-neutral samples guide restrained white-balance correction; no arbitrary skin color or fixed warm filter. Adaptive tone and modest vibrance protect black/white endpoints, highly saturated areas and detected faces.
- Strong gradients favor the reference frame during fusion and tighter local motion rejection. Directional texture-aware denoising uses a bounded sharpening pass only on supported edges, not isolated noise. Rear portraits also get face-detail protection; front face-aware opt-out and adjustable beauty/mirror behavior remain intact. Full/4:3 retain available native JPEG dimensions and essential EXIF.
- Stack-based Night modes share the adaptive pipeline. Natural remains the original JPEG (optional mirror metadata only); dedicated Pro, native sensor/extension, Super Resolution and video modes are unchanged. Original-file fallback on unsupported/low-memory processing, one gallery JPEG per shutter, permanent signing, updater and Android 10 minimum unchanged. Real-device image quality, speed and face detection need testing; no claim of OEM-equivalent quality or native 50/100 MP.


## v0.10.3 — Intelligent Fast Capture

- Enhanced, Natural and Smart normal photo modes release the shutter after capture, while a bounded, serialized background queue processes/saves full-resolution JPEGs. Up to two accepted photos may be pending; keep the app running until all saves finish. Switching to other capture modes waits for pending saves.
- Smart selects one to three normal frames using captured ISO and scene luminance; high contrast can request a highlight bracket. Early motion detection can shorten a burst. Quality retains the previous three-frame plus optional bracket approach. Enhanced remains single-frame adaptive processing.
- Full-resolution rendering, EXIF, 98-quality processed JPEG, selfie-aware tone and existing noise/detail algorithms remain intact. Single-frame rendering skips the redundant fusion pass. Shorter camera request and selfie-metering waits reduce shutter preparation time. Native sensor and dedicated night paths unchanged.
- Actual front/rear capture latency and quality require testing on the owner's TECNO CL6; no measured speed/quality promise. Android 10 minimum and permanent signing unchanged.


## v0.10.4 — Capture responsiveness and gallery management

- Smart, Enhanced and Natural use CameraX latency-priority single-frame still capture at the selected full JPEG resolution. Avoid per-shot high-quality interop requests and synchronous preview readback; Quality retains the prior quality-priority multi-frame path. CameraX may use a different input JPEG quality in latency mode. Dedicated Night and native sensor capture unchanged.
- A bounded full-resolution four-neighbor edge-aware filter, adaptive colors and face-local tone/beauty replace the more expensive eight-neighbor renderer in fast modes. A cooperative 3.5-second render budget preserves the original JPEG if the work cannot finish; platform decode, encode and storage are not hard-realtime. Enhanced output uses JPEG quality 98 and retains essential EXIF. Quality/Night remain the stronger processing alternatives.
- Capture callbacks copy JPEG bytes off the main thread. 8-second JPEG/explicit crop capture timeout restores the camera session, no late callback can save a duplicate. A two-item background save limit prevents memory overload; gallery and camera switching remain available while saving, heavy advanced modes wait. Asynchronous thumbnail and screen-sized preview decoding remove main-thread gallery IO.
- Gallery Select and long press, select all, clear selection, bulk/single permanent delete confirmation, actual MediaStore deletion, Android consent when needed, refresh stored history and prune missing captures. Share, Edit and Info actions in preview. No broad storage permission and no deletion without user confirmation. Android 10 and above, package name and signing key unchanged.
- Build, unit tests and lint do not measure real phone latency or image quality. Physical testing is required on TECNO CL6 and older devices.


## v0.10.5 — Zoomable gallery and adaptive fast photo tuning

- Photo viewer supports double tap (2.5× / reset), pinch up to 10×, drag to pan, swipe left/right at fit zoom, previous/next buttons, tap-to-toggle full-screen and back to exit. Decode original JPEG at native dimensions up to 24 MP subject to device memory; larger files use a bounded preview (no changes to saved image). Keep multi-select, sharing and confirmed deletion.
- Enhanced and Smart use integer color tables per capture and row-local face masks to reduce CPU work; improve indoor and backlit shadow curve, protect highlights, stronger edge-aware high-ISO grain cleanup, and subtle low-ISO detail boost. Front face-aware tone and rear indoor portrait support; existing multi-frame Quality and Night remain available. No synthetic detail or forced native resolution.
- Auto max remains highest compatible JPEG; Fast 12 MP is the existing standard stream choice preferred for capture rate. Shutter releases before background saving with the existing bounded queue; no extra burst in fast modes. Actual speed and image quality depend on camera HAL and require TECNO CL6 testing.
- Android 10 minimum, package, permanent signing and update verification unchanged.


## v0.10.6 — Android-wide compatibility preview

- Select the front camera on Android devices reporting a front camera but no rear camera; retain capability checks for lens switching and advanced modes.
- Clear capture-busy state even if the manufacturer's camera driver rejects resetting optional processing settings. Keep the existing capture timeout, background save queue and image-quality processing.
- Gallery zoom uses drawable intrinsic dimensions for correct fit/pan across display densities. If high-resolution hardware bitmap decoding fails, retry with bounded 8 MP and 4 MP software previews; original saved photos are not modified.
- Android 10 minimum, package ID, updater verification and pinned permanent signing certificate unchanged.
- Compatibility branch passed compile, lint and unit tests. Android 10, 13, 15 and 16 emulator jobs were cancelled during virtual device preparation before runtime tests. This is a signed development preview, not a claim of verified support on every Android device. Real sensor performance and OEM camera behavior remain unverified.


## v0.10.7 — Fast Night capture

- Night Fast is the default dedicated Night mode on both lenses. A single standard full-resolution JPEG is captured with latency priority, no burst or exposure bracket, then enhanced using the bounded edge-aware night renderer in a background save queue. Original JPEG is retained if processing is too expensive. Up to two photos can await saving; the shutter is released once capture completes.
- Night Stack, Ultra, Tripod and supported device Night Auto remain available for stronger noise reduction and dynamic range. Handheld Stack skips redundant exposure adjustments and brackets highlights only when necessary. Multi-frame modes inherently take longer.
- Capture has an eight-second timeout and reopens the session if the camera driver stalls. Actual device latency and quality remain unverified; single-frame Night is a speed/quality tradeoff in very dark scenes. Android 10 minimum, signing key and updater unchanged.
