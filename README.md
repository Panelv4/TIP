# TIP — independent spatial computing

TIP is an independent Android spatial-computing prototype. It does not require CRADEL, Project-Life/HandTrace, ARCore, AR Foundation, Unity, or Google Play Services for AR.

## V0.1 engineering scope

This repository establishes a Kotlin/Android Camera2 + SensorManager + OpenCV + OpenGL ES foundation:

- Camera2 runtime capability query and timestamped YUV luma frames; preview and analysis share a configured crop/stream size. Resolution-aware size selection avoids tiny exact-aspect modes (such as 160×96) when a useful 640×360/640×480-class stream is available.
- The preview applies sensor/display rotation once in a shared image-to-view transform and requests HAL rotate-and-crop `NONE` when supported. The HUD reports sensor, display, preview and HAL rotation values to diagnose device-specific orientation behavior.
- Camera calibration metadata is used only when the HAL supports disabling distortion correction; Android's coefficient order is converted for OpenCV. Otherwise the focal-length estimate or centered-FOV fallback is explicitly marked approximate.
- OpenCV ORB feature matching, RANSAC essential-matrix/recoverPose initialization, two-view triangulation and local-map PnP/RANSAC updates.
- Timestamped gyro orientation prior when Camera2 and sensor clocks are explicitly comparable; runtime accelerometer/gyro/linear-acceleration inventory and diagnostics.
- OpenGL ES camera background, calibrated-pinhole 3D cube/panel placement, axes/grid and initial local landmark point cloud.
- Visible `INITIALIZING`, `TRACKING`, `DEGRADED`, `LOST` and `RECOVERING` state, confidence, feature/inlier counts, FPS, processing time, sensor timing, CPU and heap estimates.
- An Android-free `core/` module for coordinate math, camera projection, timestamped pose history, state transitions, session anchors, workspace commands and future hand-provider contracts.

**Important scope/claim boundary:** this is not a validated production SLAM or metric VIO implementation. Monocular two-view geometry has unknown scale; TIP labels distances as arbitrary map units. V0.1 uses visual translation (two-view initialization/local-map PnP) and a gyro orientation prior. Accelerometer data is diagnosed but not fused into translation. There is no loop closure, persistent mapping, robust/global relocalization, cross-session anchor persistence, hand tracker, or external agent transport. A lost pose can recover only if the current in-memory landmark map again supports local PnP. Visual content is hidden when the estimated position is invalid. Device calibration, overlay registration, drift, FPS, thermal stability and tracking recovery remain unverified until measured on the target tablet.

## Build

Requirements:

- JDK 17
- Android SDK Platform and Build Tools 35
- Android device/emulator with Camera2 for runtime; real-device validation target is realme Pad 2 (RMP2204)
- Internet access to resolve Gradle plugins and the OpenCV Android AAR on first build

```bash
./gradlew test :app:assembleDebug
```

APK output (if the build succeeds): `app/build/outputs/apk/debug/app-debug.apk`.

Install on a connected Android device:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

The app requests camera access at runtime. It reports which rear camera, stream size, timestamp source, intrinsics source, AF modes and motion sensors are actually present. It does not assume the RMP2204 is compatible based on specifications.

OpenCV is resolved as `org.opencv:opencv:4.10.0`; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). The selected stack does not include ARCore.

## Use

1. Start in a reasonably lit indoor room with texture and wait for a stable `TRACKING` state.
2. Select `Cube` or `Panel` and tap the camera view to place it along the corresponding camera ray.
3. Move/rotate the tablet and inspect pose, confidence, FPS, inliers and point cloud. Reinitialization starts a new temporary map and clears its anchors.
4. Read the map scale and tracking validity indicators literally: distances are arbitrary, session-only units, and a stale numeric pose is not a valid position while the tracker reports loss.

## Project structure

```text
core/       Pure Kotlin math, coordinate/time contracts, tracking state, workspace and tests
app/        Camera2, SensorManager, OpenCV visual odometry, OpenGL ES renderer, Android UI
docs/       Architecture, environment plan, integration contracts and validation worksheet
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/COORDINATE_SYSTEMS.md](docs/COORDINATE_SYSTEMS.md), [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md), and [docs/TESTING.md](docs/TESTING.md).

## Validation status

This coding environment had no JDK, Gradle installation, Android SDK/NDK, `adb`, emulator, or connected RMP2204. The project has therefore **not been compiled or installed here**, and no camera/sensor capability or device performance result is claimed. GitHub Actions is configured to run pure unit tests and assemble a debug APK when a runner executes it. Physical-device verification is still required; use [docs/HARDWARE_VALIDATION.md](docs/HARDWARE_VALIDATION.md) and leave result fields blank until measured.

Public CRADEL and Project-Life/HandTrace sources were inspected read-only; their code was not modified. TIP remains an independent repository and uses only its own workspace and coordinate contracts.
