package dev.tip.core.scene

import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.TimedPose
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.AnchorTrackingStatus
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceSnapshot
import java.util.UUID

/**
 * Read-only, in-process handoff of one live TIP map to multiple views.
 *
 * The tracking owner creates a new instance whenever the map resets, publishes a
 * workspace snapshot with the corresponding camera pose, and gives consumers the
 * session ID. All timestamps must be in the same monotonic clock domain. A view
 * supplies its own explicit TIP-world-to-view rigid transform in arbitrary map
 * units. This class does not align independent maps or persist physical anchors.
 */
class SharedSceneSession(
    private val maxAgeNs: Long = 120_000_000L,
) {
    val sessionId: String = UUID.randomUUID().toString()
    private var lastTimestampNs = 0L
    private var frame: WorldFrame? = null

    init {
        require(maxAgeNs > 0L)
    }

    /**
     * Replace the complete frame, never merge partial updates. A newer invalid
     * tracking sample invalidates the last good frame immediately.
     * Late or duplicate samples cannot resurrect deleted or hidden objects.
     */
    @Synchronized
    fun publish(snapshot: WorkspaceSnapshot, camera: TimedPose): Boolean {
        if (camera.timestampNs <= lastTimestampNs) return false
        lastTimestampNs = camera.timestampNs
        frame = null
        if (camera.state != TrackingState.TRACKING || !camera.positionValid ||
            !camera.orientationValid || !camera.pose.isUsableRigidPose()
        ) return true

        val anchors = snapshot.anchors.associateBy { it.id }
        val objects = snapshot.objects
        if (anchors.size != snapshot.anchors.size ||
            objects.map { it.id }.toSet().size != objects.size
        ) return true

        val geometry = ArrayList<SceneGeometry>(objects.size)
        for (obj in objects) {
            val anchor = anchors[obj.anchorId] ?: continue
            if (anchor.trackingStatus != AnchorTrackingStatus.TRACKING ||
                obj.id !in anchor.associatedObjectIds ||
                !obj.pose.isUsableRigidPose() || !anchor.pose.isUsableRigidPose()
            ) continue
            val dimensions = Vec3(
                obj.dimensions.x * obj.scale.x,
                obj.dimensions.y * obj.scale.y,
                obj.dimensions.z * obj.scale.z,
            )
            if (!dimensions.isFinite()) continue
            geometry += SceneGeometry(
                obj.id, obj.name, obj.kind, obj.pose, dimensions,
            )
        }
        frame = WorldFrame(camera.timestampNs, geometry)
        return true
    }

    /**
     * A caller with no verified alignment must not display geometry. Return null
     * for a different map, invalid transform, invalid tracking or stale frame.
     * An empty, valid frame is distinct: it tells a consumer to clear its scene.
     */
    @Synchronized
    fun view(
        expectedSessionId: String,
        viewFromTipWorld: RigidPose,
        nowNs: Long,
    ): SceneViewFrame? {
        val source = frame ?: return null
        if (expectedSessionId != sessionId || !viewFromTipWorld.isUsableRigidPose() ||
            nowNs < source.timestampNs || nowNs - source.timestampNs > maxAgeNs
        ) return null
        val objects = source.objects.map { obj ->
            val pose = RigidPose(
                viewFromTipWorld.transformPoint(obj.pose.position),
                (viewFromTipWorld.orientation.normalized() * obj.pose.orientation.normalized()).normalized(),
            )
            if (!pose.isUsableRigidPose()) return null
            obj.copy(pose = pose)
        }
        return SceneViewFrame(sessionId, source.timestampNs, objects)
    }

    /** Call when leaving the map or stopping its producer; reject all future frames. */
    @Synchronized
    fun close() {
        frame = null
        lastTimestampNs = Long.MAX_VALUE
    }

    private data class WorldFrame(val timestampNs: Long, val objects: List<SceneGeometry>)
}

private fun RigidPose.isUsableRigidPose(): Boolean {
    val norm = orientation.normSquared()
    return isFinite() && norm.isFinite() && norm > 1e-12
}

/** Geometry only: no camera frames, raw sensors, provider credentials, or commands. */
data class SceneGeometry(
    val id: String,
    val name: String,
    val kind: SpatialObjectKind,
    /** Object-local to consumer view coordinates, still in TIP map units. */
    val pose: RigidPose,
    /** Full scaled local dimensions in arbitrary TIP map units. */
    val dimensions: Vec3,
)

data class SceneViewFrame(
    val sessionId: String,
    val timestampNs: Long,
    val objects: List<SceneGeometry>,
)
