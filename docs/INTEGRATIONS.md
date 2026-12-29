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

- `create_object(object_id, name, kind, pose, dimensions, panel_content?, panel_source?)` — `kind` may be `VIRTUAL_SCREEN` only together with a `PanelContent` (`CALCULATOR`/`YOUTUBE`); `panel_source` (a YouTube query/URL/video-id, ≤500 chars) is allowed only for YouTube panels
- `set_panel_source(object_id, source)` — changes an existing YouTube panel's source; rejected for every other object
- `select_object(object_id | null)`
- `move_object(object_id, pose)`
- `resize_object(object_id, positive_scale)`
- `delete_object(object_id)`
- `group_objects(group_id, object_ids)`
- `clear_workspace`
- `query_workspace` is a read operation returning protocol/frame version, objects, anchors and selection.

The in-process `WorkspaceState` validates protocol version, IDs, finite values, positive bounded dimensions/scales and object existence. It is not exposed through HTTP, WebSocket, IPC, or a generic remote command endpoint. The remote model adapter below is a separate task/observation protocol; all returned actions are parsed, validated, policy-checked, applied locally and verified before the agent reports success.

## Spatial-agent action and provider boundary

`core/agent/SpatialActionParser.kt` defines protocol version 1. It accepts exactly one bounded JSON object with `version`, a closed `action` name, typed `arguments`, and optional `message`. The supported actions map to workspace operations (including `open_virtual_panel` — calculator/YouTube content on a `VIRTUAL_SCREEN` object, placement-gated exactly like `place_object` — and `set_panel_source`), local query/memory, user messages/questions, completion, or failure. Duplicate/unknown keys, extra arguments, markdown/prose, trailing data, invalid types, non-finite values, out-of-range parameters, and unsupported/code-execution actions are rejected. Model output is never compiled, evaluated, loaded as a plugin, or passed to Android APIs.

`SpatialAgent` exposes one provider interface and defaults to a deterministic on-device rule provider. It runs a bounded observe–reason–policy–act–verify loop, enforces a runtime/step/object limit, cancellation, repeat guards and action validation, and re-observes the workspace before mutation. Camera-relative placement/translation require a fresh valid `TRACKING` pose. Every workspace mutation is checked against a subsequent observation. Delete/clear needs a one-time human approval; missing or throwing approval fails closed. The Android approval prompt expires after 60 seconds, and the agent rechecks its run deadline before applying any action. Local memory can only change when the user task explicitly asks TIP to remember something.

The optional Android provider is an HTTPS-only OpenAI-compatible `/chat/completions` adapter. The user must select it, configure the endpoint/model and explicitly enable remote spatial-context sharing; consent is disabled by default and changing the endpoint clears the consent checkbox. The request contains the user task and recent action history, structured workspace object IDs/names/transforms/scales, tracking confidence/state, coarse hand-tracking state, map-scale status, and local memory notes. A current camera pose is included only when available and fresh. No camera pixels/video, raw sensor stream, or raw hand landmarks are attached. The provider can retain text according to its own policy, which TIP cannot control. The adapter uses HTTPS only, does not follow redirects, has a 10-second connect timeout and 60-second total request deadline (with 15-second socket read timeouts), and caps requests/responses at 96/256 KiB. Cancellation disconnects the request. Optional API keys are encrypted at rest through Android Keystore; they are not hardcoded or logged. There is no inbound endpoint.

Local agent notes persist in app preferences. Camera map, anchors and objects do not persist across sessions; persisting arbitrary-scale map coordinates without relocalization would not be safe.

## Hand input provider

`HandTrackingProvider` is the replaceable source boundary. A `HandFrame` includes capture timestamp, sequence, provider-neutral tracking status, explicit `CoordinateFrameMetadata` (frame ID/version/units/description), per-landmark identity/coordinates/optional model-relative depth/confidence/visibility. Consumers must transform source coordinates explicitly to TIP's session frame; timestamps and coordinate frame must not be guessed.

