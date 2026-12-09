package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SensorWindowTest {
    private val ms = 1_000_000L
    private fun sample(tMs: Long, bearing: Double, elev: Double = 0.0, acc: Int = 3) =
        OrientationSample(tMs * ms, TestPoses.quaternionOf(TestPoses.portraitMatrix(bearing, elev, 0.0)), acc)

    private fun bearingOf(q: Quaternion): Double =
        CameraPose.compute(q.normalized().toRotationMatrix(), ScreenRotation.ROT_0).bearingDeg!!

    @Test fun emptyHistoryHasNoMean() {
        val h = SensorHistory()
        assertNull(h.mean(0)); assertNull(h.spreadDeg(0))
    }

    @Test fun meanOfIdenticalSamplesIsThatSample() {
        val h = SensorHistory(); for (i in 0 until 20) h.add(sample(i * 10L, 123.0, 20.0))
        val m = h.mean(0)!!
        assertEquals(123.0, bearingOf(m.quaternion), 0.01)
        assertEquals(0.0, h.spreadDeg(0)!!, 0.01)
    }

    @Test fun meanOnlyUsesTheWindow() {
        val h = SensorHistory(); for (i in 0 until 100) h.add(sample(i * 10L, if (i < 50) 10.0 else 20.0))
        assertEquals(20.0, bearingOf(h.mean(600 * ms)!!.quaternion), 0.01)     // samples from t >= 600 ms are all 20 degrees
        assertEquals(15.0, bearingOf(h.mean(0)!!.quaternion), 0.2)
    }

    @Test fun meanAcrossNorthIsNorthNotSouth() {
        val h = SensorHistory()
        for (i in 0 until 10) h.add(sample(i * 10L, if (i % 2 == 0) 359.0 else 1.0))
        val b = bearingOf(h.mean(0)!!.quaternion)
        assertTrue("mean bearing $b", b < 0.2 || b > 359.8)
    }

    @Test fun quaternionSignFlipsDoNotCancelTheMean() {
        // q and -q are the same rotation; a stream that flips sign must still average to that rotation
        val h = SensorHistory()
        for (i in 0 until 10) {
            val q = TestPoses.quaternionOf(TestPoses.portraitMatrix(77.0, 5.0, 0.0))
            h.add(OrientationSample(i * 10 * ms, if (i % 2 == 0) q else Quaternion(-q.w, -q.x, -q.y, -q.z), 3))
        }
        assertEquals(77.0, bearingOf(h.mean(0)!!.quaternion), 0.05)
    }

    @Test fun spreadIsTheLargestAngleFromTheMean() {
        val h = SensorHistory()
        for (i in 0 until 10) h.add(sample(i * 10L, if (i % 2 == 0) 100.0 else 102.0))
        assertEquals(1.0, h.spreadDeg(0)!!, 0.1)
    }

    @Test fun meanKeepsTheWorstAccuracyInTheWindow() {
        val h = SensorHistory()
        h.add(sample(0, 10.0, acc = 3)); h.add(sample(10, 10.0, acc = 1)); h.add(sample(20, 10.0, acc = 3))
        assertEquals(1, h.mean(0)!!.accuracy)
    }
}
