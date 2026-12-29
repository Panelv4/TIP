package dev.tip.core.workspace

import dev.tip.core.math.RigidPose
import dev.tip.core.tracking.TrackingState
import java.util.UUID

/** In-memory workspace for one tracking session. Deliberately has no persistence layer in V0.1. */
class WorkspaceState {
    private val objects = LinkedHashMap<String, SpatialObject>()
    private val anchors = LinkedHashMap<String, SpatialAnchor>()
    private var selectedObjectId: String? = null

    @Synchronized
    fun apply(envelope: AgentCommandEnvelope): WorkspaceCommandResult {
        if (envelope.protocolVersion != WORKSPACE_PROTOCOL_VERSION) {
            return rejected("Unsupported workspace protocol version ${envelope.protocolVersion}")
        }
        val message = when (val command = envelope.command) {
            is WorkspaceCommand.CreateObject -> create(command, envelope.issuedAtNs)
            is WorkspaceCommand.SetPanelSource -> setPanelSource(command)
            is WorkspaceCommand.MoveObject -> move(command)
            is WorkspaceCommand.ResizeObject -> resize(command)
            is WorkspaceCommand.SelectObject -> select(command)
            is WorkspaceCommand.DeleteObject -> delete(command)
            is WorkspaceCommand.GroupObjects -> group(command)
            WorkspaceCommand.ClearWorkspace -> {
                objects.clear()
                anchors.clear()
                selectedObjectId = null
                "Workspace cleared"
            }
        }
        return WorkspaceCommandResult(message != null, message ?: "Command rejected", snapshot())
    }

    @Synchronized
    fun createObject(
        kind: SpatialObjectKind,
        pose: RigidPose,
        createdAtNs: Long,
        name: String = when (kind) {
            SpatialObjectKind.CUBE -> "Cube"
            SpatialObjectKind.PANEL -> "Panel"
            SpatialObjectKind.VIRTUAL_SCREEN -> "Virtual screen"
        },
        dimensions: dev.tip.core.math.Vec3 = defaultDimensions(kind),
        panelContent: PanelContent? = null,
        panelSource: String? = null,
    ): SpatialObject? {
        val id = UUID.randomUUID().toString()
        val result = apply(
            AgentCommandEnvelope(
                WORKSPACE_PROTOCOL_VERSION,
                "local-$id",
                createdAtNs,
                WorkspaceCommand.CreateObject(id, name, kind, pose, dimensions, panelContent, panelSource),
            ),
        )
        return if (result.accepted) result.snapshot.objects.firstOrNull { it.id == id } else null
    }

    @Synchronized
    fun selectObject(objectId: String?): WorkspaceCommandResult = apply(
        AgentCommandEnvelope(
            WORKSPACE_PROTOCOL_VERSION,
            "local-select-${UUID.randomUUID()}",
            System.nanoTime().coerceAtLeast(1L),
            WorkspaceCommand.SelectObject(objectId),
        ),
    )

    @Synchronized
    fun updateTracking(state: TrackingState, confidence: Double) {
        val status = when (state) {
            TrackingState.TRACKING -> AnchorTrackingStatus.TRACKING
            TrackingState.DEGRADED, TrackingState.RECOVERING, TrackingState.INITIALIZING -> AnchorTrackingStatus.DEGRADED
            TrackingState.LOST, TrackingState.WAITING_FOR_CAMERA -> AnchorTrackingStatus.LOST
        }
        val safeConfidence = confidence.coerceIn(0.0, 1.0)
        anchors.replaceAll { _, anchor ->
            anchor.copy(trackingStatus = status, confidence = safeConfidence)
        }
    }

    @Synchronized
    fun snapshot(): WorkspaceSnapshot = WorkspaceSnapshot(
        objects = objects.values.toList(),
        anchors = anchors.values.toList(),
        selectedObjectId = selectedObjectId,
    )

