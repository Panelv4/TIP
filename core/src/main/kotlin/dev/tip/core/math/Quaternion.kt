package dev.tip.core.math

import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Unit quaternion. Multiplication composes right-to-left: (a * b).rotate(v) = a.rotate(b.rotate(v)). */
data class Quaternion(val w: Double, val x: Double, val y: Double, val z: Double) {
    operator fun times(other: Quaternion) = Quaternion(
        w * other.w - x * other.x - y * other.y - z * other.z,
        w * other.x + x * other.w + y * other.z - z * other.y,
        w * other.y - x * other.z + y * other.w + z * other.x,
        w * other.z + x * other.y - y * other.x + z * other.w,
    )

    fun normSquared(): Double = w * w + x * x + y * y + z * z
    fun normalized(): Quaternion {
        val n = sqrt(normSquared())
        return if (n <= 1e-12 || !n.isFinite()) IDENTITY else Quaternion(w / n, x / n, y / n, z / n)
    }

    fun conjugate() = Quaternion(w, -x, -y, -z)
    fun inverse(): Quaternion = conjugate() * (1.0 / normSquared().coerceAtLeast(1e-24))
    operator fun times(scale: Double) = Quaternion(w * scale, x * scale, y * scale, z * scale)

    fun rotate(vector: Vec3): Vec3 {
        val q = normalized()
        val u = Vec3(q.x, q.y, q.z)
        // Expanded q * (0,v) * q^-1; avoids temporary quaternion allocations.
        val uv = u.cross(vector)
        val uuv = u.cross(uv)
        return vector + uv * (2.0 * q.w) + uuv * 2.0
    }

    fun toRotationMatrixRowMajor(): DoubleArray {
        val q = normalized()
        val xx = q.x * q.x
        val yy = q.y * q.y
        val zz = q.z * q.z
        val xy = q.x * q.y
        val xz = q.x * q.z
        val yz = q.y * q.z
        val wx = q.w * q.x
        val wy = q.w * q.y
        val wz = q.w * q.z
        return doubleArrayOf(
            1.0 - 2.0 * (yy + zz), 2.0 * (xy - wz), 2.0 * (xz + wy),
            2.0 * (xy + wz), 1.0 - 2.0 * (xx + zz), 2.0 * (yz - wx),
            2.0 * (xz - wy), 2.0 * (yz + wx), 1.0 - 2.0 * (xx + yy),
        )
    }

    fun isFinite(): Boolean = w.isFinite() && x.isFinite() && y.isFinite() && z.isFinite()

    fun slerp(other: Quaternion, amount: Double): Quaternion {
        val t = amount.coerceIn(0.0, 1.0)
        val a = normalized()
        var b = other.normalized()
        var dot = a.w * b.w + a.x * b.x + a.y * b.y + a.z * b.z
        if (dot < 0.0) {
            b = b * -1.0
            dot = -dot
        }
        if (dot > 0.9995) {
            return Quaternion(
                a.w + t * (b.w - a.w),
                a.x + t * (b.x - a.x),
                a.y + t * (b.y - a.y),
                a.z + t * (b.z - a.z),
            ).normalized()
        }
        val theta = acos(dot.coerceIn(-1.0, 1.0))
        val sinTheta = sin(theta)
        if (kotlin.math.abs(sinTheta) < 1e-12) return a
        val wa = sin((1.0 - t) * theta) / sinTheta
        val wb = sin(t * theta) / sinTheta
        return (a * wa + b * wb).normalized()
    }

    private operator fun plus(other: Quaternion) = Quaternion(w + other.w, x + other.x, y + other.y, z + other.z)

    companion object {
        val IDENTITY = Quaternion(1.0, 0.0, 0.0, 0.0)

        fun fromAxisAngle(axis: Vec3, angleRadians: Double): Quaternion {
            val n = axis.norm()
            if (n <= 1e-12 || !angleRadians.isFinite()) return IDENTITY
            val half = angleRadians * 0.5
            val scale = sin(half) / n
            return Quaternion(cos(half), axis.x * scale, axis.y * scale, axis.z * scale).normalized()
        }

        /** Integrate an angular-velocity vector expressed in the local/body frame. */
        fun fromAngularVelocity(omegaRadiansPerSecond: Vec3, deltaSeconds: Double): Quaternion {
            val displacement = omegaRadiansPerSecond * deltaSeconds
            return fromAxisAngle(displacement, displacement.norm())
        }

        /** Convert a row-major proper rotation matrix into a normalized quaternion. */
        fun fromRotationMatrix(m: DoubleArray): Quaternion {
            require(m.size == 9)
            val m00 = m[0]; val m01 = m[1]; val m02 = m[2]
            val m10 = m[3]; val m11 = m[4]; val m12 = m[5]
            val m20 = m[6]; val m21 = m[7]; val m22 = m[8]
            val trace = m00 + m11 + m22
            val q = when {
                trace > 0.0 -> {
                    val s = sqrt(trace + 1.0) * 2.0
                    Quaternion(0.25 * s, (m21 - m12) / s, (m02 - m20) / s, (m10 - m01) / s)
                }
                m00 > m11 && m00 > m22 -> {
                    val s = sqrt(1.0 + m00 - m11 - m22) * 2.0
                    Quaternion((m21 - m12) / s, 0.25 * s, (m01 + m10) / s, (m02 + m20) / s)
                }
                m11 > m22 -> {
                    val s = sqrt(1.0 + m11 - m00 - m22) * 2.0
                    Quaternion((m02 - m20) / s, (m01 + m10) / s, 0.25 * s, (m12 + m21) / s)
                }
                else -> {
                    val s = sqrt(1.0 + m22 - m00 - m11) * 2.0
                    Quaternion((m10 - m01) / s, (m02 + m20) / s, (m12 + m21) / s, 0.25 * s)
                }
            }
            return q.normalized()
        }
    }
}
