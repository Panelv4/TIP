# TIP — independent spatial computing

TIP is an independent Android spatial-computing prototype. It does not require CRADEL, Project-Life/HandTrace, ARCore, AR Foundation, Unity, or Google Play Services for AR.

## V0.1 spatial engine + app-runtime prototype

This repository establishes a Kotlin/Android Camera2 + SensorManager + OpenCV + OpenGL ES foundation, plus an incremental declarative application runtime:

- Camera2 runtime capability query and timestamped YUV luma frames; preview and analysis share a configured crop/stream size. Resolution-aware size selection avoids tiny exact-aspect modes (such as 160×96) when a useful 640×360/640×480-class stream is available.
- The preview applies sensor/display rotation once in a shared image-to-view transform and requests HAL rotate-and-crop `NONE` when supported. The HUD reports sensor, display, preview and HAL rotation values to diagnose device-specific orientation behavior.
- Camera calibration metadata is used only when the HAL supports disabling distortion correction; Android's coefficient order is converted for OpenCV. Otherwise the focal-length estimate or centered-FOV fallback is explicitly marked approximate.
- OpenCV ORB feature matching, RANSAC essential-matrix/recoverPose initialization, two-view triangulation and local-map PnP/RANSAC updates.
- Timestamped gyro orientation prior when Camera2 and sensor clocks are explicitly comparable; runtime accelerometer/gyro/linear-acceleration inventory and diagnostics.
- OpenGL ES camera background and calibrated-pinhole 3D scene; cube/panel placement, projected selection, camera-facing-plane drag, touch pinch resize, twist rotation, delete/clear and the initial local landmark point cloud.
- A data-only spatial app runtime prototype: validated 2D text/buttons/text fields, a closed local action set, identity/state/lifecycle, safe capability gates, focus/target checks and metadata-only audit. The registry is capped at 16 instances and each Canvas-backed surface has bounded texture dimensions; app specs do not contain generated OpenGL.
- A working spatial calculator example with digit/operator/parenthesis/edit keys and a bounded arithmetic evaluator. Touch and hand pinches activate its controls; the toolbar's local keyboard can bind to a verified spatial text field and route input only to that field. Drag moves the surface and a two-finger pinch resizes it. App state/specs persist in app-private storage; spatial pose/focus remain session-local, and restored apps start suspended.
- Optional registered `InputMethodService` keyboard for the Android system's currently focused editor. It supports modifiers, editing, numeric mode and editor actions, detects password fields, and never chooses or injects into an arbitrary background app. It is not yet bridged to TIP's custom rendered text fields; those use local runtime input. User must enable/select TIP Keyboard in Android settings.
- Default-on MediaPipe Hand Landmarker input, adapted from the model/runtime path used by Project-Life/HandTrace. It analyzes downsampled color frames on a separate handler and draws an image-space skeleton with a pinch-point cursor. In `Place`, pinching empty space creates the selected cube/panel at the traced pinch ray and holds it for wrist-driven movement; pinching existing objects or app controls grabs or activates them. The touch workflow remains available; there is no hand-toggle button.
- Visible `INITIALIZING`, `TRACKING`, `DEGRADED`, `LOST` and `RECOVERING` state, confidence, feature/inlier counts, FPS, processing time, sensor timing, CPU and heap estimates; hand delegate, result rate, inference/callback timing, frame-to-result timing, drops and result age.
- An Android-free `core/` module for coordinate math, camera projection, timestamped pose history, state transitions, session anchors, workspace commands and the provider-neutral hand-input contract.

**Important scope/claim boundary:** this is not a validated production SLAM or metric VIO implementation. Monocular two-view geometry has unknown scale; TIP labels distances as arbitrary map units. V0.1 uses visual translation (two-view initialization/local-map PnP) and a gyro orientation prior. Accelerometer data is diagnosed but not fused into translation. There is no loop closure, persistent spatial mapping, robust/global relocalization, or cross-session anchor persistence. The app-runtime prototype does persist app specs and non-secure state, but it deliberately clears spatial placement/focus on restart because the visual map itself is not persisted. It has a fixed action whitelist, not arbitrary generated code, no natural-language spec generator, and no external agent transport. Metric monocular hand depth is also absent. A lost pose can recover only if the current in-memory landmark map again supports local PnP. Visual content is hidden when the estimated position is invalid. Device calibration, overlay registration, drift, hand/IME usability, end-to-end lag, FPS, thermal stability and tracking recovery remain unverified until measured on the target tablet. The bundled model's redistribution terms still need confirmation; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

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
2. Choose `Cube` or `Panel` and stay in `Place`. Tap empty camera-view space, or pinch empty space with the tracked hand to create the selected object one **arbitrary map unit** along that calibrated ray (not a metre estimate). While the hand pinch is held, move the wrist to move the object; hit-tested objects and app surfaces take priority over creating a new object.
3. Switch to `Select / move` and tap or pinch an existing object to select it (selected objects are highlighted). Drag with touch or keep the hand pinched and move the wrist to move it in a plane facing the camera at grab start. A two-finger touch pinch scales it uniformly and twisting the fingers rotates it around the camera-facing axis. The `Smaller`, `Larger`, and `Rotate` buttons provide discrete alternatives.
4. Use `Delete` for the selected object, `Clear` for all session objects, or `Reinit` to start a fresh visual map. All objects/anchors are in-memory for the current tracking session and disappear on reinitialization or process exit.
5. Move the tablet around the placed objects and verify the virtual geometry changes viewpoint with the camera. Watch pose validity, tracking state, inliers, recovery events, and diagnostics. If tracking is lost, stop treating the last numeric pose as current; device-level registration and return-to-view error still need to be measured using the validation worksheet.

