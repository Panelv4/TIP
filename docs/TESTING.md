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

The app itself is the on-device diagnostic mode. The HUD reports live Camera2 resolution/timestamp and lens-correction modes, calibration source, observed camera/tracking/render rates, feature/match/inlier counts, local point count, tracker state/confidence, pose validity, sensor availability/rate/accuracy, clock skew only when comparable, OpenCV processing time, CPU and process heap estimate. When enabled, the hand path also reports delegate, result rate, detector-callback and frame-to-result timings, dropped frames and result age. These values are diagnostics; measure hands-off versus hands-on runs rather than assuming the model reduces latency. The OpenGL view renders the camera background, initialized point cloud, axes/grid, cube and panel, with an optional hand skeleton overlay.

Complete [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md) on the realme Pad 2 and retain raw logs/screen recordings. Do not infer achieved FPS, thermal stability, return error, device compatibility, or sensor rates from this repository, a CI runner, or synthetic tests.

## Spatial consistency experiment

1. Use a textured, static indoor scene and wait for `TRACKING` (not merely for the camera preview).
2. In `Place`, choose a cube/panel and tap empty camera-view space while the HUD reports `TRACKING`. Note that its range and dimensions are in arbitrary map units.
3. In `Select / move`, tap a rendered object, drag it, pinch to resize, twist to rotate, then exercise the discrete buttons and delete. Verify the selection indicator and anchor/object state; these checks validate interaction behavior, not the tracker.
4. Translate the tablet left/right and forward/back, then return to a marked starting view. Confirm the camera pose changes and compare the anchor's image position/size at each view. Record pixel return error and state/confidence throughout.
5. Rotate/tilt; verify the attitude and rendered view update together. Repeat at the center and near the image edge to expose camera-intrinsic/distortion mismatch.
6. Induce feature loss and verify state changes to `DEGRADED`/`LOST`, virtual content is hidden while position is invalid, and `RECOVERING`/`TRACKING` occurs only after map-supported PnP inliers return.

A cube appearing once is not evidence of spatial tracking. Passing the procedure requires a measured camera-motion/pose/render relationship, bounded return error, explicit recovery evidence, and a documented device/build configuration. No such physical run has been performed in this environment.
