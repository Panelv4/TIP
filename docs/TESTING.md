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
- palm-width-normalized pinch hysteresis and invalid/tiny-hand rejection;
- strict versioned spatial-action JSON parsing and rejection of unknown fields, duplicates, executable-code actions, invalid ranges and trailing data;
- bounded spatial-agent behavior: local placement/manipulation, fresh pre-mutation observations, provider/run-deadline enforcement, remote-consent gating, destructive-action approval (including fail-closed callback errors), cancellation, repeat-loop protection, verified mutations and explicit local-memory intent.

Run with:

```bash
./gradlew test
```

The Android build and CI workflow also assemble the debug APK:

```bash
./gradlew :app:assembleDebug
```

**Execution status in the current coding environment:** tests and builds have not run. `./gradlew test :app:assembleDebug` was attempted, but the wrapper exits before Gradle starts because there is no `JAVA_HOME` and no `java` executable. No Kotlin compiler or Android SDK is installed, so there is no compiler-, APK-, or device-validation result to report. CI is configured to run the tests and build when a GitHub runner is available; a green CI build would still not be hardware validation.

## Spatial-agent acceptance checks

These checks are authored for manual validation; none has run on an Android device in this workspace.

1. Start with the local deterministic provider and verify that a workspace query, cube placement, selected-object translation, and an explicit local-memory request return bounded results. Placement/translation must refuse when tracking is not `TRACKING`, the camera pose is invalid, or camera/tracker observations are stale.
2. Ask to delete an object or clear the workspace. Confirm the object remains unchanged until the in-app approval is accepted; reject/dismiss/cancel the approval and verify no mutation occurs. Let the approval prompt expire after 60 seconds and confirm it fails closed. An approval callback failure must also fail closed.
3. Cancel a running task and verify the UI returns to an idle state. Check that repetitive unchanged provider actions terminate rather than spin, and that a success result is only reported after local workspace verification.
4. With no remote provider configured, verify the local assistant works without a key or network. Remote sharing should be disabled initially; endpoint changes must invalidate consent. If testing a configured endpoint, verify it uses HTTPS, review its retention policy, and confirm the request excludes camera images/video and raw hand landmarks. Live endpoint interoperability remains unverified until exercised against a compatible service.
5. Voice input and voice replies each require their own explicit privacy confirmation. Voice replies start off; stop/disable them during playback and verify TTS stops. Verify audio does not continue after the Activity pauses.

## Device diagnostic mode

The app itself is the on-device diagnostic mode. The HUD reports live Camera2 resolution/timestamp and lens-correction modes, calibration source, observed camera/tracking/render rates, feature/match/inlier counts, local point count, tracker state/confidence, pose validity, sensor availability/rate/accuracy, clock skew only when comparable, OpenCV processing time, CPU and process heap estimate. Default-on hand tracking also reports delegate, result rate, detector-callback and frame-to-result timings, dropped frames and result age. These are diagnostics; compare with a separate diagnostic baseline build if measuring hand-processing overhead, and do not add a standalone product toggle or infer end-to-end latency from detector FPS. The OpenGL view renders the camera background, initialized point cloud, axes/grid, cube and panel, with the live hand skeleton overlay.

Complete [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md) on the realme Pad 2 and retain raw logs/screen recordings. Do not infer achieved FPS, thermal stability, return error, device compatibility, or sensor rates from this repository, a CI runner, or synthetic tests.

## Spatial consistency experiment

1. Use a textured, static indoor scene and wait for `TRACKING` (not merely for the camera preview).
2. In `Place`, choose a cube/panel and tap empty camera-view space while the HUD reports `TRACKING`. Note that its range and dimensions are in arbitrary map units.
3. In `Select / move`, tap a rendered object, drag it, pinch to resize, twist to rotate, then exercise the discrete buttons and delete. Verify the selection indicator and anchor/object state; these checks validate interaction behavior, not the tracker.
4. Translate the tablet left/right and forward/back, then return to a marked starting view. Confirm the camera pose changes and compare the anchor's image position/size at each view. Record pixel return error and state/confidence throughout.
5. Rotate/tilt; verify the attitude and rendered view update together. Repeat at the center and near the image edge to expose camera-intrinsic/distortion mismatch.
6. Induce feature loss and verify state changes to `DEGRADED`/`LOST`, virtual content is hidden while position is invalid, and `RECOVERING`/`TRACKING` occurs only after map-supported PnP inliers return.

A cube appearing once is not evidence of spatial tracking. Passing the procedure requires a measured camera-motion/pose/render relationship, bounded return error, explicit recovery evidence, and a documented device/build configuration. No such physical run has been performed in this environment.
