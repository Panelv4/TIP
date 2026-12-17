# TIP architecture (spatial engine V0.1, app runtime prototype)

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

Default-on Camera2 color lease ──> MediaPipe Hand Landmarker ──> image landmarks / pinch gate
                                                              └─ timestamp-matched camera ray

Camera2 SurfaceTexture ──> OpenGL ES camera background + default-on hand-skeleton overlay
estimated camera pose + runtime camera model K + viewport transform + workspace objects
                       └─> OpenGL ES virtual scene (cube, panel, axes/grid)

Calibrated viewport tap/drag ──> ray casting / plane intersection ──> versioned workspace commands
                                                          └─> session-only anchors and objects

Declarative SpatialAppSpec ──> validation + capability gate ──> app instances / bounded local actions
                                            │                       ├─> private app-state store
Touch / hand / local keyboard ──> focus + target verification ──────└─> bounded audit log
Spatial app component tree ──> Android Canvas bitmap ──> GL texture on a 3D TIP surface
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

- `math`: immutable vectors, normalized quaternions, rigid poses, affine image/view transform, calibrated camera projection/unprojection, and guarded forward ray/plane intersection.
- `tracking`: explicit state transitions and confidence/status types; timestamped pose history and gyro integration primitives.
- `workspace`: cube/panel object model, session anchor model, create/select/move/resize/group/delete/query command vocabulary, version and validation boundary.
- `input`: provider-neutral hand frame/landmark contract (timestamp, frame metadata, per-landmark confidence, tracking status) and a palm-width-normalized pinch gate with hysteresis.
- `apps`: versioned declarative app specs, validated 2D component bounds, a whitelist of local state actions, a bounded arithmetic evaluator, capability gates, focus-verified input events, lifecycle handling, persistent app state, a bounded audit store, and a local focus-bound keyboard controller.
- `diagnostics`: rate counters and measured timing data; missing data stays missing rather than being represented as zero.

### `app/`

- `camera`: Camera2 lifecycle, runtime camera/stream/intrinsic/timestamp capability report, timestamped YUV luma delivery, and an opt-in hand-color frame lease converted away from the visual-odometry callback thread.
- `sensors`: runtime sensor inventory and timestamped gyro/accelerometer/linear-acceleration samples with accuracy.
- `tracking`: OpenCV ORB, Lowe-ratio descriptor filtering, RANSAC essential matrix/recoverPose initialization, triangulation, local landmark matching, PnP RANSAC, keyframes and state reporting. The default-on MediaPipe Hand Landmarker adapter uses LIVE_STREAM mode, one hand, bounded input rate and one in-flight frame. There is no loop closure or place recognition.
- `render`: OpenGL ES external-camera texture plus calibrated 3D projection. World pose is sampled near the preview frame timestamp where possible; center/radius hit tests project session objects through the same camera matrix and viewport transform. Declarative spatial apps are rasterized from Android Canvas controls to a texture and drawn on world-space quads; app specs do not contain OpenGL code. The hand skeleton uses the matching image-to-view transform.
- `ui`: place/select workflow, touch drag on a camera-facing plane, default-on hand pinch-to-place/grab, touch pinch scaling, twist rotation, discrete size/rotation actions, delete/clear/reinitialize, and tracking/performance diagnostics. It can create, open, suspend, resize, move, and terminate spatial app instances; hand pinches activate controls or move surfaces.
- `input`: optional `InputMethodService` keyboard for Android's current focused editor plus the core local keyboard routing contract. The OS service is not an arbitrary cross-app injector and is not yet bridged to TIP's custom in-scene text fields.

## Spatial workspace interaction

- `Place` + `Cube`/`Panel` sends a tap on empty camera-view space through the inverse image-to-view transform and calibrated pixel-to-ray model. The object is created one arbitrary map unit from the current camera along that ray, with an initial camera-facing orientation. Placement requires a valid current pose and explicit `TRACKING` state.
- `Select / move` hit-tests rendered object centers with a bounded screen-space radius. A selected object is highlighted. A single-finger drag intersects each calibrated camera ray with the plane through the object that faced the camera at drag start; the initial grab offset is retained so the object does not jump to the finger. Parallel/behind-camera intersections are rejected.
- A two-finger pinch applies a bounded uniform scale and finger twist applies rotation about the camera-facing world axis. Buttons provide small discrete resize/rotation steps; delete and clear use the same validated workspace command path. `Reinit` resets both the visual map and session objects.
- Hand interaction starts automatically after Camera2 is configured for each resumed MainActivity session. It draws MediaPipe's normalized image landmarks through the same crop/rotation/mirror affine as the preview and marks the thumb/index pinch point. In `Place`, pinching empty space creates the selected object at that camera ray; holding the pinch supports wrist-driven movement. Existing object/app hit tests take priority for grab/activate. Wrist-landmark rays use the camera pose nearest the hand capture timestamp and intersect the plane established at grab start. Tracking loss, weak landmarks, stale results, or an unavailable pose release the grab. No hand landmark `z` value is interpreted as metric depth.
- The Camera button switches between available back- and front-facing Camera2 devices. Front-facing preview, hand overlay, calibrated object projection, and touch/hand ray mapping share a horizontal mirror; IMU mounting uses the nominal front/rear optical-axis convention and still requires device validation. Switching lenses starts a fresh tracking map and clears session objects because the two camera coordinate frames are not calibrated to each other.
- These are direct manipulation operations on the current monocular map—not a surface detector or depth-based placement system. They cannot establish real-world distances, intersect physical surfaces, survive process restart, or compensate for visual-odometry drift. Verify viewpoint consistency and the manipulation behavior on hardware before treating the workflow as stable. The default-on hand detector adds compute work and may affect CPU/thermal load; its effect on lag and tracking quality must be measured rather than assumed.

