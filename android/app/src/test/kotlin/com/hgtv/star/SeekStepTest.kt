// SPDX-License-Identifier: GPL-3.0-only
package com.hgtv.star

import org.junit.Assert.assertEquals
import org.junit.Test

class SeekStepTest {
    @Test fun holdingTheKeyAcceleratesInThreeTiers() {
        assertEquals(10000, seekStep(0))
        assertEquals(10000, seekStep(4))
        assertEquals(30000, seekStep(5))
        assertEquals(30000, seekStep(14))
        assertEquals(60000, seekStep(15))
    }
}
