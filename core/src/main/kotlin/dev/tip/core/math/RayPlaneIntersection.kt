package dev.tip.core.math

import kotlin.math.abs

/** Small geometry primitive used by direct-manipulation gestures against a camera-facing plane. */
object RayPlaneIntersection {
    /**
     * Intersect a forward ray with a plane. Returns null for parallel, invalid, or behind-origin
     * intersections rather than allowing a gesture to send an object to an arbitrary location.
     */
    fun intersect(
        rayOrigin: Vec3,
        rayDirection: Vec3,
        planePoint: Vec3,
        planeNormal: Vec3,
        epsilon: Double = 1e-8,
    ): Vec3? {
        if (!rayOrigin.isFinite() || !rayDirection.isFinite() || !planePoint.isFinite() ||
            !planeNormal.isFinite() || !epsilon.isFinite() || epsilon <= 0.0
        ) return null

        val directionLength = rayDirection.norm()
        val normalLength = planeNormal.norm()
        if (directionLength <= epsilon || normalLength <= epsilon) return null
        val direction = rayDirection / directionLength
        val normal = planeNormal / normalLength
        val denominator = direction.dot(normal)
        if (abs(denominator) <= epsilon) return null

        val distance = (planePoint - rayOrigin).dot(normal) / denominator
        if (!distance.isFinite() || distance <= epsilon) return null
        val point = rayOrigin + direction * distance
        return point.takeIf { it.isFinite() }
    }
}
