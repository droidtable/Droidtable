// SPDX-License-Identifier: GPL-3.0-or-later
package darkdroid.storage

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IlluminantsTest {
    @Test
    fun daylightAt6500KelvinIsD65() {
        assertArrayEquals(floatArrayOf(0.3128f, 0.3292f), Illuminants.daylightXy(6504f), 5e-4f)
        assertArrayEquals(floatArrayOf(0f, -0.275f), Illuminants.daylightXy(3000f), 0f)
    }

    @Test
    fun planckianAt2856KelvinIsIlluminantA() {
        assertArrayEquals(floatArrayOf(0.4476f, 0.4074f), Illuminants.blackbodyXy(2856f), 1e-3f)
        assertArrayEquals(floatArrayOf(0f, 0f), Illuminants.blackbodyXy(1000f), 0f)
    }

    @Test
    fun standardIlluminantsHaveFixedChromaticities() {
        assertArrayEquals(floatArrayOf(0.34567f, 0.35850f), Illuminants.toXy(Illuminants.PIPE, 0f, 0, 0), 0f)
        assertArrayEquals(floatArrayOf(1f / 3f, 1f / 3f), Illuminants.toXy(Illuminants.E, 0f, 0, 0), 0f)
        assertArrayEquals(floatArrayOf(0.31292f, 0.32933f), Illuminants.toXy(Illuminants.F, 0f, 6, 0), 0f)
        assertArrayEquals(floatArrayOf(0.3118f, 0.3236f), Illuminants.toXy(Illuminants.LED, 0f, 0, 4), 0f)
        assertNull(Illuminants.toXy(Illuminants.CUSTOM, 5000f, 0, 0))
        assertNull(Illuminants.toXy(Illuminants.CAMERA, 5000f, 0, 0))
        assertNull(Illuminants.toXy(Illuminants.F, 0f, 12, 0))
        // daylight below 4000 K falls back to the Planckian locus
        assertArrayEquals(Illuminants.blackbodyXy(3000f), Illuminants.toXy(Illuminants.D, 3000f, 0, 0), 0f)
    }

    @Test
    fun temperaturesRoundTripThroughTheLocus() {
        val d = Illuminants.daylightXy(5500f)
        assertEquals(5500f, Illuminants.closestTemperature(d[0], d[1]), 60f)
        val bb = Illuminants.blackbodyXy(2400f)
        assertEquals(2400f, Illuminants.cctReverseLookup(bb[0], bb[1]), 5f)
        assertEquals(2400f, Illuminants.closestTemperature(bb[0], bb[1]), 5f)
        assertEquals(2400f, Illuminants.customTemperature(bb[0], bb[1]), 5f)
    }

    @Test
    fun hueAndChromaRoundTrip() {
        val hc = Illuminants.hueChroma(0.32f, 0.34f)
        assertArrayEquals(floatArrayOf(0.32f, 0.34f), Illuminants.hueChromaToXy(hc[0], hc[1]), 1e-5f)
        assertEquals(0f, Illuminants.hueChroma(0.34567f, 0.35850f)[1], 1e-3f) // D50 is neutral
        val xy = Illuminants.hueChromaToXy(45f, 20f)
        assertArrayEquals(floatArrayOf(45f, 20f), Illuminants.hueChroma(xy[0], xy[1]), 1e-3f)
    }
}
