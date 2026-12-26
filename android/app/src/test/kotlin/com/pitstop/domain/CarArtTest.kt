package com.pitstop.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarArtTest {
    @Test fun `only the 2016 to 2022 Honda Pilot gets the Pilot drawing`() {
        assertEquals(CarArt.Pilot2016, CarArt.of("Honda", "Pilot", 2019))
        assertEquals(CarArt.Pilot2016, CarArt.of("HONDA ", "Pilot Elite", null))
        assertEquals(CarArt.Generic, CarArt.of("Honda", "Pilot", 2024))
        assertEquals(CarArt.Generic, CarArt.of("Honda", "Pilot", 2012))
        assertEquals(CarArt.Generic, CarArt.of("Dodge", "Ram 1500", 2004))
        assertEquals(CarArt.Generic, CarArt.of(null, "Pilot", 2019))
    }

    @Test fun `an unloaded vehicle is unknown, and its cached name decides`() {
        assertNull(CarArt.of(null, " ", 2019))
        assertEquals(CarArt.Pilot2016, CarArt.ofName("Honda Pilot"))
        assertEquals(CarArt.Generic, CarArt.ofName("Work truck"))
        assertEquals(CarArt.Generic, CarArt.ofName(null))
    }
}
