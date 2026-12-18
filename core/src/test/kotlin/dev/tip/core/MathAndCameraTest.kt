package dev.tip.core

import dev.tip.core.camera.CalibratedProjection
import dev.tip.core.camera.CalibrationSource
import dev.tip.core.camera.CameraFacing
import dev.tip.core.camera.CameraIntrinsics
import dev.tip.core.camera.ImageToViewTransform
import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec2
import dev.tip.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

class MathAndCameraTest {
    @Test
    fun quaternionRotationAndCompositionAreConsistent() {
        val quarterTurn = Quaternion.fromAxisAngle(Vec3.UNIT_Z, PI / 2.0)
        val rotated = quarterTurn.rotate(Vec3.UNIT_X)
        assertEquals(0.0, rotated.x, 1e-9)
        assertEquals(1.0, rotated.y, 1e-9)
        assertEquals(0.0, rotated.z, 1e-9)

        val composed = (quarterTurn * quarterTurn).rotate(Vec3.UNIT_X)
        assertEquals(-1.0, composed.x, 1e-9)
        assertEquals(0.0, composed.y, 1e-9)
    }

    @Test
    fun quaternionMatrixRoundTripPreservesOrientation() {
        val original = Quaternion.fromAxisAngle(Vec3(1.0, 2.0, -0.5), 0.81)
        val reconstructed = Quaternion.fromRotationMatrix(original.toRotationMatrixRowMajor())
        val vector = Vec3(0.3, -1.7, 2.1)
        val a = original.rotate(vector)
        val b = reconstructed.rotate(vector)
        assertEquals(a.x, b.x, 1e-9)
        assertEquals(a.y, b.y, 1e-9)
        assertEquals(a.z, b.z, 1e-9)
    }

    @Test
    fun rigidPoseRoundTripsPointCoordinates() {
        val pose = RigidPose(
            Vec3(1.2, -0.4, 2.0),
            Quaternion.fromAxisAngle(Vec3.UNIT_Y, 0.4),
        )
        val local = Vec3(0.1, 0.2, 1.4)
        val restored = pose.inverseTransformPoint(pose.transformPoint(local))
        assertEquals(local.x, restored.x, 1e-9)
        assertEquals(local.y, restored.y, 1e-9)
        assertEquals(local.z, restored.z, 1e-9)
    }

    @Test
    fun cameraProjectionAndRayRecoverKnownPoint() {
        val intrinsics = CameraIntrinsics(
            imageWidth = 1280,
            imageHeight = 720,
            fx = 900.0,
            fy = 910.0,
            cx = 640.0,
            cy = 360.0,
            source = CalibrationSource.CAMERA_CALIBRATION,
        )
        val point = Vec3(0.2, -0.1, 2.0)
        val pixel = intrinsics.project(point)
        assertNotNull(pixel)
        val ray = intrinsics.rayForPixel(pixel!!)
        val expected = point.normalized()
        assertEquals(expected.x, ray.x, 1e-9)
        assertEquals(expected.y, ray.y, 1e-9)
        assertEquals(expected.z, ray.z, 1e-9)
        assertNull(intrinsics.project(Vec3(0.0, 0.0, -1.0)))
    }

    @Test
    fun cameraProjectionAndInverseHandleRadialAndTangentialDistortion() {
        val intrinsics = CameraIntrinsics(
            imageWidth = 1920,
            imageHeight = 1080,
            fx = 1100.0,
            fy = 1090.0,
            cx = 960.0,
            cy = 540.0,
            distortion = listOf(-0.12, 0.03, 0.001, -0.002, 0.0),
        )
        val source = Vec3(0.7, -0.35, 1.8).normalized()
        val pixel = intrinsics.project(source)!!
        val recoveredRay = intrinsics.rayForPixel(pixel)
        assertEquals(source.x, recoveredRay.x, 1e-7)
        assertEquals(source.y, recoveredRay.y, 1e-7)
        assertEquals(source.z, recoveredRay.z, 1e-7)
    }

    @Test
    fun cameraFacingUsesTheCorrectSensorToDisplayRotationConvention() {
        val displayRotations = listOf(0, 90, 180, 270)
        val backRotations = listOf(90, 0, 270, 180)
        val frontRotations = listOf(270, 0, 90, 180)
        displayRotations.forEachIndexed { index, displayRotation ->
            assertEquals(backRotations[index], CameraFacing.BACK.relativeDisplayRotationDegrees(90, displayRotation))
            assertEquals(frontRotations[index], CameraFacing.FRONT.relativeDisplayRotationDegrees(270, displayRotation))
        }
    }

