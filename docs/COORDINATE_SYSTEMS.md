# Coordinate systems and time in TIP V0.1

Coordinate mistakes can look plausible. Every transform below is named; anything not measured from hardware is labeled as an assumption.

## Camera image and optical frame

- Camera2 analysis pixels are the unrotated `ImageReader` luma image, origin at top-left, +u right, +v down.
- OpenCV optical coordinates are +X right, +Y down, +Z forward. When Camera2 supports and TIP requests distortion correction `OFF`, the crop is selected in the pre-correction active-array frame and the calibrated intrinsics are scaled into the luma output. Otherwise TIP avoids applying pre-correction calibration to a possibly corrected YUV image and uses an explicitly approximate focal-length/FOV model.
- For the uncorrected path, Android distortion coefficients `[k1,k2,k3,k4,k5]` are converted to OpenCV order `[k1,k2,p1,p2,k3]`; OpenCV uses that model in its essential-matrix/PnP path. Pixel-to-ray unprojection inverts the same Brown–Conrady model.
- Preview, touch, calibrated projection and the default-on MediaPipe hand overlay/rays share one `ImageToViewTransform`: rotate raw-buffer pixels by Camera2's sensor/display relative rotation, then uniformly scale and center-crop to the viewport; front-camera mirroring is applied consistently at the view edge. Touch and hand input apply the inverse transform. The hand bitmap is derived from the same unrotated YUV image; normalized landmarks are expanded to raw-image pixels before mapping. The preview shader additionally composes Camera2's per-frame `SurfaceTexture` matrix, whose device-specific interaction with this affine still needs physical validation. On API 31+, TIP requests HAL rotate-and-crop `NONE` when supported; the live HUD exposes sensor/display/preview rotations and the requested HAL mode (not a capture-result-verified mode).
- Camera output selection balances aspect fit against a preferred 640×480-class pixel area. It must not choose a tiny exact-aspect stream (for example 160×96) when a useful higher-resolution mode is offered, because the preview is enlarged to the display and visual odometry also loses feature detail.
- The OpenGL overlay projection is pinhole and does not apply a nonlinear lens-distortion warp to the rendered mesh. With HAL correction `OFF`, tracking/touch rays use the calibration distortion model but rendered geometry can still misalign near image edges; this must be measured and is a known limitation. If TIP cannot safely use calibrated intrinsics for the active correction mode, the focal-length estimate or centered-FOV fallback is visibly labeled approximate.

## TIP session world

- The first frame of the accepted two-view initialization is the temporary world origin and has identity camera pose.
- `RigidPose.orientation` maps camera-local vectors into TIP world. `RigidPose.position` is the camera center in TIP world.
- OpenCV `recoverPose` returns `X_current = R * X_previous + t`. The camera-to-world rotation is `Rᵀ`; the current camera center in the previous-camera frame is `-Rᵀt`.
- Two-view monocular geometry fixes the baseline direction and orientation but not its magnitude. TIP assigns the initial baseline one **arbitrary map unit**. PnP positions, object sizes and distances are in that same arbitrary scale. They are not metres, centimetres, or a reliable physical measurement.
- Workspace objects and anchors use `tip.world.v1`. Anchors are volatile and valid only while the local map that established this frame is alive. There is no save/load or recovery across app restarts.
- Hand Landmarker results use `tip.camera.image.v1`: normalized x-right/y-down values for the unrotated Camera2 image. Model-relative `z` is retained as optional metadata but never interpreted as metric depth. The UI maps the pinch point to a camera ray for object selection, then maps the wrist point to a camera ray for movement; both use the hand capture timestamp's nearest valid TIP pose (at most 120 ms away) and the grab plane established at grab start. This is single-camera, arbitrary-map-scale interaction, not stereo reconstruction.
- For front-facing Camera2, the shared image-to-view affine mirrors horizontally after sensor/display rotation and center-crop. That same mirrored affine is used for camera background sampling, landmark overlay, calibrated projection, inverse touch mapping, and hand rays; raw tracking pixels and camera intrinsics remain unmirrored.

## Android device / camera / IMU relation

- SensorManager gyroscope readings are expressed in the Android device coordinate frame and timestamped in nanoseconds. The app integrates the gyro with a bounded interpolation history.
- A provisional `deviceFromCamera` mount transform uses Camera2 `SENSOR_ORIENTATION` and lens facing: the rear-camera optical axes are flipped relative to the device frame while the nominal front-camera axes are not. It is not a factory extrinsic calibration. Real-device tests must confirm yaw, pitch and roll signs for both lenses.
- Gyro orientation is used as a short-term orientation prior only when Camera2 reports `SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME` and an IMU sample brackets/is close to the frame. On unknown clock domains, TIP does not compute a skew or fuse a timestamp-misaligned orientation.
- Accelerometer, linear-acceleration and gravity sensor availability/samples are collected for diagnostics; V0.1 does **not** integrate them into translation or estimate metric scale. Gyroscope integration alone cannot recover translational position.

## Time

- Camera2 image and SurfaceTexture timestamps identify camera frames. Sensor event timestamps identify sensor samples.
- Camera frames and sensor samples are compared directly only for the Camera2 `REALTIME` timestamp source. For an unknown camera clock, diagnostics show no computed skew rather than inventing an offset.
- Pose history is keyed by camera capture timestamp. The renderer samples the nearest pose to the SurfaceTexture timestamp and avoids interpolation across invalid poses or large gaps.
