package com.fieldsurvey.core

import kotlin.math.acos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Unit quaternion (w, x, y, z) describing the device->world rotation reported by Android's rotation vector sensors.
 * World frame: X=East, Y=magnetic North, Z=Up (Android sensor convention).
 */
data class Quaternion(val w: Double, val x: Double, val y: Double, val z: Double) {
    fun normalized(): Quaternion {
        val n = sqrt(w * w + x * x + y * y + z * z)
        return if (n == 0.0) Quaternion(1.0, 0.0, 0.0, 0.0) else Quaternion(w / n, x / n, y / n, z / n)
    }

    /** Row-major 3x3 matrix, identical in layout/meaning to SensorManager.getRotationMatrixFromVector (device -> world). */
    fun toRotationMatrix(): DoubleArray {
        val q = normalized()
        val w = q.w; val x = q.x; val y = q.y; val z = q.z
        return doubleArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
            2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
            2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
        )
    }

    companion object {
        /** Row-major 3x3 rotation matrix -> unit quaternion (Shepperd's method). */
        fun fromRotationMatrix(m: DoubleArray): Quaternion {
            require(m.size == 9)
            val trace = m[0] + m[4] + m[8]
            val q = when {
                trace > 0 -> {
                    val s = sqrt(trace + 1.0) * 2
                    Quaternion(0.25 * s, (m[7] - m[5]) / s, (m[2] - m[6]) / s, (m[3] - m[1]) / s)
                }
                m[0] > m[4] && m[0] > m[8] -> {
                    val s = sqrt(1.0 + m[0] - m[4] - m[8]) * 2
                    Quaternion((m[7] - m[5]) / s, 0.25 * s, (m[1] + m[3]) / s, (m[2] + m[6]) / s)
                }
                m[4] > m[8] -> {
                    val s = sqrt(1.0 + m[4] - m[0] - m[8]) * 2
                    Quaternion((m[2] - m[6]) / s, (m[1] + m[3]) / s, 0.25 * s, (m[5] + m[7]) / s)
                }
                else -> {
                    val s = sqrt(1.0 + m[8] - m[0] - m[4]) * 2
                    Quaternion((m[3] - m[1]) / s, (m[2] + m[6]) / s, (m[5] + m[7]) / s, 0.25 * s)
                }
            }
            return q.normalized()
        }

        /** From SensorEvent.values of TYPE_ROTATION_VECTOR: (x*sin(t/2), y*sin(t/2), z*sin(t/2)[, cos(t/2)]). */
        fun fromRotationVector(x: Float, y: Float, z: Float, w: Float?): Quaternion {
            val ww = w?.toDouble() ?: sqrt(max(0.0, 1.0 - (x * x + y * y + z * z).toDouble()))
            return Quaternion(ww, x.toDouble(), y.toDouble(), z.toDouble()).normalized()
        }

        fun slerp(a: Quaternion, b0: Quaternion, t: Double): Quaternion {
            var b = b0
            var dot = a.w * b.w + a.x * b.x + a.y * b.y + a.z * b.z
            if (dot < 0.0) { b = Quaternion(-b.w, -b.x, -b.y, -b.z); dot = -dot }
            if (dot > 0.9995) {
                return Quaternion(a.w + t * (b.w - a.w), a.x + t * (b.x - a.x), a.y + t * (b.y - a.y), a.z + t * (b.z - a.z)).normalized()
            }
            val theta0 = acos(dot.coerceIn(-1.0, 1.0))
            val s0 = sin(theta0)
            val sa = sin((1 - t) * theta0) / s0
            val sb = sin(t * theta0) / s0
            return Quaternion(sa * a.w + sb * b.w, sa * a.x + sb * b.x, sa * a.y + sb * b.y, sa * a.z + sb * b.z).normalized()
        }
    }
}
