package dev.tip.core.workspace

import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3

const val TIP_WORLD_FRAME_V1 = "tip.world.v1"
const val WORKSPACE_PROTOCOL_VERSION = 1

enum class SpatialObjectKind { CUBE, PANEL, VIRTUAL_SCREEN }

/** Interactive content hosted by a [SpatialObjectKind.VIRTUAL_SCREEN] object. Session-only, like the workspace itself. */
enum class PanelContent { CALCULATOR, YOUTUBE }

enum class AnchorTrackingStatus { TRACKING, DEGRADED, LOST }

data class SpatialObject(
    val id: String,
    val name: String,
    val kind: SpatialObjectKind,
    val pose: RigidPose,
    /** Full local dimensions in arbitrary TIP map units. */
    val dimensions: Vec3,
    val scale: Vec3 = Vec3(1.0, 1.0, 1.0),
    val groupId: String? = null,
    val anchorId: String,
    /**
     * Interactive content; non-null exactly for [SpatialObjectKind.VIRTUAL_SCREEN] objects.
     * [panelSource] is the YouTube query/URL/video-id for YouTube panels (null = no source yet);
     * it is always null for calculators and plain panels.
     */
    val panelContent: PanelContent? = null,
    val panelSource: String? = null,
) {
    init {
        require(id.isNotBlank() && name.isNotBlank() && anchorId.isNotBlank())
        require(dimensions.isFinite() && dimensions.x > 0.0 && dimensions.y > 0.0 && dimensions.z > 0.0)
        require(scale.isFinite() && scale.x > 0.0 && scale.y > 0.0 && scale.z > 0.0)
        require((panelContent != null) == (kind == SpatialObjectKind.VIRTUAL_SCREEN)) {
            "Panel content is required exactly for virtual-screen objects."
        }
        if (panelContent != PanelContent.YOUTUBE) {
            require(panelSource == null) { "Only YouTube panels carry a panel source." }
        }
        if (panelSource != null) {
            require(panelSource.isNotBlank() && panelSource.length <= MAX_PANEL_SOURCE_LENGTH && panelSource.none { it == '\n' || it == '\r' }) {
                "Panel source must be 1..$MAX_PANEL_SOURCE_LENGTH characters without line breaks."
            }
        }
    }

    companion object {
        const val MAX_PANEL_SOURCE_LENGTH = 500
    }
}

data class SpatialAnchor(
    val id: String,
    val frameVersion: String = TIP_WORLD_FRAME_V1,
    val pose: RigidPose,
    val createdAtNs: Long,
    val trackingStatus: AnchorTrackingStatus,
    val confidence: Double,
    val associatedObjectIds: Set<String>,
) {
    init {
        require(id.isNotBlank() && frameVersion == TIP_WORLD_FRAME_V1)
        require(createdAtNs > 0L && confidence in 0.0..1.0)
    }
}

data class WorkspaceSnapshot(
    val protocolVersion: Int = WORKSPACE_PROTOCOL_VERSION,
    val worldFrame: String = TIP_WORLD_FRAME_V1,
    val objects: List<SpatialObject>,
    val anchors: List<SpatialAnchor>,
    val selectedObjectId: String?,
) {
    init {
        require(protocolVersion == WORKSPACE_PROTOCOL_VERSION)
        require(worldFrame == TIP_WORLD_FRAME_V1)
    }
}

/** Agent-neutral structured operations. V0.1 applies them locally; no network transport is provided. */
sealed interface WorkspaceCommand {
    data class CreateObject(
        val objectId: String,
        val name: String,
        val kind: SpatialObjectKind,
        val pose: RigidPose,
        val dimensions: Vec3,
        val panelContent: PanelContent? = null,
        val panelSource: String? = null,
    ) : WorkspaceCommand

    /** Sets the YouTube query/URL/video-id shown by an existing YouTube virtual panel. */
    data class SetPanelSource(val objectId: String, val source: String) : WorkspaceCommand

    data class MoveObject(val objectId: String, val pose: RigidPose) : WorkspaceCommand
    data class ResizeObject(val objectId: String, val scale: Vec3) : WorkspaceCommand
    data class SelectObject(val objectId: String?) : WorkspaceCommand
    data class DeleteObject(val objectId: String) : WorkspaceCommand
    data class GroupObjects(val groupId: String, val objectIds: Set<String>) : WorkspaceCommand
    data object ClearWorkspace : WorkspaceCommand
}

data class AgentCommandEnvelope(
    val protocolVersion: Int,
    val requestId: String,
    val issuedAtNs: Long,
    val command: WorkspaceCommand,
) {
    init {
        require(requestId.isNotBlank())
        require(issuedAtNs > 0L)
    }
}

data class WorkspaceCommandResult(
    val accepted: Boolean,
    val message: String,
    val snapshot: WorkspaceSnapshot,
)
