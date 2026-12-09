package com.fieldsurvey.core

import org.junit.Assert.assertEquals
import org.junit.Test

class LensRoleTest {
    // Galaxy S22+ class phone: 13 mm ultra-wide, 23 mm main, 69 mm (3x) tele
    @Test fun namesEachLensFromItsFocalLengthRatio() {
        assertEquals("wide", LensRole.of(13.0, 23.0))
        assertEquals("main", LensRole.of(23.0, 23.0))
        assertEquals("tele", LensRole.of(69.0, 23.0))
        assertEquals("main", LensRole.of(28.0, 23.0))   // a slightly longer second "main"-class lens is not called tele
    }

    @Test fun labelSaysWhenThePhoneDoesNotReport() {
        assertEquals("tele 69 mm", LensRole.label(69.4, 23.0))
        assertEquals("lens not reported", LensRole.label(null, 23.0))
        assertEquals("lens not reported", LensRole.label(69.0, null))
        assertEquals("lens not reported", LensRole.label(69.0, 0.0))
    }
}
