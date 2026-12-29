# TIP — independent spatial computing

TIP is an independent Android spatial-computing prototype. It does not require CRADEL, Project-Life/HandTrace, ARCore, AR Foundation, Unity, or Google Play Services for AR.

## V0.1 engineering scope

This repository establishes a Kotlin/Android Camera2 + SensorManager + OpenCV + OpenGL ES foundation:

- Camera2 runtime capability query and timestamped YUV luma frames; preview and analysis share a configured crop/stream size. Resolution-aware size selection avoids tiny exact-aspect modes (such as 160×96) when a useful 640×360/640×480-class stream is available.
- Preview, touch, MediaPipe landmarks, calibrated projection, and inverse pointer rays share one raw-image → right-angle rotation → center-crop → optional front-camera mirror transform. Camera orientation lock no longer forces landscape; the HUD reports sensor, display, preview and HAL rotation values. SurfaceTexture composition and upright framing still require device validation.
- Camera calibration metadata is used only when the HAL supports disabling distortion correction; Android's coefficient order is converted for OpenCV. Otherwise the focal-length estimate or centered-FOV fallback is explicitly marked approximate.
- OpenCV ORB feature matching, RANSAC essential-matrix/recoverPose initialization, two-view triangulation and local-map PnP/RANSAC updates.
- Timestamped gyro orientation prior when Camera2 and sensor clocks are explicitly comparable; runtime accelerometer/gyro/linear-acceleration inventory and diagnostics.
- OpenGL ES camera background and calibrated-pinhole 3D scene; cube/panel placement, projected selection, camera-facing-plane drag, touch pinch resize, twist rotation, delete/clear and the initial local landmark point cloud.
- MediaPipe Hand Landmarker input is active by default (GPU with CPU fallback), analyzes a downsampled color frame on a separate handler, draws image-space landmarks, and lets a real detected pinch grab/move virtual objects using a timestamp-matched TIP camera pose. There is no standalone hand on/off toggle; touch interaction remains available as a fallback.
- Visible `INITIALIZING`, `TRACKING`, `DEGRADED`, `LOST` and `RECOVERING` state, confidence, feature/inlier counts, FPS, processing time, sensor timing, CPU and heap estimates; hand delegate, result rate, inference/callback timing, frame-to-result timing, drops and result age.
- An Android-free `core/` module for coordinate math, camera projection, timestamped pose history, state transitions, session anchors, workspace commands, hand-input contracts, a strict typed spatial-action parser, and a bounded provider-neutral observe–reason–act–verify agent.
- A local deterministic spatial assistant by default plus an optional user-configured OpenAI-compatible HTTPS provider. Model output is limited to typed actions—never generated app code or arbitrary execution. Remote context sharing is off until explicitly enabled; consented requests can include the task, recent action history, tracking/hand status, structured workspace/map transforms, and local notes, but never camera frames/video or raw hand landmarks. Optional API keys are encrypted using Android Keystore.
- A camera-primary spatial-agent console with an in-TIP keyboard, consent-gated Android speech recognition and text-to-speech, approval prompts for destructive actions, cancellation, and local persistent agent notes. The 3D map and object anchors remain volatile and session-scoped.
- Voice-first navigation in a clean overlay UI (status pill, one primary action row, mic orb, `More` sheet): in-process speech recognition with live partials, an opt-in always-on "Hey TIP" wake-word foreground service, and a deterministic pre-model voice router feeding the same bounded agent loop.
- Interactive virtual-screen panels anchored in the scene: a virtual calculator (pure-Kotlin engine in `:core`) and YouTube playback inside the panel's WebView embed — never the device's real Calculator/YouTube apps, and no AccessibilityService or other-app automation. See [docs/VOICE_NAVIGATION_PLAN.md](docs/VOICE_NAVIGATION_PLAN.md).

**Important scope/claim boundary:** this is not a validated production SLAM or metric VIO implementation. Monocular two-view geometry has unknown scale; TIP labels distances as arbitrary map units. Visual translation uses two-view initialization/local-map PnP with a gyro orientation prior; accelerometer data is diagnosed but not fused into translation. There is no loop closure, persistent spatial mapping, robust/global relocalization, cross-session anchor persistence, or metric monocular hand depth. Agent notes persist locally, but objects/anchors do not persist across map sessions. The optional remote provider receives only consented task/history text and structured workspace/tracking context (including coarse hand-tracking status); it receives no camera frames/video or raw hand landmarks. A lost pose can recover only if the current in-memory landmark map again supports local PnP. Visual content is hidden when the estimated position is invalid. Camera/SurfaceTexture composition, upright framing, calibration, overlay registration, drift, hand usability, end-to-end lag, FPS, thermal stability and tracking recovery remain unverified until measured on the target tablet. The bundled model's redistribution terms still need confirmation; see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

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

## Use hand interaction (enabled by default)

1. Add an object with the touch workflow and wait for the visual tracker to report `TRACKING`.
2. The app initializes MediaPipe (GPU first, CPU fallback) automatically when resumed. Check the live skeleton and hand status in the HUD; there is no standalone hand on/off toggle.
3. In `Select / move`, pinch-hold over a rendered object to grab it, move your wrist to translate it, then release. A low-confidence/lost hand, stale result, or invalid timestamp-matched camera pose cancels the grab. Touch remains an independent fallback.
4. Tap `Camera: Back` / `Camera: Front` to switch lenses. The front preview, hand overlay, object projection, and touch/hand rays use the same horizontally mirrored view transform. Switching lenses resets tracking and clears session objects because the two camera coordinate frames are not calibrated to each other.
5. The HUD reports the selected delegate, result FPS, detector-callback latency, frame-to-result time, input drops and result age. These are diagnostics, not evidence of acceptable end-to-end latency; continuous hand inference may increase CPU use, heat, or lag.

