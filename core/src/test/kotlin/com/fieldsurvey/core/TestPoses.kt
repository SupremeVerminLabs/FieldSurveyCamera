package com.fieldsurvey.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Test-only helpers to build device->world rotation matrices from a desired camera pose (portrait, roll about the optical axis). */
object TestPoses {
    private fun rad(d: Double) = d * PI / 180.0
    private fun cross(a: DoubleArray, b: DoubleArray) = doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun dot(a: DoubleArray, b: DoubleArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun rodrigues(v: DoubleArray, k: DoubleArray, t: Double): DoubleArray {
        val c = cross(k, v); val d = dot(k, v)
        return DoubleArray(3) { v[it] * cos(t) + c[it] * sin(t) + k[it] * d * (1 - cos(t)) }
    }

    fun portraitMatrix(heading: Double, elevation: Double, roll: Double = 0.0): DoubleArray {
        val h = rad(heading); val e = rad(elevation)
        val a = doubleArrayOf(sin(h) * cos(e), cos(h) * cos(e), sin(e))
        val up0 = doubleArrayOf(-sin(h) * sin(e), -cos(h) * sin(e), cos(e))
        val z = doubleArrayOf(-a[0], -a[1], -a[2])
        val right0 = cross(up0, z)
        val right = rodrigues(right0, a, rad(roll)); val up = rodrigues(up0, a, rad(roll))
        return doubleArrayOf(right[0], up[0], z[0], right[1], up[1], z[1], right[2], up[2], z[2])
    }

    fun quaternionOf(r: DoubleArray) = Quaternion.fromRotationMatrix(r)
}
