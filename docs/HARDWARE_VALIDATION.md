# On-device validation worksheet

**Status: not run.** This workspace had no Android toolchain, `adb`, emulator, or RMP2204 connection. All result cells are intentionally blank; do not fill them from a synthetic or emulator run.

## Record the environment

| Field | Result |
|---|---|
| Device / model | realme Pad 2 / RMP2204 (requested target; not inspected here) |
| Android version / build | |
| TIP commit / APK SHA-256 | |
| JDK / Gradle / SDK Build Tools | |
| Camera ID / facing / sensor orientation | |
| Display / preview rotation / HAL rotate-and-crop mode | |
| Camera timestamp source | |
| Analysis stream size / achieved camera FPS | |
| Intrinsics source (calibrated or focal-length estimate) / lens correction mode | |
| Available gyro / accelerometer / linear-acceleration sensors and rates | |
| Available memory / thermal starting state | |

## Procedure

Use a well-lit, textured indoor room; avoid blank walls, moving screens, strong motion blur and direct sunlight. Keep the same camera stream and workspace for a run. Capture the displayed diagnostics throughout. Repeat each run at least three times and report each run separately. Hand tracking starts by default and has no standalone on/off toggle. Record the default-on path's end-to-end tracking/render FPS, OpenCV processing, CPU/thermal readings and hand callback timing separately; detector FPS alone is not evidence of acceptable end-to-end performance. If a compute-overhead comparison is needed, compare with a separate diagnostic baseline build that does not start the hand provider—do not add a product settings toggle.

1. **Camera framing / orientation:** record the HUD's sensor, display, preview and HAL rotate-and-crop values plus selected stream size. Check a rectangular object against its real shape; rotate the device through both landscape directions and verify the preview remains upright without requiring a manual camera rotation. Switch between back and front cameras; verify the front preview is mirrored and the hand overlay, object projection, touch rays, and wrist-driven hand movement remain aligned. Record any mismatch before continuing.
2. **Stationary and workspace interaction (60 s):** wait for `TRACKING`; place a cube and panel in different parts of the view. Confirm each becomes visible and selected, tap/select each, drag each a short distance, pinch and twist, then use button-based resize/rotation and delete one object. Record failed hit tests, unexpected jumps, state changes, FPS, pose jitter, timestamp delta, CPU/heap and loss events. Reinitialize and confirm the session objects clear.
3. **Horizontal / vertical translation (30 s each):** place at least one object, move 0.3–0.5 m slowly, then return to the marked start viewpoint. Record whether the pose changes and whether the object remains at the same scene location, tracking failures, and image-space error of the object relative to the live camera image at the returned viewpoint. The map's absolute scale is arbitrary in this version.
4. **Forward/back (30 s):** move toward and away from an object without rotating. Record the object's size/depth behavior, tracking state and return error.
5. **Rotation / tilt (30 s each):** rotate around yaw, pitch and roll axes at slow and moderate speeds. Check that the virtual projection follows the estimated viewpoint; note camera/IMU axis or rotation mismatch.
6. **Feature loss / recovery:** briefly point at a low-texture surface, occlude the lens, then return to the original textured scene. Verify visible `DEGRADED`/`LOST`/`RECOVERING` transitions; record time to regain valid inlier-backed position. A retained last pose while `LOST` is not a successful recovery.
7. **Camera interruption:** background/foreground the app, revoke/regrant camera permission if safe, and verify deterministic camera/session cleanup and restart.
8. **Extended run (20 min):** move naturally, place multiple objects, leave the app rendering. Record FPS, process memory, CPU, thermal state, crash/ANR, tracking-loss count and recovery time at 1-minute intervals.
9. **Default-on hand path (three 3-minute runs):** leave the product configuration unchanged; there is no `Hands` setting. Verify skeleton/coordinate alignment, pinch-to-grab, wrist-driven object translation, release, and cancellation on hand loss. Record tracking/render FPS, OpenCV processing, CPU/thermal, hand result rate, detector-callback latency, frame-to-result latency and dropped frames. Stop if hand analysis materially degrades tracking or thermal behavior. For compute-overhead comparisons only, use a separate diagnostic baseline build without hand-provider startup; do not add a user-facing on/off control.

## Acceptance evidence

For every run, preserve the raw device log and a screen recording if possible. Include camera frame timestamps, pose timestamp, state/confidence, feature count, RANSAC inliers, processing time, sensor availability/accuracy and any unknown timestamp-domain warning. Quantify anchor return error in pixels (median and p95 across at least 10 manually selected returns). Report camera, tracking and render FPS separately. Report map scale as **unknown/arbitrary** unless a separately calibrated scale procedure is implemented and validated.

| Test | Run 1 | Run 2 | Run 3 | Notes / evidence path |
|---|---:|---:|---:|---|
| Stationary tracking FPS / p95 processing time | | | | |
| Front/back camera switch / mirrored alignment | | | | |
| Placement / select hit-test / drag behavior | | | | |
| Touch pinch scale / twist rotation / toolbar actions | | | | |
| Default-on hand tracking FPS, CPU, thermal and frame-to-result timings | | | | |
| Hand skeleton alignment / pinch-grab / loss cancellation | | | | |
| Horizontal return error (px median / p95) | | | | |
| Vertical return error (px median / p95) | | | | |
| Forward/back behavior / return error | | | | |
| Rotation/tilt alignment | | | | |
| Feature-loss recovery time | | | | |
| Interruption recovery | | | | |
| 20-minute FPS / memory / thermal changes | | | | |
| Crashes / ANRs | | | | |

## Stop conditions

Do not claim spatially consistent placement if position is not valid, inlier counts are below the tracker gate, anchor reprojection exceeds the agreed tolerance, or the overlay is visibly misregistered. Do not claim metric position, stable SLAM, persistence, relocalization, or RMP2204 compatibility from a successful build alone.
