# Shared scene geometry: first integration boundary

TIP's current camera map is the authority, not each application. Two consumers
must not independently guess the world origin, orientation or scale. A reusable
read-only scene projection is a small first step toward app-independent geometry:
a single tracking owner publishes one complete scene; each consumer supplies an
explicit, verified transform from TIP world into its own coordinates.

`core/scene/SharedSceneSession.kt` implements the in-process geometry boundary.
It adds no Android permission, network server, IPC, application launch, screen
capture, provider request, persistence, or remote write capability.

## Lifecycle and consumer responsibilities

1. The map owner creates a new `SharedSceneSession` after initialization/reset.
2. Publish the current `WorkspaceSnapshot` with the matching `TimedPose`. Use
   the same timestamp domain for capture and read time; do not mix wall time,
   Android uptime, or clocks from different devices.
3. Each **aligned** consumer reads using the session ID and its
   `viewFromTipWorld` transform. Identity is appropriate only for consumers
   already using TIP's live world axes and origin. The caller must establish
   alignment; this API does not measure or infer it.
4. Render the returned geometry by stable object ID. Replace the displayed
   scene on every new frame (including an empty one). On null, **hide** all
   geometry rather than reuse stale data. Consumers must expire their local
   presentation even if the producer stops sending frames.
5. Close the session when the producer stops or its map resets. A new map needs
   a new session; old coordinates cannot be reused automatically.

The frame includes only object identity, name, kind, pose and scaled dimensions.
Tracking loss invalidates a frame; stale reads, out-of-order updates, wrong
session IDs and invalid transforms are rejected. Untracked anchors are hidden.
Object names are still user data; do not transmit them without explicit consent.

## Example progression

A TIP preview and a separate in-process scene view can render the same cube at
different camera/view transforms while keeping its object identity. Moving,
resizing or deleting it updates both consumers on the next complete frame.
The JVM tests exercise these behaviors without a camera or Android runtime.

A later Android integration can place the tracking owner behind an explicitly
user-authorized, narrowly scoped bound service for cooperating applications.
First validate this geometry contract with two viewers, then design IPC identity,
permissions, lifecycle, foreground/background camera restrictions and
consent. A receiver would need its own verified alignment into the same map.
For unsupported applications, a normal Android overlay can only draw screen-space
UI; it cannot grant another app a shared 3D world or control its renderer.

TIP's monocular map scale is arbitrary. This boundary intentionally does not
claim metres, physical collision accuracy, cross-device alignment, persistent
anchors, real-world physics, or hardware validation. Metric scale and reliable
relocalization require calibration and device tests before industrial use.
