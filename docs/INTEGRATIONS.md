# TIP extension contracts (V0.1)

TIP owns its spatial coordinate system and workspace state. Workspace commands still do not add a remote endpoint or agent execution path. A separate local declarative spatial-app runtime prototype now validates app specs and gates local interactions. The Android app starts MediaPipe hand input by default and registers an optional Android IME service; neither imports Project-Life application code or exposes hand data remotely.

## Workspace command envelope, version 1

All commands carry `protocol_version: 1`, a unique request ID, and a local monotonic `issued_at_ns`. Positions are in `tip.world.v1`; all lengths use TIP's declared unit status. In V0.1 that status is `ARBITRARY_MAP_UNITS`.

Example create-object intent (illustrative JSON mapping for the Kotlin `AgentCommandEnvelope`):

```json
{
  "protocol_version": 1,
  "request_id": "caller-generated-id",
  "issued_at_ns": 123456789,
  "command": {
    "type": "create_object",
    "object_id": "caller-generated-object-id",
    "name": "Research notes",
    "kind": "PANEL",
    "frame": "tip.world.v1",
    "position": [0.2, -0.1, 1.0],
    "orientation_wxyz": [1.0, 0.0, 0.0, 0.0],
    "dimensions": [0.55, 0.34, 0.025],
    "unit_status": "ARBITRARY_MAP_UNITS"
  }
}
```

Supported command model:

- `create_object(object_id, name, kind, pose, dimensions)`
- `select_object(object_id | null)`
- `move_object(object_id, pose)`
- `resize_object(object_id, positive_scale)`
- `delete_object(object_id)`
- `group_objects(group_id, object_ids)`
- `clear_workspace`
- `query_workspace` is a read operation returning protocol/frame version, objects, anchors and selection.

The in-process `WorkspaceState` validates protocol version, IDs, finite values, positive bounded dimensions/scales and object existence. It still has no JSON parser, IPC, HTTP/WebSocket transport, or agent execution. The app runtime described below has its own capability and audit boundaries; it does not silently extend workspace-command trust. Any future external transport must define authentication, authorization, audit, rate limits and safe recovery before exposing commands outside the app process.

## Declarative spatial app contract (prototype)

The Android-free `dev.tip.core.apps` package defines `SpatialAppSpec` version 1. A spec is declarative data, not executable code: it contains stable IDs, surface dimensions, declared capabilities, initial state, and normalized-bounds `TEXT`, `BUTTON`, and `TEXT_FIELD` components. Buttons may select only from a closed local action set (`SetText`, `AppendText`, `ClearText`, `DeleteLastCharacter`, `EvaluateArithmetic`). There are no app-provided callbacks, scripts, raw OpenGL shaders, or arbitrary code execution. An LLM or other host can construct a spec in process, but no natural-language app generator, agent transport, or dynamic code plug-in loader exists yet.

`SpatialAppSpecValidator` bounds component/state counts, string lengths, IDs, surfaces and action references. `SpatialAppRuntime` issues instance IDs, checks every declared capability against the host `SpatialCapabilityAuthorizer`, validates activation coordinates against the expected component, enforces accepted input sources and requires text edits to match the active app's focused field. The runtime uses only the app's local state; app actions cannot operate on other workspace objects. `SafeLocalSpatialCapabilityAuthorizer` grants local UI, local state, local text input, and an app's own spatial transforms. Network, file, camera, microphone, `SYSTEM_IME`, and cross-app-input capabilities are denied by that default; a production host must supply a real user-consent/grant flow before enabling them.

The built-in calculator is a functional example rather than a decorative panel. Its keys dispatch validated local actions and a small length/result-bounded arithmetic parser computes the result. Android renders each component with `Canvas` into a bitmap texture attached to a 3D quad; ordinary app specs need no generated OpenGL. Touch taps are ray/plane hit-tested to a component, drags move the surface, and two-finger pinches resize it. Default-on hand pinches activate controls or move the surface using the timestamp-matched camera pose. These routes have automated core tests, but no real-device validation is claimed.

The Android host stores specs and non-secure state in a versioned file under private `filesDir`, and appends bounded metadata-only audit entries to a separate file. Audit entries never include typed content. Secure fields start empty, are masked, and are blanked from persisted initial/state values. The files are app-sandbox private but not encrypted by this prototype. Instances restore suspended (or permission-required); focus and placement do not restore because TIP's visual map is still session-local. The user must resume/re-place a saved instance after restart. Termination removes the instance state.

### Android text input boundary

The app registers `TipInputMethodService` with Android. The user must enable and select TIP Keyboard in Android's keyboard settings. The service sends text only through `currentInputConnection`, which Android supplies for the currently focused text editor. It displays that editor's package name, supports shift/caps, numeric mode, backspace and editor action/newline, and has no clipboard or suggestion/personalization path for secure password input types. If no standard text editor connection is available (including `TYPE_NULL` editors), the keyboard reports input unavailable.

This is an OS-governed route to the focused editor, not arbitrary cross-app injection: TIP cannot name a background target or send text to an app that Android has not focused. The service currently works with standard Android text editors; TIP's custom spatial text fields use local app controls and `SpatialKeyboardController` and do not expose an Android `InputConnection` bridge. MainActivity's toolbar keyboard binds to one verified, active app text field and routes its calculator-oriented digits/operators and backspace only through that focus-bound controller. Secure fields reject `SYSTEM_IME` events until a secure `InputConnection` bridge can verify Android's password-editor metadata. Both keyboard routes still require real-device validation.

## Hand input provider

`HandTrackingProvider` is the replaceable source boundary. A `HandFrame` includes capture timestamp, sequence, provider-neutral tracking status, explicit `CoordinateFrameMetadata` (frame ID/version/units/description), per-landmark identity/coordinates/optional model-relative depth/confidence/visibility. Consumers must transform source coordinates explicitly to TIP's session frame; timestamps and coordinate frame must not be guessed.

The default-on Android provider uses MediaPipe Tasks Vision `HandLandmarker` in LIVE_STREAM mode with the bundled model copied byte-for-byte from Project-Life/HandTrace (source hash and licensing caveat are in `THIRD_PARTY_NOTICES.md`). Its `tip.camera.image.v1` coordinates are normalized within the unrotated Camera2 frame; `z` is explicitly model-relative, not metric. The UI draws the skeleton and pinch-point cursor. In `Place`, an empty-space pinch creates the selected cube/panel on the traced camera ray and keeps it attached to the wrist-driven grab until release; hit-tested objects and app controls take priority. Wrist rays use a pose sampled near the hand capture timestamp. Front-facing preview is mirrored consistently across the background, hand overlay, calibrated projection, and inverse input mapping. This is not stereo triangulation, metric hand depth, physical surface contact, remote input, or a speed guarantee. Touch remains available for placement and manipulation (select, drag, resize, rotate, delete).

## CRADEL / HandTrace boundaries

- CRADEL's inspected public Android app is an Accessibility-based device agent and its README says it has no exposed API. TIP therefore does not assume an endpoint or import CRADEL code. Any future CRADEL adapter should translate its structured intent into this versioned TIP command contract outside the spatial core.
- Project-Life/HandTrace's inspected implementation uses stereo calibration and its own camera/world conventions. TIP adapts only the MediaPipe hand-landmarker path to a single Camera2 stream; it does not import Project-Life code, stereo calibration, or its world coordinates. A future stereo adapter must translate frames, units, timestamps and confidence into TIP's provider contract and separately validate calibration and synchronization.
