package dev.tip.core

import dev.tip.core.math.RayPlaneIntersection
import dev.tip.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RayPlaneIntersectionTest {
    @Test
    fun forwardRayIntersectsPlaneAtExpectedPoint() {
        val point = RayPlaneIntersection.intersect(
            rayOrigin = Vec3.ZERO,
            rayDirection = Vec3(1.0, 0.5, 2.0),
            planePoint = Vec3(0.0, 0.0, 4.0),
            planeNormal = Vec3.UNIT_Z,
        )

        requireNotNull(point)
        assertEquals(2.0, point.x, 1e-12)
        assertEquals(1.0, point.y, 1e-12)
        assertEquals(4.0, point.z, 1e-12)
    }

    @Test
    fun rejectsParallelAndBehindCameraIntersections() {
        assertNull(
            RayPlaneIntersection.intersect(
                Vec3.ZERO,
                Vec3.UNIT_X,
                Vec3(0.0, 0.0, 1.0),
                Vec3.UNIT_Z,
            ),
        )
        assertNull(
            RayPlaneIntersection.intersect(
                Vec3.ZERO,
                Vec3.UNIT_Z,
                Vec3(0.0, 0.0, -1.0),
                Vec3.UNIT_Z,
            ),
        )
    }
}
