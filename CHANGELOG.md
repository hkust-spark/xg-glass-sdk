# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/), and this project follows semantic versioning.

## [Unreleased]

### Added

- Optional `PreCaptureHintGlassesClient` wrapper in `com.xgglass.core` that asks an
  app-supplied `PreCaptureHintHook` for a place hint when a photo is requested or a
  video stream starts. It is off by default, never delays capture, takes the location
  from the app, and reports `NoInformation` rather than allowed when nothing is known.
  See `docs/pre-capture-hints.md`.
- Regression coverage for Rokid connection/display/audio sessions, Omi GATT and
  codec negotiation, encoded-audio interruption, and Swift photo cancellation.
- Swift adapter compilation against the current Kotlin XCFramework in iOS CI,
  including pull requests that change Swift sources or the package manifest.

### Changed

- Meta DAT for Android now resolves from Maven Central, where Meta moved it. The old
  GitHub Packages location no longer serves it, so source builds and generated apps
  with Meta had stopped building. No GitHub token is needed any more. Generated
  all-device apps now always include Meta and use minSdk 29; apps created with
  `--devices` use minSdk 29 only when Meta is selected.
- **Breaking (next minor release):** Meta DAT is now 1.2.0 on Android and iOS.
  The Swift Package and iOS sample now require iOS 17.2. Camera access uses DAT's
  camera capability and its lifetime controls; applications must use DAT App Model.
  `xgglass-device-meta` is now built for JVM 11, as Meta's own library is.
- Upgraded Rokid CXR-M from 1.0.4 to 1.2.2, including the new audio/callback APIs
  and 16 KB-aligned vendor native libraries. Real-glasses validation remains required.
- Updated CameraX to 1.6.2, AppCompat to 1.8.0, Tink Android to 1.24.0, and MockK
  to 1.14.13. Frame's existing Git dependencies now have explicit commit pins.
- Made Ruff's version and rule set explicit so CI does not change when upstream
  defaults change. Meta Android compilation now also runs on PRs with package access.
- `disconnect()` now ends a `connect()` that is still running, on Omi, Even G1, Frame,
  Rokid, and Meta for Android. That `connect()` fails with `GlassesError.NotConnected`.
- `PlayAudioOptions.interrupt`, which is on by default, now also stops PCM clips. The
  interrupted `playAudio()` call returns an error. `disconnect()` stops PCM clips too.
- An Omi photo with a missing Bluetooth chunk now fails instead of returning a damaged JPEG.
- Rokid and simulator timeouts are now reported as `GlassesError.Timeout`.
- RayNeo's `connectTimeoutMs` covers only connecting. Copying and installing a large APK
  no longer has to finish within the same 30 seconds.
- Android XR reports only the capabilities for which a bridge is provided.
- Generated apps release the glasses when their Activity is destroyed, for example on rotation.
- Removed the unused `SimDisplayActivity` from `xgglass-device-simulator`.

### Fixed

- Omi iOS ignored CoreBluetooth callbacks that arrived through a new Kotlin wrapper
  object, which could stop it from connecting at all (regression in this unreleased version).
- RayNeo and INMO no longer leave the camera running when the app disconnects while a
  video stream is still starting.
- Meta (Android and iOS) and Frame now report `Disconnected` when the glasses drop the
  link, so `connect()` works again without calling `disconnect()` first.
- PCM playback no longer blocks the calling thread, can be cancelled, and returns when
  the clip ends instead of waiting for its full length a second time.
- Restarting the Even G1 microphone no longer returns a session without audio.
- Omi and Even G1 can find devices on Android 12+ in apps that depend on only that adapter.
- `xg-glass run --sim` no longer leaves the project in simulator mode. If an older CLI
  already did, set `XG_SIMULATOR` back to `"false"` in `app/build.gradle.kts`.
- `DisplayMode.APPEND` now appends on Even G1 and Frame instead of replacing the text.
- Omi and Even G1 always close their Bluetooth links when a connect fails, is cancelled,
  or is followed by `disconnect()`; a link that drops during setup is reported at once.
- Frame can connect again after `disconnect()`, and calls made while it is disconnected
  fail instead of waiting forever.
- Stopping a microphone always delivers the end-of-stream chunk on Omi.
- The first RayNeo install from a new phone now shows the ADB prompt on the glasses and
  continues once it is accepted. Installs can be cancelled, no longer hang when the
  glasses go silent, accept any APK file name, and remove the pushed APK afterwards.
- Meta no longer records from the phone's microphone when the glasses disconnect while the
  microphone is starting (Android), and reads the microphone format only once the glasses
  are the active input (iOS).
- A camera timeout no longer ends a simulator video stream without an end-of-stream frame.
- CLI: setup keeps the Java, Android SDK, and Flutter entries it wrote to `~/.zshrc` before;
  `variant` and `module` in `xg-glass.yaml` are used; Flutter is only downloaded for apps
  that include Frame; absolute SDK paths and Rokid environment variables work in generated apps.
