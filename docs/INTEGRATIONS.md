# TIP extension contracts (V0.1)

TIP owns its spatial coordinate system and workspace state. `WorkspaceCommand` remains an in-process contract, not a generic remote command API. The Android app has default-on local MediaPipe hand input and a separate bounded spatial agent; an optional configured HTTPS model receives task/history text and structured scene context only when the user explicitly enables provider sharing. Coarse tracking/hand-status metadata may be included, but TIP never sends camera frames/video or raw hand landmarks.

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

The in-process `WorkspaceState` validates protocol version, IDs, finite values, positive bounded dimensions/scales and object existence. It is not exposed through HTTP, WebSocket, IPC, or a generic remote command endpoint. The remote model adapter below is a separate task/observation protocol; all returned actions are parsed, validated, policy-checked, applied locally and verified before the agent reports success.

## Spatial-agent action and provider boundary

`core/agent/SpatialActionParser.kt` defines protocol version 1. It accepts exactly one bounded JSON object with `version`, a closed `action` name, typed `arguments`, and optional `message`. The supported actions map to workspace operations, local query/memory, user messages/questions, completion, or failure. Duplicate/unknown keys, extra arguments, markdown/prose, trailing data, invalid types, non-finite values, out-of-range parameters, and unsupported/code-execution actions are rejected. Model output is never compiled, evaluated, loaded as a plugin, or passed to Android APIs.

`SpatialAgent` exposes one provider interface and defaults to a deterministic on-device rule provider. It runs a bounded observe–reason–policy–act–verify loop, enforces a runtime/step/object limit, cancellation, repeat guards and action validation, and re-observes the workspace before mutation. Camera-relative placement/translation require a fresh valid `TRACKING` pose. Every workspace mutation is checked against a subsequent observation. Delete/clear needs a one-time human approval; missing or throwing approval fails closed. The Android approval prompt expires after 60 seconds, and the agent rechecks its run deadline before applying any action. Local memory can only change when the user task explicitly asks TIP to remember something.

The optional Android provider is an HTTPS-only OpenAI-compatible `/chat/completions` adapter. The user must select it, configure the endpoint/model and explicitly enable remote spatial-context sharing; consent is disabled by default and changing the endpoint clears the consent checkbox. The request contains the user task and recent action history, structured workspace object IDs/names/transforms/scales, tracking confidence/state, coarse hand-tracking state, map-scale status, and local memory notes. A current camera pose is included only when available and fresh. No camera pixels/video, raw sensor stream, or raw hand landmarks are attached. The provider can retain text according to its own policy, which TIP cannot control. The adapter uses HTTPS only, does not follow redirects, has a 10-second connect timeout and 60-second total request deadline (with 15-second socket read timeouts), and caps requests/responses at 96/256 KiB. Cancellation disconnects the request. Optional API keys are encrypted at rest through Android Keystore; they are not hardcoded or logged. There is no inbound endpoint.

Local agent notes persist in app preferences. Camera map, anchors and objects do not persist across sessions; persisting arbitrary-scale map coordinates without relocalization would not be safe.

## Hand input provider

`HandTrackingProvider` is the replaceable source boundary. A `HandFrame` includes capture timestamp, sequence, provider-neutral tracking status, explicit `CoordinateFrameMetadata` (frame ID/version/units/description), per-landmark identity/coordinates/optional model-relative depth/confidence/visibility. Consumers must transform source coordinates explicitly to TIP's session frame; timestamps and coordinate frame must not be guessed.

The lifecycle-managed Android provider uses MediaPipe Tasks Vision `HandLandmarker` in LIVE_STREAM mode with the bundled model copied byte-for-byte from Project-Life/HandTrace (source hash and licensing caveat are in `THIRD_PARTY_NOTICES.md`). Hand inference is started by default; there is no standalone on/off toggle. Its `tip.camera.image.v1` coordinates are normalized within the unrotated Camera2 frame; `z` is explicitly model-relative, not metric. The UI draws the skeleton, uses thumb/index pinch to select and grab, and moves the object from wrist rays through a pose sampled near that camera timestamp. Front-facing preview is mirrored consistently across the background, hand overlay, calibrated projection, and inverse input mapping. It does not implement stereo triangulation, metric hand depth, physical surface contact, hand-based placement, remote input, or any speed guarantee. Touch remains an independent fallback for placement and manipulation (select, drag, resize, rotate, delete).

## CRADEL / HandTrace boundaries

- CRADEL's inspected public Android app is an Accessibility-based device agent and its README says it has no exposed API. TIP therefore does not assume an endpoint or import CRADEL code. Any future CRADEL adapter should translate its structured intent into this versioned TIP command contract outside the spatial core.
- Project-Life/HandTrace's inspected implementation uses stereo calibration and its own camera/world conventions. TIP adapts only the MediaPipe hand-landmarker path to a single Camera2 stream; it does not import Project-Life code, stereo calibration, or its world coordinates. A future stereo adapter must translate frames, units, timestamps and confidence into TIP's provider contract and separately validate calibration and synchronization.
