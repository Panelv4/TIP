# TIP — independent spatial computing

TIP is an independent Android spatial-computing prototype. It does not require CRADEL, Project-Life/HandTrace, ARCore, AR Foundation, Unity, or Google Play Services for AR.

## V0.1 engineering scope

This repository establishes a Kotlin/Android Camera2 + SensorManager + OpenCV + OpenGL ES foundation:

- Camera2 runtime capability query and timestamped YUV luma frames; preview and analysis share a configured crop/stream size. Resolution-aware size selection avoids tiny exact-aspect modes (such as 160×96) when a useful 640×360/640×480-class stream is available.
- The preview applies sensor/display rotation once in a shared image-to-view transform and requests HAL rotate-and-crop `NONE` when supported. The HUD reports sensor, display, preview and HAL rotation values to diagnose device-specific orientation behavior.
- Camera calibration metadata is used only when the HAL supports disabling distortion correction; Android's coefficient order is converted for OpenCV. Otherwise the focal-length estimate or centered-FOV fallback is explicitly marked approximate.
- OpenCV ORB feature matching, RANSAC essential-matrix/recoverPose initialization, two-view triangulation and local-map PnP/RANSAC updates.
- Timestamped gyro orientation prior when Camera2 and sensor clocks are explicitly comparable; runtime accelerometer/gyro/linear-acceleration inventory and diagnostics.
- OpenGL ES camera background and calibrated-pinhole 3D scene; cube/panel placement, projected selection, camera-facing-plane drag, touch pinch resize, twist rotation, delete/clear and the initial local landmark point cloud.
- Optional MediaPipe Hand Landmarker input, adapted from the model/runtime path used by Project-Life/HandTrace. It is off by default, analyzes a downsampled color frame on a separate handler, draws an image-space skeleton, and lets a pinch grab/move a virtual object using a timestamp-matched TIP camera pose. The touch workflow remains available.
- Visible `INITIALIZING`, `TRACKING`, `DEGRADED`, `LOST` and `RECOVERING` state, confidence, feature/inlier counts, FPS, processing time, sensor timing, CPU and heap estimates; optional hand delegate, result rate, inference/callback timing, frame-to-result timing, drops and result age.
- An Android-free `core/` module for coordinate math, camera projection, timestamped pose history, state transitions, session anchors, workspace commands and the provider-neutral hand-input contract.

**Important scope/claim boundary:** this is not a validated production SLAM or metric VIO implementation. Monocular two-view geometry has unknown scale; TIP labels distances as arbitrary map units. V0.1 uses visual translation (two-view initialization/local-map PnP) and a gyro orientation prior. Accelerometer data is diagnosed but not fused into translation. There is no loop closure, persistent mapping, robust/global relocalization, cross-session anchor persistence, metric monocular hand depth, or external agent transport. A lost pose can recover only if the current in-memory landmark map again supports local PnP. Visual content is hidden when the estimated position is invalid. Device calibration, overlay registration, drift, hand usability, end-to-end lag, FPS, thermal stability and tracking recovery remain unverified until measured on the target tablet. The bundled model's redistribution terms still need confirmation; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

## Build

Requirements:

- JDK 17
- Android SDK Platform and Build Tools 35
- Android device/emulator with Camera2 for runtime; real-device validation target is realme Pad 2 (RMP2204)
- Internet access to resolve Gradle plugins, OpenCV and MediaPipe Android artifacts on first build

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

## Use: place, select, and manipulate

1. Use a well-lit, textured scene and wait until the HUD reports `TRACKING`. Placement is disabled in other tracker states; TIP does not invent a pose when position is invalid.
2. Choose `Cube` or `Panel`, stay in `Place`, and tap an empty part of the camera view. The object is placed one **arbitrary map unit** along that calibrated camera ray; this is not a metre estimate.
3. Switch to `Select / move`, tap an object to select it (selected objects are highlighted), and drag to move it in a plane facing the camera at the start of the drag. A two-finger pinch scales it uniformly and twisting the fingers rotates it around the camera-facing axis. The `Smaller`, `Larger`, and `Rotate` buttons provide discrete alternatives.
4. Use `Delete` for the selected object, `Clear` for all session objects, or `Reinit` to start a fresh visual map. All objects/anchors are in-memory for the current tracking session and disappear on reinitialization or process exit.
5. Move the tablet around the placed objects and verify the virtual geometry changes viewpoint with the camera. Watch pose validity, tracking state, inliers, recovery events, and diagnostics. If tracking is lost, stop treating the last numeric pose as current; device-level registration and return-to-view error still need to be measured using the validation worksheet.

## Use optional hand interaction

1. Add an object with the touch workflow and wait for the visual tracker to report `TRACKING`.
2. Tap `Hands: Off`. The app initializes MediaPipe (GPU first, CPU fallback); hand analysis remains opt-in. Wait for a live result and verify the on-screen skeleton follows the camera image.
3. Pinch-hold over the rendered object to grab it, move your wrist to translate it, then release. A low-confidence/lost hand, stale result, or invalid timestamp-matched camera pose cancels the grab. Touch controls are still available.
4. Tap `Camera: Back` / `Camera: Front` to switch lenses. The front preview, hand overlay, object projection, and touch/hand rays use the same horizontally mirrored view transform. Switching lenses resets tracking and clears session objects because the two camera coordinate frames are not calibrated to each other.
5. The HUD reports the selected delegate, result FPS, detector-callback latency, frame-to-result time, input drops and result age. These are diagnostics, not evidence that the optional model improves end-to-end latency. Compare hands on/off on the target device under the same conditions; inference may increase CPU, heat or lag.

The hand gesture uses a palm-width-normalized image-space pinch to select the object, then uses the wrist landmark's Camera2 ray to translate it on the camera-facing map plane established at grab start. It is not a metric 3D hand position or physical-surface interaction; camera map scale and odometry quality still bound the result.

## Project structure

```text
core/       Pure Kotlin math, coordinate/time contracts, tracking state, workspace and tests
app/        Camera2, SensorManager, OpenCV visual odometry, OpenGL ES renderer, Android UI
docs/       Architecture, environment plan, integration contracts and validation worksheet
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/COORDINATE_SYSTEMS.md](docs/COORDINATE_SYSTEMS.md), [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md), and [docs/TESTING.md](docs/TESTING.md).

## Validation status

This coding environment had no JDK, Gradle installation, Android SDK/NDK, `adb`, emulator, or connected RMP2204. The project has therefore **not been compiled or installed here**, and no camera/sensor capability or device performance result is claimed. GitHub Actions is configured to run pure unit tests and assemble a debug APK when a runner executes it. Physical-device verification is still required; use [docs/HARDWARE_VALIDATION.md](docs/HARDWARE_VALIDATION.md) and leave result fields blank until measured.

Public CRADEL and Project-Life/HandTrace sources were inspected read-only; no application source code from them was copied or modified. TIP uses its own workspace and coordinate contracts. Its optional MediaPipe model file is an attributed binary copy from Project-Life; the model's redistribution terms remain unverified, as documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