- Changing the app entry class now also updates the generated RayNeo glasses app.
- `MetaMockDeviceRig.enable()` works in apps that have not configured Meta DAT themselves.
- Fixed Swift `DeviceCapabilities` construction/copy calls in the Meta adapter and
  iOS sample after the video/image/battery capabilities were added in 0.3.0.
- Fixed Rokid stale connection state after link loss, callbacks from obsolete
  connection attempts, Wi-Fi cancellation cleanup, dropped APPEND text, queued
  display work surviving disconnect, and unreported vendor display failures.
- Fixed Meta iOS photo timeouts and cancellation, concurrent capture ownership,
  and the sample's missing microphone privacy description.
- Fixed encoded-audio interruption/disconnect leaving suspended playback calls
  behind; cleanup now handles preparation errors and ignores late callbacks.
- Corrected signed 8-bit PCM conversion at Android audio capture/playback boundaries.
- Serialized Omi GATT reads, writes and subscriptions, awaited their results, and
  discovered the audio codec instead of labelling every firmware payload as Opus.
- Fixed Omi/Even iOS BLE writes by copying bytes into Foundation `NSData` rather
  than casting a native pointer to an Objective-C object.
- Removed obsolete RayNeo AARs from the managed host dependency directory on
  upgrade and ordered synchronization before the host build.
- Rejected escaping tar paths/links and special files on older supported Python
  versions, including versions without the backported extraction filter.
- Normalized tar symlink separators on Windows so valid internal links remain
  readable with older Python tar extractors.

## [0.3.0] - 2026-07-09

### Added

- Added the Phase 1 video streaming API: `VideoFrame`, `VideoFormat`,
  `VideoStreamOptions`, `VideoStreamSession`, `PushVideoStreamSession`,
  `GlassesClient.startVideoStream`, `DeviceCapabilities.canStreamVideo`, and
  JPEG stream support for the Android simulator, INMO runtime, and RayNeo
  runtime adapters. Generated apps and `xg-glass validate` now include a
  `video_stream_3s` smoke command, and `scripts/sim-e2e.sh` checks the
  simulator video marker.
- Added `DisplayImage`, `DisplayImageOptions`, `ImageEncoding`, `ImageScaleMode`,
  `DeviceCapabilities.canDisplayImages`, and default `GlassesClient.displayImage`
  support, with Android simulator, INMO Air3 runtime, and RayNeo runtime
  implementations plus a generated-app smoke command.
- Added `xg-glass validate` for guided hardware-validation runs with paste-ready issue reports.
- Added `GlassesEvent.BatteryLevel` and `DeviceCapabilities.supportsBatteryEvents`, with Omi BLE Battery Service events, on-device INMO/RayNeo runtime battery events, and Simulator battery hooks.

### Changed

- Unified `capturePhoto()` behavior during active video streams for Simulator,
  INMO runtime, and RayNeo runtime adapters: calls now return the latest stream
  frame, or wait up to `CaptureOptions.timeoutMs` for the first frame before
  timing out, instead of using adapter-specific camera or busy behavior.
- Shared the Omi button protocol parser between the Android and iOS Omi modules through a common source directory.
- Refreshed the Android toolchain to Gradle 9.6.1, Android Gradle Plugin 9.2.1, and AndroidX Core 1.18.0, and aligned the generated-app template including its stale coroutines 1.8.1 to 1.11.0 fix.

### Fixed

## [0.2.1] - 2026-07-07

### Added

- Added `GlassesEvent.LongPress` and `DeviceCapabilities.supportsLongPressEvents`, with Even G1, INMO Air3, and Simulator event support plus generated-app simulator buttons for hardware-free tap and long-press testing.
- Added a portable `scripts/sim-e2e.sh` simulator smoke test and nightly KVM GitHub Actions workflow with logcat, screenshot, UI XML, and per-step evidence artifacts.
- Added `xg-glass run --devices` for single-file quick mode, so generated quick-run projects can use the same adapter selection as `xg-glass init`.
- Added generated `llms-full.txt` docs ingestion output with a stdlib generator and CI freshness guard.
- Added Omi DevKit button-service mapping on Android and iOS, with tap capability gated on discovered button services and legacy long-press events emitted when field firmware sends them.
- Added Play Feature Delivery guidance for app-owned dynamic feature modules that defer heavy Frame and Meta Android adapters.
- Added a deterministic JVM fake-BLE harness covering Omi Android scan, GATT callback, notification, and descriptor-write flows without hardware.
- Added a deterministic dual-arm JVM fake-BLE harness covering Even G1 Android scan, GATT callback, notification, command-response, and disconnect flows without hardware.

### Fixed

