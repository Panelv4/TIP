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

Camera2 color lease ──────────────> MediaPipe Hand Landmarker ──> image landmarks / pinch gate
                                                                  └─ timestamp-matched camera ray

Camera2 SurfaceTexture ────────────> OpenGL ES camera background + hand-skeleton overlay
estimated camera pose + runtime camera model K + viewport transform + workspace objects
                                   └─> OpenGL ES virtual scene (cube, panel, axes/grid)

Text task + structured observation ──> local rules OR consent-gated HTTPS provider
                                      └─ strict JSON parser → bounded agent policy/loop
                                          → local workspace commands → fresh verification

Calibrated viewport tap/drag/hand pinch ──> ray casting / plane intersection ──> versioned workspace commands
                                                                                └─> session-only anchors and objects
```

The analysis stream uses Camera2 `ImageReader` luma and timestamps; a separate `SurfaceTexture` output supplies the live background at the selected stream size. The one `ImageToViewTransform` maps unrotated Camera2 pixels through clockwise right-angle display rotation, center-crop, and optional final front-camera mirror. Projection and inverse touch/hand rays use that affine; the preview shader additionally composes the per-frame `SurfaceTexture` sampling matrix. The exact interaction between camera-buffer coordinates and that vendor-supplied matrix remains an explicit device-validation item—the affine tests alone cannot prove upright preview or SurfaceTexture registration. On API 28+ the camera correction mode is queried; TIP requests `OFF` when supported so pre-correction intrinsics and reordered Brown–Conrady coefficients match the analysis stream. When that cannot be done, TIP labels its focal-length/FOV model approximate. OpenGL mesh projection remains pinhole (no nonlinear lens warp). Image/IMU timestamps are treated as directly comparable only when Camera2 reports a realtime timestamp source.

## Pose and scale contract

- OpenCV camera coordinates: +X right, +Y down, +Z forward; pixel origin is the top-left of the Camera2 analysis image.
- TIP's temporary world frame is the first successfully initialized camera frame. Camera poses are camera-to-world transforms in a right-handed frame using the same camera-axis convention.
- The two-view baseline has unit magnitude by convention. This yields a locally consistent **arbitrary map scale**, not metres. V0.1 does not report metric translation.
- Gyroscope samples are integrated into a timestamped orientation prior and can assist rotation during degraded visual tracking. Accelerometer/linear-acceleration availability and samples are diagnosed, but acceleration is not yet fused into translation/scale. The implementation must therefore not be described as validated metric/tightly coupled VIO.
- Each anchor carries `tip.world.v1`, a creation timestamp, status/confidence and associated object IDs. Anchors are held in memory for the current process only; there is no persistence or robust/global relocalization.
- The last numeric position may remain in diagnostics, but the renderer refuses to draw virtual content when the sampled pose has invalid position or orientation. The HUD reports the current non-tracking state; a stale value is never treated as a successful pose update.

## Modules

### `core/`

- `math`: immutable vectors, normalized quaternions, rigid poses, affine image/view transform, calibrated camera projection/unprojection, and guarded forward ray/plane intersection.
- `tracking`: explicit state transitions and confidence/status types; timestamped pose history and gyro integration primitives.
- `workspace`: cube/panel object model, session anchor model, create/select/move/resize/group/delete/query command vocabulary, version and validation boundary.
- `agent`: provider-neutral action schema, strict bounded JSON parser, cancellation, policy/approval, repeat guards, local memory contract, and verify loop (no Android/network dependencies).
- `input`: provider-neutral hand frame/landmark contract (timestamp, frame metadata, per-landmark confidence, tracking status) and a palm-width-normalized pinch gate with hysteresis.
- `diagnostics`: rate counters and measured timing data; missing data stays missing rather than being represented as zero.

### `app/`

- `camera`: Camera2 lifecycle, runtime camera/stream/intrinsic/timestamp capability report, timestamped YUV luma delivery, and a lifecycle-managed downsampled hand-color frame lease converted away from the visual-odometry callback thread. Hand tracking is started by default; there is no user-facing standalone on/off toggle.
- `sensors`: runtime sensor inventory and timestamped gyro/accelerometer/linear-acceleration samples with accuracy.
- `tracking`: OpenCV ORB, Lowe-ratio descriptor filtering, RANSAC essential matrix/recoverPose initialization, triangulation, local landmark matching, PnP RANSAC, keyframes and state reporting. MediaPipe Hand Landmarker uses LIVE_STREAM mode, one hand, bounded input rate and one in-flight frame. There is no loop closure or place recognition.
- `render`: OpenGL ES external-camera texture plus calibrated 3D projection. World pose is sampled near the preview frame timestamp where possible; center/radius hit tests project session objects through the same camera matrix and viewport transform. The always-active hand skeleton uses the shared image-to-view affine.
- `agent`: local spatial-agent console, strict provider-neutral typed action contract, bounded local rule provider, and optional HTTPS OpenAI-compatible adapter. After separate consent, the remote adapter sends task/history text and structured workspace/tracking context, including coarse hand-tracking state and a fresh camera pose when available. Images/video/raw hand landmarks are excluded. Optional API credentials are encrypted at rest using Android Keystore.
- `ui`: camera-primary place/select workflow, touch drag on a camera-facing plane, default-on hand pinch-and-move, touch pinch scaling, twist rotation, discrete size/rotation actions, delete/clear/reinitialize, agent console, and tracking/performance diagnostics.

## Spatial workspace interaction

- `Place` + `Cube`/`Panel` sends a tap on empty camera-view space through the inverse image-to-view transform and calibrated pixel-to-ray model. The object is created one arbitrary map unit from the current camera along that ray, with an initial camera-facing orientation. Placement requires a valid current pose and explicit `TRACKING` state.
- `Select / move` hit-tests rendered object centers with a bounded screen-space radius. A selected object is highlighted. A single-finger drag intersects each calibrated camera ray with the plane through the object that faced the camera at drag start; the initial grab offset is retained so the object does not jump to the finger. Parallel/behind-camera intersections are rejected.
- A two-finger pinch applies a bounded uniform scale and finger twist applies rotation about the camera-facing world axis. Buttons provide small discrete resize/rotation steps; delete and clear use the same validated workspace command path. `Reinit` resets both the visual map and session objects.
- Default-on hand interaction draws MediaPipe's normalized image landmarks through the same crop/rotation/mirror affine as the preview. A palm-width-normalized thumb/index pinch selects a projected object; subsequent wrist-landmark rays use the camera pose nearest the hand capture timestamp and intersect the plane established at grab start. Tracking loss, weak landmarks, stale results, or an unavailable pose release the grab. No hand landmark `z` value is interpreted as metric depth. Touch remains available without a hand result.
- The Camera button switches between available back- and front-facing Camera2 devices. Front-facing preview, hand overlay, calibrated object projection, and touch/hand ray mapping share a horizontal mirror; IMU mounting uses the nominal front/rear optical-axis convention and still requires device validation. Switching lenses starts a fresh tracking map and clears session objects because the two camera coordinate frames are not calibrated to each other.
- These are direct manipulation operations on the current monocular map—not a surface detector or depth-based placement system. They cannot establish real-world distances, intersect physical surfaces, survive process restart, or compensate for visual-odometry drift. Verify viewpoint consistency and the manipulation behavior on hardware before treating the workflow as stable. Default-on hand inference may affect CPU/thermal load; no latency benefit or device performance is claimed.

## Thread ownership

- Camera open/configure/close is serialized on a camera handler thread.
- `ImageReader` luma callbacks run on one analysis thread; OpenCV state is owned by that thread. The lifecycle-managed color-frame conversion runs on a separate hand-frame handler, retaining at most one `Image` and returning a reusable bitmap lease after inference completes. The agent/provider runs on a separate single worker; Android dialogs are bridged back to the UI thread and network cancellation disconnects its in-flight HTTPS call.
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

## Spatial agent and provider boundary

- `SpatialAction` is a closed Kotlin vocabulary for placement, translation, resize, rotation, selection, deletion/clear, workspace query, user messages, local memory, questions, completion, and failure. `SpatialActionParser` accepts exactly one bounded version-1 JSON object; unknown/duplicate keys, prose, fences, trailing data, unsupported actions, invalid types, and out-of-range numbers are rejected.
- `SpatialAgent` owns the bounded observe → reason → validate/policy → act → verify loop. It enforces cancellation, a deadline/step/object limit, repeat-loop detection, explicit local-memory intent, remote-context consent, destructive-action approval, fresh pre-action observations, and post-action workspace verification. Provider data cannot run app code, shell, arbitrary URLs, or plugin APIs.
- The deterministic local rule provider is the default. The Android adapter can be explicitly configured for an HTTPS OpenAI-compatible `/chat/completions` endpoint. After explicit consent it transmits the task, recent action history, selected structured workspace/tracking state (including coarse hand-tracking status and a camera pose only when fresh), and local note memory. It does not upload camera images/video or raw hand landmarks. API keys are user-entered and stored encrypted with Android Keystore; credentials are not included in diagnostics.
- Consent and endpoint configuration are local settings. Changing the endpoint resets its sharing checkbox. Destructive actions require a one-time in-app approval; approval callback errors fail closed, the Android dialog expires after 60 seconds, and the run deadline is checked again before applying. The HTTPS request does not follow redirects, is checked against a 60-second total deadline, uses 10-second connect/15-second socket-read timeouts, caps request/response bodies at 96/256 KiB, and is disconnectable on cancellation.
- Agent notes persist in local app preferences. Camera map, anchors and virtual objects remain volatile; no cross-session map persistence, loop closure, or relocalization is implied.

## Extension boundaries

- Hand input: `HandTrackingProvider` emits timestamped landmarks with a declared coordinate frame and tracking metadata. The current MediaPipe adapter reports normalized, unrotated Camera2 image coordinates; it does not import Project-Life code or its stereo reconstruction. TIP's world frame remains authoritative.
- `WorkspaceCommand` remains an in-process versioned command contract. The model adapter does not expose a generic TIP HTTP/IPC command endpoint or accept executable code.
- Persistent maps and collaboration are future capabilities, not implicit properties of this session-only anchor store.

## Key limitations

This is an engineering prototype, not a production SLAM system. Monocular scale is arbitrary, inertial translation is not fused, map coverage is local, camera calibration/distortion varies by device, and movement/thermal limits are unknown until tested on RMP2204. See [ENGINEERING_PLAN.md](ENGINEERING_PLAN.md), [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md), and [TESTING.md](TESTING.md).
