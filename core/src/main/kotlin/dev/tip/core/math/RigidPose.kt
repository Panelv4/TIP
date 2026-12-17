package dev.tip.core.math

/** A pose maps coordinates in a local frame into the parent/world frame. */
data class RigidPose(val position: Vec3, val orientation: Quaternion) {
    fun transformPoint(localPoint: Vec3): Vec3 = position + orientation.rotate(localPoint)
    fun transformDirection(localDirection: Vec3): Vec3 = orientation.rotate(localDirection)
    fun inverseTransformPoint(worldPoint: Vec3): Vec3 = orientation.conjugate().rotate(worldPoint - position)
    fun isFinite(): Boolean = position.isFinite() && orientation.isFinite()

    companion object {
        val IDENTITY = RigidPose(Vec3.ZERO, Quaternion.IDENTITY)
    }
}
