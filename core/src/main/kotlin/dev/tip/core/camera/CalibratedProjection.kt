package dev.tip.core.camera

import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec2
import dev.tip.core.math.Vec3

/** OpenGL clip-space matrices for a +Z-forward pinhole camera and the shared image/view affine. */
object CalibratedProjection {
    /**
     * Returns a column-major OpenGL projection matrix. It projects the calibrated raw image into
     * the same rotated, center-cropped viewport used by the camera background and touch inverse.
     */
    fun openGlMatrix(
        intrinsics: CameraIntrinsics,
        transform: ImageToViewTransform,
        near: Double = 0.03,
        far: Double = 100.0,
    ): FloatArray {
        require(transform.imageWidth == intrinsics.imageWidth && transform.imageHeight == intrinsics.imageHeight)
        require(near.isFinite() && far.isFinite() && near > 0.0 && far > near)
        val width = transform.viewWidth.toDouble()
        val height = transform.viewHeight.toDouble()
        val matrix = FloatArray(16)
        matrix[0] = (2.0 * transform.a * intrinsics.fx / width).toFloat()
        matrix[1] = (-2.0 * transform.d * intrinsics.fx / height).toFloat()
        matrix[4] = (2.0 * (transform.a * intrinsics.skew + transform.b * intrinsics.fy) / width).toFloat()
        matrix[5] = (-2.0 * (transform.d * intrinsics.skew + transform.e * intrinsics.fy) / height).toFloat()
        matrix[8] = (2.0 * (transform.a * intrinsics.cx + transform.b * intrinsics.cy + transform.c) / width - 1.0).toFloat()
        matrix[9] = (1.0 - 2.0 * (transform.d * intrinsics.cx + transform.e * intrinsics.cy + transform.f) / height).toFloat()
        matrix[10] = ((far + near) / (far - near)).toFloat()
        matrix[11] = 1f
        matrix[14] = (-2.0 * far * near / (far - near)).toFloat()
        return matrix
    }

    /** Column-major world-to-camera matrix for a pose that maps camera coordinates into world. */
    fun viewMatrix(cameraPose: RigidPose): FloatArray {
        require(cameraPose.isFinite())
        val inverseOrientation = cameraPose.orientation.normalized().conjugate()
        val rotation = inverseOrientation.toRotationMatrixRowMajor()
        val translation = inverseOrientation.rotate(-cameraPose.position)
        return floatArrayOf(
            rotation[0].toFloat(), rotation[3].toFloat(), rotation[6].toFloat(), 0f,
            rotation[1].toFloat(), rotation[4].toFloat(), rotation[7].toFloat(), 0f,
            rotation[2].toFloat(), rotation[5].toFloat(), rotation[8].toFloat(), 0f,
            translation.x.toFloat(), translation.y.toFloat(), translation.z.toFloat(), 1f,
        )
    }

    /** Apply a column-major 4x4 matrix and divide by clip w; null if the point cannot be projected. */
    fun projectToView(matrix: FloatArray, point: Vec3, transform: ImageToViewTransform): Vec2? {
        require(matrix.size == 16)
        if (!point.isFinite()) return null
        val x = point.x.toFloat()
        val y = point.y.toFloat()
        val z = point.z.toFloat()
        val clipX = matrix[0] * x + matrix[4] * y + matrix[8] * z + matrix[12]
        val clipY = matrix[1] * x + matrix[5] * y + matrix[9] * z + matrix[13]
        val clipW = matrix[3] * x + matrix[7] * y + matrix[11] * z + matrix[15]
        if (!clipW.isFinite() || clipW <= 1e-8f) return null
        val ndcX = clipX / clipW
        val ndcY = clipY / clipW
        return Vec2(
            (ndcX.toDouble() + 1.0) * 0.5 * transform.viewWidth,
            (1.0 - ndcY.toDouble()) * 0.5 * transform.viewHeight,
        )
    }
}