    @Test
    fun imageToViewTransformRoundTripsForEveryRightAngleRotation() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val transform = ImageToViewTransform.create(640, 480, rotation, 1280, 800)
            val source = Vec2(271.0, 193.0)
            val restored = transform.viewToImage(transform.imageToView(source))!!
            assertEquals("rotation=$rotation x", source.x, restored.x, 1e-9)
            assertEquals("rotation=$rotation y", source.y, restored.y, 1e-9)
        }
    }

    @Test
    fun mirroredImageTransformKeepsForwardAndInverseCoordinatesAligned() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val ordinary = ImageToViewTransform.create(640, 480, rotation, 1280, 800)
            val mirrored = ImageToViewTransform.create(
                640, 480, rotation, 1280, 800, mirrorHorizontally = true,
            )
            val source = Vec2(271.0, 193.0)
            val normalPoint = ordinary.imageToView(source)
            val mirroredPoint = mirrored.imageToView(source)
            val restored = mirrored.viewToImage(mirroredPoint)!!
            assertEquals("rotation=$rotation mirrored x", 1280.0 - normalPoint.x, mirroredPoint.x, 1e-9)
            assertEquals("rotation=$rotation mirrored y", normalPoint.y, mirroredPoint.y, 1e-9)
            assertEquals("rotation=$rotation inverse x", source.x, restored.x, 1e-9)
            assertEquals("rotation=$rotation inverse y", source.y, restored.y, 1e-9)
        }
    }

    @Test
    fun rawImageOrientedImageAndViewCoordinatesRoundTripForBothCameraFacings() {
        val rawWidth = 640
        val rawHeight = 480
        val source = Vec2(127.25, 311.75)
        for (rotation in listOf(0, 90, 180, 270)) {
            val viewWidth = if (rotation == 90 || rotation == 270) rawHeight else rawWidth
            val viewHeight = if (rotation == 90 || rotation == 270) rawWidth else rawHeight
            for (facing in CameraFacing.entries) {
                val transform = ImageToViewTransform.create(
                    rawWidth,
                    rawHeight,
                    rotation,
                    viewWidth,
                    viewHeight,
                    mirrorHorizontally = facing == CameraFacing.FRONT,
                )
                val oriented = transform.imageToOriented(source)
                val restoredRaw = transform.orientedToImage(oriented)
                val view = transform.imageToView(source)
                val restoredView = transform.viewToImage(view)!!
                val normalized = Vec2(source.x / rawWidth, source.y / rawHeight)
                val normalizedView = transform.normalizedImageToView(normalized)!!
                val restoredNormalized = transform.viewToNormalizedImage(normalizedView)!!
                assertEquals("rotation=$rotation facing=$facing raw x", source.x, restoredRaw.x, 1e-9)
                assertEquals("rotation=$rotation facing=$facing raw y", source.y, restoredRaw.y, 1e-9)
                assertEquals("rotation=$rotation facing=$facing view x", source.x, restoredView.x, 1e-9)
                assertEquals("rotation=$rotation facing=$facing view y", source.y, restoredView.y, 1e-9)
                assertEquals("rotation=$rotation facing=$facing normalized x", normalized.x, restoredNormalized.x, 1e-9)
                assertEquals("rotation=$rotation facing=$facing normalized y", normalized.y, restoredNormalized.y, 1e-9)

                val expectedX = if (facing == CameraFacing.FRONT) viewWidth - oriented.x else oriented.x
                assertEquals("rotation=$rotation facing=$facing orientation x", expectedX, view.x, 1e-9)
                assertEquals("rotation=$rotation facing=$facing orientation y", oriented.y, view.y, 1e-9)
            }
        }
    }

    @Test
    fun relativeRotationIsDefinedForEverySensorDisplayAndFacingCombination() {
        for (sensor in listOf(0, 90, 180, 270)) {
            for (display in listOf(0, 90, 180, 270)) {
                val back = CameraFacing.BACK.relativeDisplayRotationDegrees(sensor, display)
                val front = CameraFacing.FRONT.relativeDisplayRotationDegrees(sensor, display)
                assertTrue("back sensor=$sensor display=$display", back in setOf(0, 90, 180, 270))
                assertTrue("front sensor=$sensor display=$display", front in setOf(0, 90, 180, 270))
                assertEquals((sensor - display + 360) % 360, back)
                assertEquals((sensor + display) % 360, front)
            }
        }
    }

    @Test
    fun calibratedOpenGlProjectionAndViewMatrixMatchCameraPixelTransform() {
        val intrinsics = CameraIntrinsics(
            imageWidth = 640,
            imageHeight = 480,
            fx = 470.0,
            fy = 465.0,
            cx = 319.5,
            cy = 239.5,
            skew = 0.35,
        )
        val cameraPose = RigidPose(
            Vec3(0.4, -0.25, 0.3),
            Quaternion.fromAxisAngle(Vec3(0.3, 0.7, -0.2), 0.28),
        )
        val cameraPoint = Vec3(0.22, -0.14, 2.6)
        val worldPoint = cameraPose.transformPoint(cameraPoint)

        for (rotation in listOf(0, 90, 180, 270)) {
            val transform = ImageToViewTransform.create(640, 480, rotation, 1280, 800)
            val projection = CalibratedProjection.openGlMatrix(intrinsics, transform)
            val view = CalibratedProjection.viewMatrix(cameraPose)
            val actual = CalibratedProjection.projectToView(multiply4(projection, view), worldPoint, transform)!!
            val expected = transform.imageToView(intrinsics.project(cameraPoint)!!)
            assertEquals("rotation=$rotation x", expected.x, actual.x, 1e-3)
            assertEquals("rotation=$rotation y", expected.y, actual.y, 1e-3)

            val translatedPose = cameraPose.copy(position = cameraPose.position + Vec3(0.12, 0.0, 0.0))
            val movedProjection = multiply4(projection, CalibratedProjection.viewMatrix(translatedPose))
            val movedCameraPoint = translatedPose.inverseTransformPoint(worldPoint)
            val movedActual = CalibratedProjection.projectToView(movedProjection, worldPoint, transform)!!
            val movedExpected = transform.imageToView(intrinsics.project(movedCameraPoint)!!)
            assertEquals("translated rotation=$rotation x", movedExpected.x, movedActual.x, 1e-3)
            assertEquals("translated rotation=$rotation y", movedExpected.y, movedActual.y, 1e-3)
            assertTrue("camera translation should move the projected world point", movedActual != actual)
        }
    }

    @Test
    fun mirroredCalibratedProjectionMatchesMirroredImageTransform() {
        val intrinsics = CameraIntrinsics(
            imageWidth = 640,
            imageHeight = 480,
            fx = 470.0,
            fy = 465.0,
            cx = 319.5,
            cy = 239.5,
        )
        val cameraPoint = Vec3(0.22, -0.14, 2.6)
        for (rotation in listOf(0, 90, 180, 270)) {
            val transform = ImageToViewTransform.create(
                640, 480, rotation, 1280, 800, mirrorHorizontally = true,
            )
            val projection = CalibratedProjection.openGlMatrix(intrinsics, transform)
            val actual = CalibratedProjection.projectToView(projection, cameraPoint, transform)!!
            val expected = transform.imageToView(intrinsics.project(cameraPoint)!!)
            assertEquals("mirrored rotation=$rotation x", expected.x, actual.x, 1e-3)
            assertEquals("mirrored rotation=$rotation y", expected.y, actual.y, 1e-3)
        }
    }

    @Test
    fun centerCropTransformMapsTheImageCenterToTheViewCenter() {
        val transform = ImageToViewTransform.create(640, 480, 0, 1280, 800)
        val center = transform.imageToView(Vec2(320.0, 240.0))
        assertEquals(640.0, center.x, 1e-9)
        assertEquals(400.0, center.y, 1e-9)
        assertTrue(transform.viewToImage(Vec2(0.0, 0.0)) != null)
    }

    private fun multiply4(a: FloatArray, b: FloatArray): FloatArray {
        val result = FloatArray(16)
        for (column in 0..3) {
            for (row in 0..3) {
                var value = 0f
                for (k in 0..3) value += a[k * 4 + row] * b[column * 4 + k]
                result[column * 4 + row] = value
            }
        }
        return result
    }
}
