package dev.tip.core

import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.PanelContent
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
    fun virtualScreenPanelsCarryContentAndYoutubeSource() {
        val workspace = WorkspaceState()
        val pose = RigidPose(Vec3(0.0, 0.0, 1.0), Quaternion.IDENTITY)
        val youtube = workspace.createObject(
            SpatialObjectKind.VIRTUAL_SCREEN, pose, 10L,
            name = "YouTube screen", panelContent = PanelContent.YOUTUBE, panelSource = "lo-fi beats",
        )
        assertNotNull(youtube)
        assertEquals("lo-fi beats", youtube!!.panelSource)

        val changed = workspace.apply(envelope(WorkspaceCommand.SetPanelSource(youtube.id, "jazz mix"), "source"))
        assertTrue(changed.accepted)
        assertEquals("jazz mix", changed.snapshot.objects.single().panelSource)

        // A virtual screen without content, and a source on a calculator, are both rejected.
        val noContent = workspace.apply(
            envelope(
                WorkspaceCommand.CreateObject("bad-1", "Screen", SpatialObjectKind.VIRTUAL_SCREEN, pose, WorkspaceState.defaultDimensions(SpatialObjectKind.VIRTUAL_SCREEN)),
                "bad-content",
            ),
        )
        assertFalse(noContent.accepted)
        val calculatorSource = workspace.apply(
            envelope(
                WorkspaceCommand.CreateObject(
                    "bad-2", "Calculator", SpatialObjectKind.VIRTUAL_SCREEN, pose,
                    WorkspaceState.defaultDimensions(SpatialObjectKind.VIRTUAL_SCREEN),
                    PanelContent.CALCULATOR, "2+2",
                ),
                "bad-source",
            ),
        )
        assertFalse(calculatorSource.accepted)

        // Changing the source of a non-YouTube panel is rejected.
        val calculator = workspace.createObject(
            SpatialObjectKind.VIRTUAL_SCREEN, pose, 11L,
            name = "Calculator", panelContent = PanelContent.CALCULATOR,
        )
        assertNotNull(calculator)
        val wrongKind = workspace.apply(envelope(WorkspaceCommand.SetPanelSource(calculator!!.id, "x"), "wrong-kind"))
        assertFalse(wrongKind.accepted)
        assertEquals(2, workspace.snapshot().objects.size)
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
    fun deletingObjectsRemovesAnchorsAndClearsOnlyMatchingSelection() {
        val workspace = WorkspaceState()
        val first = workspace.createObject(SpatialObjectKind.CUBE, RigidPose.IDENTITY, 1L)!!
        val second = workspace.createObject(
            SpatialObjectKind.PANEL,
            RigidPose(Vec3(0.0, 0.0, 2.0), Quaternion.IDENTITY),
            2L,
        )!!
        assertEquals(second.id, workspace.snapshot().selectedObjectId)

        val deleteFirst = workspace.apply(envelope(WorkspaceCommand.DeleteObject(first.id), "delete-first"))
        assertTrue(deleteFirst.accepted)
        assertEquals(listOf(second.id), deleteFirst.snapshot.objects.map { it.id })
        assertEquals(listOf(second.anchorId), deleteFirst.snapshot.anchors.map { it.id })
        assertEquals(second.id, deleteFirst.snapshot.selectedObjectId)

        val deleteSelected = workspace.apply(envelope(WorkspaceCommand.DeleteObject(second.id), "delete-second"))
        assertTrue(deleteSelected.accepted)
        assertTrue(deleteSelected.snapshot.objects.isEmpty())
        assertTrue(deleteSelected.snapshot.anchors.isEmpty())
        assertNull(deleteSelected.snapshot.selectedObjectId)
        assertFalse(workspace.apply(envelope(WorkspaceCommand.DeleteObject("missing"), "delete-missing")).accepted)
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
