# TIP V0.1 architecture

TIP is an independent Android spatial-computing application. The dependency direction is intentionally one-way:

```text
:core  (pure Kotlin/JVM: coordinate math, poses, state, anchors, workspace contracts)
  ↑
:app   (Camera2, SensorManager, OpenCV adapter, OpenGL ES, Android UI)
```

Neither CRADEL nor Project-Life/HandTrace is a build dependency, runtime requirement, protocol assumption, or source-code dependency.

## Runtime data flow

```text
Camera2 YUV frame + capture timestamp ─┬─> OpenCV ORB feature extraction
                                       │    ├─ two-view essential-matrix initialization
SensorManager gyro / accel timestamps ─┘    ├─ triangulated local landmark set
                                            ├─ local-map PnP + RANSAC pose updates
                                            └─ confidence / failure-state machine

Camera2 SurfaceTexture ──> OpenGL ES camera background
estimated camera pose + runtime camera model K + viewport transform + workspace objects
                       └─> OpenGL ES virtual scene (cube, panel, axes/grid)

Touch input ──> versioned workspace commands ──> session-only anchors and objects
```

The analysis stream uses Camera2 `ImageReader` luma and timestamps; a separate `SurfaceTexture` output supplies the live background. Image and preview dimensions are selected from the runtime stream map. On API 28+ the camera correction mode is queried; TIP requests `OFF` when supported so pre-correction intrinsics and reordered Brown–Conrady coefficients match the analysis stream. When that cannot be done, TIP avoids claiming calibrated K and uses a labeled approximate focal-length/FOV model. The OpenGL mesh projection remains pinhole (no nonlinear lens warp). Preview and scene use the same image-to-view affine. Image/IMU timestamps are treated as directly comparable only when Camera2 reports a realtime timestamp source.

## Pose and scale contract

- OpenCV camera coordinates: +X right, +Y down, +Z forward; pixel origin is the top-left of the Camera2 analysis image.
- TIP's temporary world frame is the first successfully initialized camera frame. Camera poses are camera-to-world transforms in a right-handed frame using the same camera-axis convention.
- The two-view baseline has unit magnitude by convention. This yields a locally consistent **arbitrary map scale**, not metres. V0.1 does not report metric translation.
- Gyroscope samples are integrated into a timestamped orientation prior and can assist rotation during degraded visual tracking. Accelerometer/linear-acceleration availability and samples are diagnosed, but acceleration is not yet fused into translation/scale. The implementation must therefore not be described as validated metric/tightly coupled VIO.
- Each anchor carries `tip.world.v1`, a creation timestamp, status/confidence and associated object IDs. Anchors are held in memory for the current process only; there is no persistence or robust/global relocalization.
- The last numeric position may remain in diagnostics, but the renderer refuses to draw virtual content when the sampled pose has invalid position or orientation. The HUD reports the current non-tracking state; a stale value is never treated as a successful pose update.

## Modules

### `core/`

- `math`: immutable vectors, normalized quaternions, rigid poses, affine image/view transform, calibrated camera projection/unprojection.
- `tracking`: explicit state transitions and confidence/status types; timestamped pose history and gyro integration primitives.
- `workspace`: cube/panel object model, session anchor model, create/select/move/resize/group/query command vocabulary, version and validation boundary.
- `input`: provider-neutral hand frame/landmark contract (timestamp, frame metadata, per-landmark confidence, tracking status). No provider is bundled in V0.1.
- `diagnostics`: rate counters and measured timing data; missing data stays missing rather than being represented as zero.

### `app/`

- `camera`: Camera2 lifecycle, runtime camera/stream/intrinsic/timestamp capability report, timestamped YUV luma delivery.
- `sensors`: runtime sensor inventory and timestamped gyro/accelerometer/linear-acceleration samples with accuracy.
- `tracking`: OpenCV ORB, Lowe-ratio descriptor filtering, RANSAC essential matrix/recoverPose initialization, triangulation, local landmark matching, PnP RANSAC, keyframes and state reporting. There is no loop closure or place recognition.
- `render`: OpenGL ES external-camera texture plus calibrated 3D projection. World pose is sampled near the preview frame timestamp where possible.
- `ui`: camera view, place cube/panel, clear/reinitialize, and compact tracking/performance diagnostics.

## Thread ownership

- Camera open/configure/close is serialized on a camera handler thread.
- `ImageReader` callbacks run on one analysis thread; OpenCV state is owned by that thread.
- Sensor callbacks update a synchronized bounded timestamp timeline.
- OpenGL object mutation occurs through immutable snapshots / `queueEvent`; the renderer never calls Camera2 or SensorManager.
- Activity pause/permission denial closes Camera2 resources; renderer and tracking state are reset on reinitialization.

## Failure and recovery

- `INITIALIZING`: accumulating valid image/features and establishing two-view geometry.
- `TRACKING`: a sufficiently supported local-map pose passed PnP/RANSAC gates. The displayed confidence is a support heuristic from inlier ratio/count, not a calibrated probability or covariance.
- `DEGRADED`: weak visual feature/inlier support. Calibration source and timestamp-domain uncertainty are reported separately and do not independently trigger this state.
- `LOST`: no valid position solution; position confidence is zero/invalid, and the UI says so. Rotation may continue from the gyro prior, but this is not a valid 6DoF spatial update.
- `RECOVERING`: map-supported pose has returned but has not yet met the consecutive-success gate.

There is no “freeze and call it stable” path. Recovery does not claim relocalization; it is successful only while the current local landmark map supports new poses.

## Extension boundaries

- Hand input: `HandTrackingProvider` emits timestamped landmarks with a declared coordinate frame and tracking metadata. A future HandTrace adapter would perform an explicit frame transform; TIP's world frame remains authoritative.
- Agent operations: `WorkspaceCommand` is an agent-neutral, versioned command model. V0.1 exposes no network endpoint and integrates no agent. A future adapter must validate IDs, bounds, units/scale status and permissions before applying commands.
- Persistent maps and collaboration are future capabilities, not implicit properties of this session-only anchor store.

## Key limitations

This is an engineering prototype, not a production SLAM system. Monocular scale is arbitrary, inertial translation is not fused, map coverage is local, camera calibration/distortion varies by device, and movement/thermal limits are unknown until tested on RMP2204. See [ENGINEERING_PLAN.md](ENGINEERING_PLAN.md), [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md), and [TESTING.md](TESTING.md).