## Declarative spatial application runtime (prototype)

- `SpatialAppSpec` is a data-only, versioned description: stable app ID, dimensions, declared capabilities, initial string state, and bounded normalized components (`TEXT`, `BUTTON`, `TEXT_FIELD`). The current action whitelist is limited to setting/appending/clearing text, deleting the last character, and evaluating bounded arithmetic. Specs cannot contain Kotlin/Java callbacks, scripts, network URLs, or shaders; the renderer turns controls into Android Canvas bitmaps and OpenGL ES draws those bitmaps as textured spatial panels.
- `SpatialAppSpecValidator` bounds surface dimensions/aspect, component/state counts, strings, IDs, and action references; the runtime and file store cap the registry at 16 instances. Runtime activation rechecks app lifecycle, declared/authorized capability, accepted input source, hit coordinates, and the expected component ID. Text edits additionally require the same active instance and focused text field. Hand and touch are supported for controls; the local keyboard controller manages shift/caps, character input, backspace, enter, and explicit focus destinations. MainActivity exposes a calculator-oriented toolbar keyboard that binds to a verified spatial text field, separate from the Android system IME. Canvas texture edges are capped at 1024 pixels to bound GPU memory.
- The calculator is an example functional app: its spatial number/operator keys update its state and the bounded parser evaluates expressions. This demonstrates that a control invokes a real handler; it is not an AI-generated OpenGL object. Arbitrary agent-created specs can use the same whitelist, but there is not yet a natural-language spec generator, dynamic executable plug-in system, or agent transport.
- App specs and non-secure state are stored in versioned binary files under Android's private `filesDir`; a separate bounded audit file records decisions without field values. This is app-sandbox storage, not encryption. Secure field values are blanked in the initial spec and persisted state, masked by the renderer, and omitted from audit details. On process restart app instances restore suspended (or permission-required), with focus and spatial placement cleared. Placement is intentionally session-local because TIP's visual map is not persistent; saved apps require explicit resume/re-placement after restart. `Close App` removes the stored instance.
- The Android host currently grants only safe local capabilities (`LOCAL_UI`, `LOCAL_STATE`, `LOCAL_TEXT_INPUT`, and an app's own `SPATIAL_INTERACTION`). Network, file, camera, microphone, system-IME and cross-app-input capabilities fail closed unless a host-supplied authorizer explicitly grants them. The current UI does not offer grants for those sensitive capabilities.
- `TipInputMethodService` is registered as an optional Android IME. The user must explicitly enable/select it in Android settings. It uses only Android's `currentInputConnection`, which Android binds to the currently focused editor, shows the current package as its destination, handles modifiers/editing/editor actions, and disables suggestions/clipboard features for password input types. If the editor connection is absent or has `TYPE_NULL`, it reports delivery unavailable. It cannot choose an arbitrary target package or inject into a background app. This service currently works with standard Android text editors; TIP's custom spatial text fields still use local app controls/controller and do not yet expose an Android `InputConnection` bridge. No IME behavior has been device-validated.

## Thread ownership

- Camera open/configure/close is serialized on a camera handler thread.
- `ImageReader` luma callbacks run on one analysis thread; OpenCV state is owned by that thread. The default-on color-frame conversion runs on a separate hand-frame handler, retaining at most one `Image` and returning a reusable bitmap lease after inference completes.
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

- Hand input: `HandTrackingProvider` emits timestamped landmarks with a declared coordinate frame and tracking metadata. The current MediaPipe adapter reports normalized, unrotated Camera2 image coordinates; it does not import Project-Life code or its stereo reconstruction. TIP's world frame remains authoritative.
- Agent operations: `WorkspaceCommand` is an agent-neutral, versioned command model. V0.1 exposes no network endpoint and integrates no agent. A future adapter must validate IDs, bounds, units/scale status and permissions before applying commands.
- Persistent maps and collaboration are future capabilities, not implicit properties of this session-only anchor store.

## Key limitations

This is an engineering prototype, not a production SLAM system. Monocular scale is arbitrary, inertial translation is not fused, map coverage is local, camera calibration/distortion varies by device, and movement/thermal limits are unknown until tested on RMP2204. See [ENGINEERING_PLAN.md](ENGINEERING_PLAN.md), [HARDWARE_VALIDATION.md](HARDWARE_VALIDATION.md), and [TESTING.md](TESTING.md).