    private fun create(command: WorkspaceCommand.CreateObject, createdAtNs: Long): String? {
        if (command.objectId.isBlank() || command.name.isBlank()) return null
        if (objects.containsKey(command.objectId) || objects.size >= 200) return null
        if (!command.pose.isFinite()) return null
        if (!withinDimensions(command.dimensions)) return null
        if ((command.panelContent != null) != (command.kind == SpatialObjectKind.VIRTUAL_SCREEN)) return null
        if (command.panelContent != PanelContent.YOUTUBE && command.panelSource != null) return null
        if (command.panelSource != null && !isValidPanelSource(command.panelSource)) return null
        val anchorId = "anchor:${command.objectId}"
        val objectValue = SpatialObject(
            id = command.objectId,
            name = command.name,
            kind = command.kind,
            pose = command.pose,
            dimensions = command.dimensions,
            anchorId = anchorId,
            panelContent = command.panelContent,
            panelSource = command.panelSource,
        )
        objects[objectValue.id] = objectValue
        anchors[anchorId] = SpatialAnchor(
            id = anchorId,
            pose = command.pose,
            createdAtNs = createdAtNs,
            trackingStatus = AnchorTrackingStatus.DEGRADED,
            confidence = 0.0,
            associatedObjectIds = setOf(objectValue.id),
        )
        selectedObjectId = objectValue.id
        return "Created ${objectValue.kind.name.lowercase()} ${objectValue.id}"
    }

    private fun setPanelSource(command: WorkspaceCommand.SetPanelSource): String? {
        val objectValue = objects[command.objectId] ?: return null
        if (objectValue.panelContent != PanelContent.YOUTUBE) return null
        if (!isValidPanelSource(command.source)) return null
        objects[command.objectId] = objectValue.copy(panelSource = command.source)
        return "Set panel source for ${objectValue.name}"
    }

    private fun isValidPanelSource(source: String): Boolean =
        source.isNotBlank() && source.length <= SpatialObject.MAX_PANEL_SOURCE_LENGTH &&
            source.none { it == '\n' || it == '\r' }

    private fun move(command: WorkspaceCommand.MoveObject): String? {
        val objectValue = objects[command.objectId] ?: return null
        if (!command.pose.isFinite()) return null
        val anchor = anchors[objectValue.anchorId] ?: return null
        objects[command.objectId] = objectValue.copy(pose = command.pose)
        anchors[objectValue.anchorId] = anchor.copy(pose = command.pose)
        return "Moved ${command.objectId}"
    }

    private fun resize(command: WorkspaceCommand.ResizeObject): String? {
        val objectValue = objects[command.objectId] ?: return null
        val s = command.scale
        if (!s.isFinite() || minOf(s.x, s.y, s.z) < 0.05 || maxOf(s.x, s.y, s.z) > 20.0) return null
        objects[command.objectId] = objectValue.copy(scale = s)
        return "Resized ${command.objectId}"
    }

    private fun select(command: WorkspaceCommand.SelectObject): String? {
        if (command.objectId != null && command.objectId !in objects) return null
        selectedObjectId = command.objectId
        return if (command.objectId == null) "Selection cleared" else "Selected ${command.objectId}"
    }

    private fun delete(command: WorkspaceCommand.DeleteObject): String? {
        val objectValue = objects[command.objectId] ?: return null
        val anchor = anchors[objectValue.anchorId] ?: return null
        objects.remove(command.objectId)
        val remainingObjectIds = anchor.associatedObjectIds - command.objectId
        if (remainingObjectIds.isEmpty()) {
            anchors.remove(anchor.id)
        } else {
            anchors[anchor.id] = anchor.copy(associatedObjectIds = remainingObjectIds)
        }
        if (selectedObjectId == command.objectId) selectedObjectId = null
        return "Deleted ${command.objectId}"
    }

    private fun group(command: WorkspaceCommand.GroupObjects): String? {
        if (command.groupId.isBlank() || command.objectIds.size < 2) return null
        if (command.objectIds.any { it !in objects }) return null
        command.objectIds.forEach { id ->
            objects[id] = objects.getValue(id).copy(groupId = command.groupId)
        }
        return "Grouped ${command.objectIds.size} objects"
    }

    private fun rejected(message: String) = WorkspaceCommandResult(false, message, snapshot())

    private fun withinDimensions(value: dev.tip.core.math.Vec3): Boolean =
        value.isFinite() && minOf(value.x, value.y, value.z) >= 0.01 &&
            maxOf(value.x, value.y, value.z) <= 10.0

    companion object {
        fun defaultDimensions(kind: SpatialObjectKind) = when (kind) {
            SpatialObjectKind.CUBE -> dev.tip.core.math.Vec3(0.12, 0.12, 0.12)
            SpatialObjectKind.PANEL, SpatialObjectKind.VIRTUAL_SCREEN -> dev.tip.core.math.Vec3(0.55, 0.34, 0.025)
        }
    }
}