- Expanded the published API-docs site to a Dokka aggregate covering every Maven-published SDK module while preserving existing `core/` and `app-contract/` links.
- Added nightly simulator quick-run E2E coverage and verified managed Android command-line tools downloads with pinned SHA-256 checksums.
- Frame adapters now map spontaneous runtime reconnect/drop events consistently on Android and iOS, and end active microphone streams on disconnect/drop so audio collectors do not hang.
- Surfaced rejected SDK event emissions through `BaseGlassesClient.droppedEventCount` and a one-shot warning when `SUSPEND` event buffers overflow.

### Notes

- Patch-style release: all changes since 0.2.0 are additive or fixes, with no breaking API changes.

## [0.2.0] - 2026-07-07

### Added

- Even Realities G1 adapter on Android and iOS, including dual-BLE left/right arm connection, paged display output, LC3 microphone passthrough, and tap events.
- INMO Air3 on-glasses Android runtime adapter, including camera, display, microphone, raw/encoded audio playback, and tap events through host Activity key forwarding.
- Meta iOS microphone capture over Bluetooth HFP, with actual sample-rate reporting and route validation so the phone microphone is not silently substituted.
- Core API support for `GlassesModel.EVEN`, `GlassesModel.INMO`, and `AudioEncoding.LC3`.
- CLI generated-project device selection with `xg-glass init --devices`, including marker-based template filtering, explicit artifact sets for partial selections, and byte-identical default output when no device selection is requested.
- Generated Android app starter commands for capture, display, and microphone smoke tests, so fresh projects are end-to-end runnable out of the box.
- CLI first-run SDK auto-download for `xg-glass init` and single-file `xg-glass run`, cached under `~/.xg-glass/sdk/` with `--sdk` still available as an explicit checkout override.
- iOS dependency-guard CI for Kotlin/Native tasks on dependency pull requests.
- App-size design spike documenting measured generated-APK deltas and the decision to prefer per-artifact opt-in over Play Feature Delivery or runtime dynamic loading as the default direction.

### Changed

- Version catalog coverage now includes all versioned external dependency coordinates, including build-logic plugin classpath dependencies.
- Frame Android client now uses the shared base-client lifecycle plumbing and maps bridge state changes, including spontaneous reconnect/disconnect transitions, into the unified `ConnectionState`.
- `xg-glass run --sim` for generated projects now shares the single-file quick-mode path for simulator settings, emulator auto-boot, install, and launch.
- Toolchain upgraded to Gradle 9.3.1, Android Gradle Plugin 9.1.1, Kotlin 2.4.0, coroutines 1.11.0, `compileSdk` 36, AndroidX Core 1.17.0, CameraX 1.6.1, Dokka 2.2.0, and vanniktech Maven Publish 0.37.0.
- Kotlin Multiplatform Android modules migrated to `com.android.kotlin.multiplatform.library`, with build-logic convention updates for AGP built-in Kotlin.
- Embedded Frame Android support now consumes Flutter's `build aar` output for debug and release builds instead of a project dependency on the generated Flutter module.
- iOS CI jobs now run on `macos-26` with a pinned Xcode selection.

### Fixed

- Generated-app compatibility was restored after dependency refreshes, with CI coverage for generated simulator app assembly.
- Per-device Android modules now declare the runtime permissions their code paths use, so partial `--devices` selections get correct merged manifests instead of silently auto-denying undeclared requests such as `CAMERA` and `RECORD_AUDIO` in RayNeo-only apps.
- RayNeo-only generated app templates now compile by giving the filtered client factory an explicit `GlassesClient` type.
- Simulator `--local_video` and `--video_url` inputs are now wired through generated-project runs, stale simulator video paths are reset, and adb/device readiness checks fail loudly instead of silently continuing.
- Meta iOS HFP microphone teardown and routing hardening: disconnect/deinit now end streams, start is non-reentrant across permission prompts, route identity is pinned to the accepted HFP port, engine configuration changes are observed, teardown warnings are surfaced, and normal audio chunks cannot be emitted after end-of-stream.
- Dependabot ignore coverage expanded for blocked CXR-M and Android/Kotlin toolchain upgrades that require separate hardware or toolchain validation.

## [0.1.0] - 2026-07-02

### Added

- First public release of xg.glass.
- Unified `GlassesClient` API for camera, microphone, display, and audio across Rokid, RayNeo, Omi, Frame, Meta, and Simulator adapters on Android.
- Kotlin Multiplatform core and app-contract modules for shared SDK models and app entry contracts.
- iOS support through Simulator, Omi, and Meta adapters plus the Swift Package products `XgGlass` and `XgGlassMeta`.
- `xg-glass` CLI for generated-project workflows, build/install/run commands, and source-based simulator development.
- Maven Central distribution for Android artifacts, PyPI distribution for the CLI, and Swift Package distribution for iOS.

### Notes

- Hardware-validation status varies by device. RayNeo x2 has been validated; RayNeo x3 Pro is not yet validated on hardware.
- Frame support from Maven provides the bridge API only; the working Frame integration currently uses the source/CLI flow with the embedded Flutter module.
- Android XR remains a non-functional preview scaffold and is not published in 0.1.0.
