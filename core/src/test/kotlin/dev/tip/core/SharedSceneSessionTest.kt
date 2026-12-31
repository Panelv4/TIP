package dev.tip.core

import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.scene.SharedSceneSession
import dev.tip.core.tracking.TimedPose
import dev.tip.core.tracking.TrackingState
import dev.tip.core.workspace.AgentCommandEnvelope
import dev.tip.core.workspace.SpatialObjectKind
import dev.tip.core.workspace.WorkspaceCommand
import dev.tip.core.workspace.WorkspaceState
import dev.tip.core.workspace.WORKSPACE_PROTOCOL_VERSION
import org.junit.Assert.*
import org.junit.Test

class SharedSceneSessionTest {
    private fun sample(t: Long, tracked: Boolean = true) = TimedPose(
        t, RigidPose.IDENTITY, tracked, tracked, if (tracked) 0.9 else 0.0,
        if (tracked) TrackingState.TRACKING else TrackingState.LOST,
    )

    private fun command(workspace: WorkspaceState, op: WorkspaceCommand) =
        workspace.apply(AgentCommandEnvelope(WORKSPACE_PROTOCOL_VERSION, "test", 1L, op))

    private fun trackedWorkspace() = WorkspaceState().also {
        it.createObject(
            SpatialObjectKind.CUBE,
            RigidPose(Vec3(1.0, 2.0, 3.0), Quaternion.IDENTITY),
            1L,
            dimensions = Vec3(0.2, 0.3, 0.4),
        )
        it.updateTracking(TrackingState.TRACKING, 0.9)
    }

    private fun assertVec(expected: Vec3, actual: Vec3) {
        assertEquals(expected.x, actual.x, 1e-9)
        assertEquals(expected.y, actual.y, 1e-9)
        assertEquals(expected.z, actual.z, 1e-9)
    }

    @Test
    fun oneObjectAppearsInTwoExplicitViewsWithSameIdentity() {
        val w = trackedWorkspace()
        val session = SharedSceneSession()
        assertTrue(session.publish(w.snapshot(), sample(1L)))
        val first = session.view(session.sessionId, RigidPose.IDENTITY, 1L)!!.objects.single()
        val rotation = Quaternion.fromAxisAngle(Vec3.UNIT_Z, Math.PI / 2)
        val other = session.view(
            session.sessionId,
            RigidPose(Vec3(5.0, 0.0, 0.0), rotation),
            1L,
        )!!.objects.single()
        assertEquals(first.id, other.id)
        assertVec(Vec3(1.0, 2.0, 3.0), first.pose.position)
        assertVec(Vec3(3.0, 1.0, 3.0), other.pose.position)
        assertVec(Vec3.UNIT_Y, other.pose.orientation.rotate(Vec3.UNIT_X))
        assertEquals(first.dimensions, other.dimensions)
    }

    @Test
    fun newFramesReplaceMoveResizeAndDeleteWithoutResurrection() {
        val w = trackedWorkspace()
        val session = SharedSceneSession()
        val old = w.snapshot()
        val id = old.objects.single().id
        session.publish(old, sample(1L))
        command(w, WorkspaceCommand.MoveObject(id, RigidPose(Vec3(4.0, 5.0, 6.0), Quaternion.IDENTITY)))
        command(w, WorkspaceCommand.ResizeObject(id, Vec3(2.0, 3.0, 4.0)))
        session.publish(w.snapshot(), sample(2L))
        val moved = session.view(session.sessionId, RigidPose.IDENTITY, 2L)!!.objects.single()
        assertEquals(id, moved.id)
        assertVec(Vec3(4.0, 5.0, 6.0), moved.pose.position)
        assertVec(Vec3(0.4, 0.9, 1.6), moved.dimensions)
        command(w, WorkspaceCommand.DeleteObject(id))
        assertTrue(session.publish(w.snapshot(), sample(3L)))
        assertFalse(session.publish(old, sample(2L)))
        assertFalse(session.publish(old, sample(3L)))
        assertTrue(session.view(session.sessionId, RigidPose.IDENTITY, 3L)!!.objects.isEmpty())
    }

    @Test
    fun staleFutureAndWrongMapFramesNeverRender() {
        val session = SharedSceneSession(10L)
        val w = trackedWorkspace()
        session.publish(w.snapshot(), sample(20L))
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 19L))
        assertNotNull(session.view(session.sessionId, RigidPose.IDENTITY, 30L))
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 31L))
        val next = SharedSceneSession()
        next.publish(w.snapshot(), sample(21L))
        assertNotEquals(session.sessionId, next.sessionId)
        assertNull(next.view(session.sessionId, RigidPose.IDENTITY, 21L))
    }

    @Test
    fun lostTrackingImmediatelyHidesThenNewValidSampleRecovers() {
        val session = SharedSceneSession()
        val w = trackedWorkspace()
        session.publish(w.snapshot(), sample(1L))
        assertNotNull(session.view(session.sessionId, RigidPose.IDENTITY, 1L))
        assertTrue(session.publish(w.snapshot(), sample(2L, false)))
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 2L))
        assertFalse(session.publish(w.snapshot(), sample(1L)))
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 2L))
        session.publish(w.snapshot(), sample(3L))
        assertNotNull(session.view(session.sessionId, RigidPose.IDENTITY, 3L))
    }

    @Test
    fun unusableTransformsAndUntrackedAnchorsAreNotRendered() {
        val session = SharedSceneSession()
        val w = trackedWorkspace()
        session.publish(w.snapshot(), sample(1L))
        assertNull(session.view(session.sessionId, RigidPose(Vec3.ZERO, Quaternion(0.0, 0.0, 0.0, 0.0)), 1L))
        assertNull(session.view(session.sessionId, RigidPose(Vec3(Double.NaN, 0.0, 0.0), Quaternion.IDENTITY), 1L))
        w.updateTracking(TrackingState.DEGRADED, 0.3)
        session.publish(w.snapshot(), sample(2L))
        assertTrue(session.view(session.sessionId, RigidPose.IDENTITY, 2L)!!.objects.isEmpty())
    }

    @Test
    fun closingInvalidatesTheSessionPermanently() {
        val session = SharedSceneSession()
        val w = trackedWorkspace()
        session.publish(w.snapshot(), sample(1L))
        session.close()
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 1L))
        assertFalse(session.publish(w.snapshot(), sample(2L)))
        assertNull(session.view(session.sessionId, RigidPose.IDENTITY, 2L))
    }
}