The lifecycle-managed Android provider uses MediaPipe Tasks Vision `HandLandmarker` in LIVE_STREAM mode with the bundled model copied byte-for-byte from Project-Life/HandTrace (source hash and licensing caveat are in `THIRD_PARTY_NOTICES.md`). Hand inference is started by default; there is no standalone on/off toggle. Its `tip.camera.image.v1` coordinates are normalized within the unrotated Camera2 frame; `z` is explicitly model-relative, not metric. The UI draws the skeleton, uses thumb/index pinch to select and grab, and moves the object from wrist rays through a pose sampled near that camera timestamp. Front-facing preview is mirrored consistently across the background, hand overlay, calibrated projection, and inverse input mapping. It does not implement stereo triangulation, metric hand depth, physical surface contact, hand-based placement, remote input, or any speed guarantee. Touch remains an independent fallback for placement and manipulation (select, drag, resize, rotate, delete).

## Voice navigation and virtual screens

`core/voice/WakePhraseParser.kt` detects the "Hey TIP" wake phrase (including a small set of phonetic neighbours and letter-spaced forms) in recognizer transcripts, and `core/voice/VoiceCommandRouter.kt` deterministically rewrites a transcript — before any model/provider call — into either a canonical spatial task for the existing bounded agent (`open virtual calculator`, `play youtube <query>`, or a cleaned spatial task) or a non-command result (wake-only / not-for-TIP). The router executes nothing itself: placement of virtual panels goes through the same fresh-pose, verify-after-act loop as every other action, and destructive operations keep the existing approval path. There is deliberately **no** device-automation vocabulary (no `open_app`/`open_url`/tap/type actions): "calculator" and "YouTube" in TIP always mean in-scene `VIRTUAL_SCREEN` panels, never the phone's real apps.

On Android, `TipVoiceEngine` runs the system `SpeechRecognizer` in-process with partial-result streaming and a session-restart loop, owned by the opt-in `TipWakeWordService` microphone foreground service (started only from TIP's UI after microphone permission and continuous-listening consent; a Stop action stays in its notification). Tap-to-talk (mic orb, agent-console Voice input) runs a single command session through the same engine; the legacy `ACTION_RECOGNIZE_SPEECH` activity remains only as a fallback when no recognizer is available. Audio processing follows the device recognizer's own policy (frequently cloud-backed); TIP records and stores no audio. Virtual-screen content is rendered as Android Views (calculator keypad backed by the pure-Kotlin `core/virtual/CalculatorEngine`; a `youtube-nocookie` WebView embed for YouTube, falling back to YouTube mobile search inside the same panel) anchored each frame by projecting the panel's GL corners (`SpatialRenderer.projectObjectCorners`). Overlays hide and pause when tracking is not `TRACKING` or the quad faces away; they are screen-space approximations, not GL textures (that upgrade, plus any cross-app automation, is a separately approved future phase — see `docs/VOICE_NAVIGATION_PLAN.md`).

## CRADEL / HandTrace boundaries

- CRADEL's inspected public Android app is an Accessibility-based device agent and its README says it has no exposed API. TIP therefore does not assume an endpoint or import CRADEL code. TIP's voice navigation (`core/voice` router/wake parser, in-app recognizer loop, deterministic-before-model routing) adopts CRADEL's *interaction patterns* as an original implementation shaped by TIP's closed action protocol — no CRADEL source, AccessibilityService, overlay, or app-launching machinery is included, and the valid intents are TIP panel/spatial commands, not device control. Any future adapter to a real device agent should translate its structured intent into this versioned TIP command contract outside the spatial core, under a separate security review.
- Project-Life/HandTrace's inspected implementation uses stereo calibration and its own camera/world conventions. TIP adapts only the MediaPipe hand-landmarker path to a single Camera2 stream; it does not import Project-Life code, stereo calibration, or its world coordinates. A future stereo adapter must translate frames, units, timestamps and confidence into TIP's provider contract and separately validate calibration and synchronization.
