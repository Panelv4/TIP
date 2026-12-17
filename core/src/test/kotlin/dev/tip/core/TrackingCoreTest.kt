package dev.tip.core

import dev.tip.core.math.Quaternion
import dev.tip.core.camera.CameraFacing
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3
import dev.tip.core.tracking.GyroTimeline
import dev.tip.core.tracking.PoseHistory
import dev.tip.core.tracking.TimedPose
import dev.tip.core.tracking.CameraImuTransform
import dev.tip.core.tracking.CameraTimestampDomain
import dev.tip.core.tracking.TimestampAlignment
import dev.tip.core.tracking.TrackingState
import dev.tip.core.tracking.TrackingStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class TrackingCoreTest {
    @Test
    fun gyroTimelineIntegratesAndInterpolatesTimestampedRotation() {
        val timeline = GyroTimeline()
        val omega = Vec3(0.0, 0.0, PI / 2.0)
        assertTrue(timeline.add(1_000_000_000L, omega, accuracy = 3))
        assertTrue(timeline.add(1_100_000_000L, omega, accuracy = 3))
        assertFalse(timeline.add(1_050_000_000L, omega, accuracy = 3))

        val middle = timeline.orientationAt(1_050_000_000L)
        assertNotNull(middle)
        val rotated = middle!!.worldFromDevice.rotate(Vec3.UNIT_X)
        assertEquals(kotlin.math.sin(PI / 40.0), rotated.y, 1e-6)
        assertEquals(50_000_000L, middle.nearestSampleDeltaNs)
        assertNull(timeline.orientationAt(2_000_000_000L))
    }

    @Test
    fun gyroTimelineDoesNotIntegrateAcrossLargeUnknownGap() {
        val timeline = GyroTimeline(maximumInterpolationGapNs = 100_000_000L)
        timeline.add(1_000_000_000L, Vec3(0.0, 0.0, 2.0), 2)
        timeline.add(1_500_000_000L, Vec3(0.0, 0.0, 2.0), 2)
        val afterGap = timeline.orientationAt(1_500_000_000L)!!
        assertEquals(1.0, afterGap.worldFromDevice.w, 1e-9)
        assertNull(timeline.orientationAt(1_250_000_000L))
    }

    @Test
    fun poseHistoryInterpolatesOnlyValidPoseSegments() {
        val history = PoseHistory()
        history.add(
            TimedPose(1_000_000_000L, RigidPose(Vec3.ZERO, Quaternion.IDENTITY), true, true, 0.8, TrackingState.TRACKING),
        )
        history.add(
            TimedPose(1_100_000_000L, RigidPose(Vec3(2.0, 0.0, 0.0), Quaternion.IDENTITY), true, true, 0.6, TrackingState.TRACKING),
        )
        val middle = history.nearest(1_050_000_000L)!!
        assertEquals(1.0, middle.pose.position.x, 1e-9)
        assertEquals(0.7, middle.confidence, 1e-9)
        assertTrue(middle.positionValid)

        history.add(
            TimedPose(1_200_000_000L, RigidPose(Vec3(3.0, 0.0, 0.0), Quaternion.IDENTITY), false, true, 0.0, TrackingState.LOST),
        )
        val nearLost = history.nearest(1_180_000_000L)!!
        assertFalse(nearLost.positionValid)
    }

    @Test
    fun frontAndRearCameraMountsUseOppositeOpticalAxes() {
        val rear = CameraImuTransform.deviceFromCamera(90, CameraFacing.BACK)
        val front = CameraImuTransform.deviceFromCamera(90, CameraFacing.FRONT)
        assertEquals(-1.0, rear.rotate(Vec3.UNIT_Z).z, 1e-9)
        assertEquals(1.0, front.rotate(Vec3.UNIT_Z).z, 1e-9)
    }

    @Test
    fun cameraImuRelativeOrientationIsIdentityAtOriginAndFollowsDeviceDelta() {
        val mount = CameraImuTransform.deviceFromRearCamera(90)
        val origin = Quaternion.fromAxisAngle(Vec3.UNIT_Z, 0.35)
        val deviceDelta = Quaternion.fromAxisAngle(Vec3.UNIT_Y, 0.2)
        val atTime = origin * deviceDelta
        val atOrigin = CameraImuTransform.cameraOrientationFromDeviceSamples(origin, origin, mount)
        assertEquals(1.0, atOrigin.w, 1e-9)
        assertEquals(0.0, atOrigin.x, 1e-9)

        val cameraDelta = CameraImuTransform.cameraOrientationFromDeviceSamples(origin, atTime, mount)
        val expected = mount.conjugate() * deviceDelta * mount
        val testVector = Vec3(0.4, -0.2, 0.7)
        val actualRotated = cameraDelta.rotate(testVector)
        val expectedRotated = expected.rotate(testVector)
        assertEquals(expectedRotated.x, actualRotated.x, 1e-9)
        assertEquals(expectedRotated.y, actualRotated.y, 1e-9)
        assertEquals(expectedRotated.z, actualRotated.z, 1e-9)
    }

    @Test
    fun unknownCameraClockNeverProducesFabricatedSensorSkew() {
        val unknown = TimestampAlignment.compareCameraAndSensor(
            1_000_000_000L,
            995_000_000L,
            CameraTimestampDomain.UNKNOWN,
        )
        assertFalse(unknown.comparable)
        assertNull(unknown.skewNs)

        val realtime = TimestampAlignment.compareCameraAndSensor(
            1_000_000_000L,
            995_000_000L,
            CameraTimestampDomain.REALTIME,
        )
        assertTrue(realtime.comparable)
        assertEquals(5_000_000L, realtime.skewNs)
    }

    @Test
    fun trackingStateMachineMakesLossAndRecoveryVisible() {
        val machine = TrackingStateMachine()
        machine.beginSession()
        val initialized = machine.update(120, 80, 50, poseValid = true, initializationComplete = true)
        assertEquals(TrackingState.TRACKING, initialized.state)
        assertTrue(initialized.positionValid)

        val degraded = machine.update(100, 25, 6, poseValid = false)
        assertEquals(TrackingState.DEGRADED, degraded.state)
        assertFalse(degraded.positionValid)
        machine.update(100, 20, 5, poseValid = false)
        val lost = machine.update(100, 10, 2, poseValid = false)
        assertEquals(TrackingState.LOST, lost.state)
        assertEquals(1L, lost.lossEvents)

        assertEquals(TrackingState.RECOVERING, machine.update(100, 60, 35, poseValid = true).state)
        assertEquals(TrackingState.RECOVERING, machine.update(100, 60, 35, poseValid = true).state)
        val recovered = machine.update(100, 60, 35, poseValid = true)
        assertEquals(TrackingState.TRACKING, recovered.state)
        assertTrue(recovered.positionValid)
        assertEquals(1L, recovered.recoveryEvents)
    }
}
