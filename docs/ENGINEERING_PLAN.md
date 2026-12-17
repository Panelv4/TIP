# TIP V0.1 — engineering plan and environment assessment

Date: 2026-12-15 (UTC)

## Repository and environment inspection

- TIP was an otherwise empty repository at `001bf44` (`README.md` only); work is on `arena/4c1bde4c-tip`.
- This checkout has no JDK, Gradle, Android SDK/NDK, `adb`, emulator, or connected Android device. `ANDROID_HOME`/`ANDROID_SDK_ROOT` are unset. Python is present, but OpenCV Python bindings are not.
- Consequently, this environment cannot compile the Android project, build/install an APK, inspect the RMP2204 camera/sensor inventory, or report real-device performance. No hardware properties or performance numbers are assumed below.
- Public source was accessible and inspected read-only. CRADEL `Panelv4/CRADEL` at `5f94fd4` describes an Android Accessibility-based agent and its Android README says “No server. No exposed API.” Its Kotlin `Action` model is internal to its app; TIP therefore defines its own versioned, agent-neutral workspace command contract and adds no CRADEL dependency or adapter. Project-Life `Panelv4/Project-Life` at `d54b7c9` is HandTrace v0.4.0: a two-device, calibrated stereo hand-capture project. Its coordinate-system docs explicitly distinguish camera and stereo-world frames and use calibrated metric scale. TIP will not assume that HandTrace's frame or units match TIP's; the provider boundary includes timestamps, frame metadata, confidence and tracking status. Neither repository was modified.

## Highest-risk assumptions (ordered)

1. **Camera data and intrinsics.** RMP2204's runtime camera ID, stream combinations, crop behavior, lens calibration, distortion and timestamp source are unknown here. Camera2 capabilities must be queried on-device. The app uses pre-correction intrinsics only when the HAL supports a requested distortion-correction-off path; otherwise it labels its focal-length/FOV model as approximate.
2. **Monocular scale and map quality.** Essential-matrix initialization and triangulation establish a map only up to an arbitrary scale. Local PnP can keep that scale internally consistent; it does not make it metric. V0.1 has no loop closure or persistent map; recovery is limited to matching the current in-memory local map and is not a robust/global relocalization capability.
3. **VIO completeness.** The initial implementation uses ORB/essential-matrix initialization and local-map PnP for visual translation, plus gyro samples as an orientation prior / recovery aid. Accelerometer and linear-acceleration samples are reported and timestamped, but are not yet fused to estimate metric translation. This is a visual-odometry prototype with inertial orientation support—not a validated tightly coupled, metric-scale VIO system.
4. **Camera/IMU synchronization and axes.** Camera timestamp source varies by camera. Sensor and image timestamps are compared only when they share a known monotonic domain; unknown-domain alignment is marked uncertain. Camera mounting/display transforms must be checked on the tablet.
5. **Overlay registration and sustained throughput.** The render path uses the selected camera intrinsics and the same image-to-viewport transform for video and virtual geometry. Actual alignment, thermal behavior, dropped frames and 30 FPS performance require physical-device tests.

## Architecture / experiment plan

1. Keep `core/` Android-free: coordinate math, camera projection, pose/timestamp primitives, tracking-state transitions, session-only anchors, workspace objects/commands, diagnostics, and testable future hand/agent contracts.
2. Keep `app/` as the Android adapter: Camera2 + `ImageReader`, runtime `SensorManager` inventory and timestamped samples, OpenCV ORB/essential/PnP front end, an OpenGL ES camera/scene renderer, and a restrained diagnostics/touch UI.
3. Establish camera pose from a two-view monocular initialization; triangulate inlier landmarks; use local-map PnP and keyframes for subsequent pose updates. Reject weak matches, RANSAC outliers, invalid cheirality and poor reprojection. Surface `INITIALIZING`, `TRACKING`, `DEGRADED`, `LOST`, and `RECOVERING`; never label an unobserved position as tracked.
4. Use the earlier frame of the first successfully accepted two-view pair as the temporary world origin. World units are explicitly **arbitrary map units** until a validated scale source exists. Anchors are in-memory for one run only.
5. Start with a camera-plus-gyro experiment and diagnostics, then validate camera-only translation/rotation, anchor reprojection, tracking loss/recovery, sensor timing and extended thermal behavior using the checklist in `HARDWARE_VALIDATION.md`.

## V0.1 implementation boundary

Included in this branch: Android project/build structure; pure Kotlin spatial math and contracts with unit tests; Camera2 capability reporting and frame capture; sensor inventory/timestamps; OpenCV-based monocular visual-odometry path; gyro orientation timeline; camera-background/virtual-object OpenGL ES path; a place/select/direct-manipulation workflow for session-only cubes and panels (ray placement, calibrated screen hit testing, camera-facing-plane dragging, pinch scale, twist rotation, delete/clear); live tracking/performance diagnostics; reproducible test procedures and architecture/dependency documentation. The workflow is implemented in source but still requires build/device validation before it can be considered usable or spatially accurate.

Not claimed complete: physical-device build/install/validation; metric-scale 6DoF VIO; robust long-term SLAM; persistent mapping/relocalization; hand tracking; external agent connectivity; production readiness. These are explicit follow-up gates rather than silently simulated behavior.

## Build/test gates when a suitable machine is available

1. Install JDK 17 and Android SDK Platform/Build Tools 35; set `ANDROID_HOME`.
2. Run `./gradlew test :app:assembleDebug` and record the exact output/tool versions.
3. Install the APK on an RMP2204 (`adb install -r app/build/outputs/apk/debug/app-debug.apk`), grant camera permission, and record the runtime camera/sensor capability report.
4. Complete all motions in `HARDWARE_VALIDATION.md`; attach raw diagnostics/logs and report mean/p95 frame/tracking/render rates, lost/recovery counts, thermal behavior and measured return-to-view reprojection error. Do not substitute emulator or synthetic results for this gate.
