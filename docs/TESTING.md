# TIP tests and validation

## Automated tests

The Android-free `:core` module has JUnit tests for:

- quaternion composition, vector rotation, matrix conversion and rigid-pose round trips;
- camera projection/unprojection with and without Brown–Conrady distortion;
- image/view rotation, center-crop, horizontal mirroring and inverse touch mapping;
- calibrated OpenGL projection plus camera-view matrix agreement with the pixel transform across four rotations and a translated viewpoint;
- gyro integration, interpolation, out-of-order timestamp rejection and long-gap handling;
- camera/sensor clock-domain checks (unknown clock means no fabricated skew);
- pose-history interpolation and invalid-pose propagation;
- tracking-state loss/recovery transitions;
- forward ray/plane intersection math, including parallel and behind-camera rejection;
- workspace create/move/resize/group/select/delete/clear, anchor associations and invalid command rejection;
- declarative app spec validation, capability denials/resume, verified hit targets/focus, calculator actions, secure-state redaction, lifecycle recovery, file-store round trips/corruption rejection, and metadata-only audit entries;
- bounded arithmetic parsing and focus-bound keyboard modifiers/editing/destination changes;
- observed-timestamp FPS calculation;
- palm-width-normalized pinch hysteresis and invalid/tiny-hand rejection.

Run with:

```bash
./gradlew test
```

The Android build and CI workflow also assemble the debug APK:

```bash
./gradlew :app:assembleDebug
```

**Execution status in the current coding environment:** not run. There is no JDK, Gradle installation, Android SDK, or network path to the Gradle distribution in this workspace, so source has not been compiler- or device-verified here. CI is configured to run the tests and build when a GitHub runner is available; a green CI build would still not be hardware validation.

## Device diagnostic mode

The app itself is the on-device diagnostic mode. The HUD reports live Camera2 resolution/timestamp and lens-correction modes, calibration source, observed camera/tracking/render rates, feature/match/inlier counts, local point count, tracker state/confidence, pose validity, sensor availability/rate/accuracy, clock skew only when comparable, OpenCV processing time, CPU and process heap estimate. The default-on hand path also reports delegate, result rate, detector-callback and frame-to-result timings, dropped frames and result age. These values are diagnostics, not evidence of tracking accuracy or low latency; measure the observed impact on CPU, thermal state and render/tracking rates. The OpenGL view renders the camera background, initialized point cloud, axes/grid, cube and panel, plus Canvas-rasterized declarative app surfaces; the tracked hand skeleton/pinch cursor is overlaid on the camera view. The optional TIP system IME itself currently has no dedicated diagnostic panel or device test result.

Complete [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md) on the realme Pad 2 and retain raw logs/screen recordings. Do not infer achieved FPS, thermal stability, return error, device compatibility, or sensor rates from this repository, a CI runner, or synthetic tests.

## Spatial consistency experiment

1. Use a textured, static indoor scene and wait for `TRACKING` (not merely for the camera preview).
2. In `Place`, choose a cube/panel and tap or pinch empty camera-view space while the HUD reports `TRACKING`. Verify the hand-created object follows the pinch ray, then move it with the wrist while keeping the pinch held. Note that range and dimensions are in arbitrary map units.
3. In `Select / move`, tap or pinch a rendered object, then drag with touch or move the wrist while pinched. Verify app-surface hit tests and controls still take priority over empty-space placement, then test touch pinch-resize, twist, discrete buttons and delete. These checks validate interaction behavior, not the tracker.
4. Translate the tablet left/right and forward/back, then return to a marked starting view. Confirm the camera pose changes and compare the anchor's image position/size at each view. Record pixel return error and state/confidence throughout.
5. Rotate/tilt; verify the attitude and rendered view update together. Repeat at the center and near the image edge to expose camera-intrinsic/distortion mismatch.
6. Induce feature loss and verify state changes to `DEGRADED`/`LOST`, virtual content is hidden while position is invalid, and `RECOVERING`/`TRACKING` occurs only after map-supported PnP inliers return.

A cube appearing once is not evidence of spatial tracking. Passing the procedure requires a measured camera-motion/pose/render relationship, bounded return error, explicit recovery evidence, and a documented device/build configuration. No such physical run has been performed in this environment.

## App runtime and keyboard experiments

1. Create a calculator while tracking is valid. Tap each spatial key and verify its state/result; test parentheses, divide-by-zero, clear and backspace.
2. Press the toolbar `Keyboard`, choose the expression field, enter a sample calculation, use backspace, and press `Done`. Verify only that focused spatial field changes and the field loses focus afterward.
3. Tap a field/control outside the app and verify it does not receive the event. Drag the calculator and pinch-resize it; check bounds/aspect and ensure no GL-thread crash or visible texture lag.
4. Suspend/resume/terminate. Force-stop and relaunch TIP, open a saved instance, and verify it restores suspended with state but requires re-placement. Confirm `Close App` removes it.
5. Enable/select TIP Keyboard from Android system settings. In a standard text editor, test letters, shift/caps, numeric mode, backspace and Enter/IME actions. Verify the destination label follows the Android-focused editor and that the service reports unavailable for an editor without a standard text connection.
6. In password and visible-password fields, verify secure status is shown and no suggestions/clipboard path appears. Check that typed values are not present in TIP's audit file or app-state file.
7. Repeat app controls with touch and default-on hand pinch-to-place/grab, noting device, Android build, input method selection, lighting, measured hit errors, frame/interaction latency, and any privacy/security issue.

This procedure is pending on real hardware. Automated core tests do not validate Android `InputConnection`, service registration, touch mapping, GPU texture upload, accessibility interaction, or hand recognition.