## Use the spatial app prototype

1. Wait for `TRACKING` and tap `New Calculator`. TIP creates a real app instance and places its surface about one arbitrary map unit in front of the current camera; it is not a measured physical distance.
2. Tap the calculator's number/operator keys. `(`, `)`, `⌫`, `C`, and `=` edit or evaluate the app's local expression state. The expression/result are handled by validated app actions, not by decorative geometry or arbitrary code.
3. Press `Keyboard`, choose the expression field, and use the local focus-bound keyboard for digits and operators. `Done` clears that spatial field's focus. This is a separate route from the Android system IME described below.
4. Drag the surface to move it; two-finger pinch resizes it. Hand tracking starts by default: pinch an app control to activate it or pinch the surface background and move your wrist to reposition it. These controls use the timestamp-matched camera pose and still require hardware validation.
5. `Suspend / Resume` controls the selected instance; `Close App` terminates it and removes its saved state. `Open / Place App` lists saved instances. Specs and non-secure state persist in TIP's private app storage, but focus and world pose do not. After restarting TIP, select a saved app and place it again in the new session map.
6. The runtime currently supports only data-only `TEXT`, `BUTTON`, and `TEXT_FIELD` components plus a bounded set of local state actions. It does not run AI-generated Kotlin/GL/shaders, have a natural-language app generator, or expose an agent API. See [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md) for capabilities, audit and lifecycle limits.

## Use TIP Keyboard (Android system IME)

TIP registers an optional keyboard service. Enable `TIP Keyboard` in Android Settings → System → Languages & input → On-screen keyboard (the exact path varies by device), then select it from the system keyboard picker in a standard Android text field. It writes only through Android's `InputConnection` for the currently focused editor; it cannot choose a background app. Password-type editors are treated as secure (no suggestions or clipboard feature), and unsupported editors report delivery unavailable. This system keyboard does not yet connect to custom text fields drawn inside TIP's spatial surfaces; calculator input uses its spatial controls or the separate, focus-bound toolbar keyboard.

## Use default-on hand interaction

1. Grant camera permission and wait for the visual tracker to report `TRACKING` and the HUD's hand state to show a live result. MediaPipe starts automatically (GPU first, CPU fallback); no hand-toggle button is provided. The skeleton and pinch-point cursor follow the camera image.
2. In `Place`, select `Cube` or `Panel`, then pinch in empty camera-view space. The selected object appears one arbitrary map unit along the traced pinch ray. Keep the pinch held and move your wrist to drag it; release to place it.
3. In `Select / move`, pinch an existing object and move your wrist to drag it. Pinching a calculator control activates it; pinching the background of an app surface grabs and moves the surface. Touch controls remain available.
4. A low-confidence/lost hand, stale result, or invalid timestamp-matched camera pose cancels a grab. Tap `Camera: Back` / `Camera: Front` to switch lenses. The front preview, hand overlay, object projection, and touch/hand rays use the same mirrored view transform. Switching lenses resets tracking and clears session objects because the two camera coordinate frames are not calibrated to each other.
5. The HUD reports the selected delegate, result FPS, detector-callback latency, frame-to-result time, input drops and result age. These are diagnostics, not evidence of tracking accuracy or latency; default-on hand analysis may increase CPU use, heat or lag and still requires hardware validation.

The hand gesture uses a palm-width-normalized image-space pinch to place or select content, then uses the wrist landmark's Camera2 ray to translate it on the camera-facing map plane established at grab start. It is not a metric 3D hand position or physical-surface interaction; camera map scale and odometry quality still bound the result.

## Project structure

```text
core/       Pure Kotlin math, tracking/workspace contracts, declarative app runtime, keyboard controller and tests
app/        Camera2, SensorManager, OpenCV visual odometry, OpenGL ES app surfaces, Android UI and optional system IME
docs/       Architecture, integration contracts, environment plan and validation worksheet
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/COORDINATE_SYSTEMS.md](docs/COORDINATE_SYSTEMS.md), [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md), and [docs/TESTING.md](docs/TESTING.md).

## Validation status

This coding environment has no JDK, Gradle installation, Android SDK/NDK, `adb`, emulator, or connected RMP2204. The new core unit tests and Android changes therefore **have not been compiled or run locally**, and no camera/sensor/IME capability or device performance result is claimed. GitHub Actions is configured to run unit tests and assemble a debug APK when a runner executes it. Physical-device verification—including IME enablement, standard-editor input, app surface hit testing, resize/drag, and hand activation—is still required; use [docs/HARDWARE_VALIDATION.md](docs/HARDWARE_VALIDATION.md) and leave result fields blank until measured.

Public CRADEL and Project-Life/HandTrace sources were inspected read-only; no application source code from them was copied or modified. TIP uses its own workspace and coordinate contracts. Its bundled MediaPipe model file is an attributed binary copy from Project-Life; the model's redistribution terms remain unverified, as documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
