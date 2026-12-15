package dev.tip.core

import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkspaceStateTest {
    @Test
    fun createMoveResizeAndClearKeepAnchorAssociationsConsistent() {
        val workspace = WorkspaceState()
        val pose = RigidPose(Vec3(0.0, 0.0, 1.0), Quaternion.IDENTITY)
        val cube = workspace.createObject(SpatialObjectKind.CUBE, pose, 10L)
        assertNotNull(cube)
        var snapshot = workspace.snapshot()
        assertEquals(1, snapshot.objects.size)
        assertEquals(1, snapshot.anchors.size)
        assertEquals(setOf(cube!!.id), snapshot.anchors.single().associatedObjectIds)

        val movedPose = RigidPose(Vec3(1.0, 2.0, 3.0), Quaternion.IDENTITY)
        val move = workspace.apply(
            envelope(WorkspaceCommand.MoveObject(cube.id, movedPose), "move"),
        )
        assertTrue(move.accepted)
        snapshot = move.snapshot
        assertEquals(movedPose.position, snapshot.objects.single().pose.position)
        assertEquals(movedPose.position, snapshot.anchors.single().pose.position)

        val resize = workspace.apply(
            envelope(WorkspaceCommand.ResizeObject(cube.id, Vec3(1.5, 1.5, 1.5)), "resize"),
        )
        assertTrue(resize.accepted)
        assertEquals(1.5, resize.snapshot.objects.single().scale.x, 0.0)

        val cleared = workspace.apply(envelope(WorkspaceCommand.ClearWorkspace, "clear"))
        assertTrue(cleared.accepted)
        assertTrue(cleared.snapshot.objects.isEmpty())
        assertTrue(cleared.snapshot.anchors.isEmpty())
        assertNull(cleared.snapshot.selectedObjectId)
    }

    @Test
    fun invalidCommandsAreRejectedWithoutChangingWorkspace() {
        val workspace = WorkspaceState()
        val badVersion = workspace.apply(
            AgentCommandEnvelope(99, "request", 1L, WorkspaceCommand.ClearWorkspace),
        )
        assertFalse(badVersion.accepted)
        assertTrue(badVersion.snapshot.objects.isEmpty())

        val badSize = workspace.apply(
            envelope(
                WorkspaceCommand.CreateObject(
                    "object-1", "cube", SpatialObjectKind.CUBE,
                    RigidPose.IDENTITY, Vec3(-1.0, 0.1, 0.1),
                ),
                "bad-size",
            ),
        )
        assertFalse(badSize.accepted)
        assertTrue(badSize.snapshot.objects.isEmpty())
    }

    @Test
    fun groupAndSelectionCommandsValidateObjectIds() {
        val workspace = WorkspaceState()
        val a = workspace.createObject(SpatialObjectKind.CUBE, RigidPose.IDENTITY, 1L)!!
        val b = workspace.createObject(SpatialObjectKind.PANEL, RigidPose.IDENTITY, 2L)!!

        val grouped = workspace.apply(
            envelope(WorkspaceCommand.GroupObjects("group-a", setOf(a.id, b.id)), "group"),
        )
        assertTrue(grouped.accepted)
        assertTrue(grouped.snapshot.objects.all { it.groupId == "group-a" })

        val selected = workspace.apply(envelope(WorkspaceCommand.SelectObject(a.id), "select"))
        assertEquals(a.id, selected.snapshot.selectedObjectId)
        val invalid = workspace.apply(envelope(WorkspaceCommand.SelectObject("missing"), "missing"))
        assertFalse(invalid.accepted)
        assertEquals(a.id, invalid.snapshot.selectedObjectId)
    }

    @Test
    fun anchorTrackingStatusFollowsExplicitTrackerState() {
        val workspace = WorkspaceState()
        workspace.createObject(SpatialObjectKind.CUBE, RigidPose.IDENTITY, 1L)
        workspace.updateTracking(TrackingState.TRACKING, 0.9)
        assertEquals(0.9, workspace.snapshot().anchors.single().confidence, 0.0)
        workspace.updateTracking(TrackingState.LOST, 0.0)
        assertEquals("LOST", workspace.snapshot().anchors.single().trackingStatus.name)
    }

    private fun envelope(command: WorkspaceCommand, id: String) = AgentCommandEnvelope(
        protocolVersion = WORKSPACE_PROTOCOL_VERSION,
        requestId = id,
        issuedAtNs = 10L,
        command = command,
    )
}
