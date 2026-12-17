# TIP extension contracts (V0.1)

TIP owns its spatial coordinate system and workspace state. These command contracts do not add a remote endpoint, authorization mechanism, or agent execution path. The Android app now has an optional local MediaPipe hand-input adapter; it does not import Project-Life application code or expose hand data remotely.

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

The in-process `WorkspaceState` validates protocol version, IDs, finite values, positive bounded dimensions/scales and object existence. V0.1 does not yet implement JSON parsing, IPC, HTTP/WebSocket transport, user consent, network authentication, audit persistence, or agent execution. A future transport must define those safeguards before exposing commands outside the app process.

## Hand input provider

`HandTrackingProvider` is the replaceable source boundary. A `HandFrame` includes capture timestamp, sequence, provider-neutral tracking status, explicit `CoordinateFrameMetadata` (frame ID/version/units/description), per-landmark identity/coordinates/optional model-relative depth/confidence/visibility. Consumers must transform source coordinates explicitly to TIP's session frame; timestamps and coordinate frame must not be guessed.

The optional Android provider uses MediaPipe Tasks Vision `HandLandmarker` in LIVE_STREAM mode with the bundled model copied byte-for-byte from Project-Life/HandTrace (source hash and licensing caveat are in `THIRD_PARTY_NOTICES.md`). Its `tip.camera.image.v1` coordinates are normalized within the unrotated Camera2 frame; `z` is explicitly model-relative, not metric. The current UI draws the skeleton, uses thumb/index pinch to select and grab, and moves the object from wrist rays through a pose sampled near that camera timestamp. Front-facing preview is mirrored consistently across the background, hand overlay, calibrated projection, and inverse input mapping. It does not implement stereo triangulation, metric hand depth, physical surface contact, hand-based placement, remote input, or any speed guarantee. Touch remains the fallback for placement and manipulation (select, drag, resize, rotate, delete).

## CRADEL / HandTrace boundaries

- CRADEL's inspected public Android app is an Accessibility-based device agent and its README says it has no exposed API. TIP therefore does not assume an endpoint or import CRADEL code. Any future CRADEL adapter should translate its structured intent into this versioned TIP command contract outside the spatial core.
- Project-Life/HandTrace's inspected implementation uses stereo calibration and its own camera/world conventions. TIP adapts only the MediaPipe hand-landmarker path to a single Camera2 stream; it does not import Project-Life code, stereo calibration, or its world coordinates. A future stereo adapter must translate frames, units, timestamps and confidence into TIP's provider contract and separately validate calibration and synchronization.