The hand gesture uses a palm-width-normalized image-space pinch to select the object, then uses the wrist landmark's Camera2 ray to translate it on the camera-facing map plane established at grab start. It is not a metric 3D hand position or physical-surface interaction; camera map scale and odometry quality still bound the result.

## Use the spatial agent

1. Open `Spatial agent · type or speak`. The deterministic local assistant is selected by default and needs no network or API key. Try “Place a cube”, “Move the cube left”, “List objects”, or “Remember that my workbench is near the window”.
2. Use the built-in keyboard, or tap `Voice input`; Android speech recognition is launched only after its privacy confirmation. `Voice replies` are off initially and require a separate consent because the selected Android recognizer or text-to-speech engine may use network processing.
3. Placement and camera-relative translation require a fresh `TRACKING` pose; all coordinates and sizes remain arbitrary map units. Touch and tracked-hand manipulation continue to work independently.
4. To use a remote model, open `Provider & privacy`, configure an HTTPS OpenAI-compatible `/chat/completions` endpoint and model, optionally enter a key, enable remote sharing, and explicitly check the context-consent box. Changing the endpoint clears that checkbox. TIP sends the task and recent action history, object IDs/names and map-space transforms, tracking confidence/state, coarse hand-tracking status, and local memory notes. A current camera pose is sent only when available and fresh. It never includes camera frames/video or raw hand landmarks. Review the provider's retention policy.
5. Model replies pass through TIP's strict versioned JSON action parser. Actions are validated, bounded, cancelled with the `Stop` control, and verified against a fresh local workspace observation. Destructive deletes/clear require an in-app approval. Model output cannot execute code or call arbitrary app APIs.

Agent notes are stored locally on this device; workspace objects and anchors remain session-only. Do not treat local notes as persistent spatial mapping or relocalization.

## Use voice navigation and virtual screens

Voice is now the primary interface; the touch/hand controls remain available in the `Move` mode and the `More` sheet, and the status pill (top centre) expands the full diagnostics block on tap.

1. **Tap to talk:** tap the mic orb and speak a command, for example "place a panel", "open a virtual calculator", or "play lo-fi beats on YouTube". The first use asks for microphone permission and a one-time voice consent (Android's recognizer may process audio over the network depending on the device; TIP records and stores no audio).
2. **Always-on "Hey TIP" (optional):** open `More` and turn on `"Hey TIP" wake word`. After a separate continuous-listening consent and microphone permission, a foreground service keeps TIP listening for the wake phrase — say "Hey TIP, open a virtual calculator" from any screen and TIP opens with the panel in view. A notification with **Stop** stays visible while listening is on. Turn it off in `More`; expect extra battery/network use while it runs.
3. **Virtual calculator:** "open a virtual calculator" places a calculator panel in the tracked scene (placement still needs `TRACKING`). Its keypad is fully interactive; move/resize/delete it by voice like any object, or hide it via `More` while you reposition it by touch.
4. **YouTube on a virtual screen:** "play <title> on YouTube" or "play <URL> on the virtual screen" opens a YouTube panel in the scene and plays there — the real YouTube app is never launched. Title queries use YouTube's search embed (falling back to YouTube mobile search inside the panel if the embed is rejected); URLs/video IDs embed directly. Saying a new "play …" reuses the existing YouTube panel instead of stacking new ones. Panels hide and pause automatically when tracking is lost.

See [docs/VOICE_NAVIGATION_PLAN.md](docs/VOICE_NAVIGATION_PLAN.md) for the approved design, its limits (screen-space anchored panels rather than GL textures; recognizer behaviour is OEM-dependent), and the explicitly unapproved future phases.

## Project structure

```text
core/       Pure Kotlin math, coordinate/time contracts, tracking state, workspace and tests
app/        Camera2, SensorManager, OpenCV visual odometry, OpenGL ES renderer, Android UI
docs/       Architecture, environment plan, integration contracts and validation worksheet
```

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/COORDINATE_SYSTEMS.md](docs/COORDINATE_SYSTEMS.md), [docs/INTEGRATIONS.md](docs/INTEGRATIONS.md), and [docs/TESTING.md](docs/TESTING.md).

## Validation status

This coding environment has no JDK/`java`, system Gradle, Android SDK/NDK, `adb`, emulator, or connected RMP2204, so its local `./gradlew test :app:assembleDebug` attempt stopped before Gradle started. GitHub Actions run `50232053652` for commit `f5b9f06` passed the JVM tests and assembled the debug APK. No APK installation, camera/sensor capability check, physical-device validation, or performance result is claimed. Use [docs/HARDWARE_VALIDATION.md](docs/HARDWARE_VALIDATION.md) and leave result fields blank until measured.

Public CRADEL and Project-Life/HandTrace sources were inspected read-only; no application source code from them was copied or modified. TIP uses its own workspace and coordinate contracts. Its optional MediaPipe model file is an attributed binary copy from Project-Life; the model's redistribution terms remain unverified, as documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
