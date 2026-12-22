package com.pitstop.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FillupPhotoTest {
    private fun read(reply: String, metric: Boolean = false) =
        FillupPhoto.parse(reply)?.let { FillupPhoto.fields(it, metric) }

    @Test
    fun `clean read fills all three and says they add up`() {
        val f = read("""{"total": 32.99, "volume": 10.000, "price": 3.299, "unit": "gal"}""")!!
        assertEquals(listOf("32.99", "3.299", "10"), listOf(f.total, f.price, f.volume))
        assertFalse(f.needsCheck)
    }

    @Test
    fun `text around the JSON, code fences and money signs are fine`() {
        val f = read("Here you go:\n```json\n{\"total\":\"$1,032.99\",\"volume\":\"313.122\",\"price\":\"3.299\",\"unit\":\"GALLONS\"}\n```")!!
        assertEquals("1032.99", f.total)
        assertFalse(f.needsCheck)
    }

    @Test
    fun `a dropped nine tenths is restored only when the photo's numbers then agree`() {
        assertEquals("3.299", read("""{"total": 32.99, "volume": 10, "price": 3.29, "unit": "gal"}""")!!.price)
        val off = read("""{"total": 38.99, "volume": 10, "price": 3.29, "unit": "gal"}""")!!
        assertEquals("3.29", off.price)
        assertTrue(off.needsCheck)
    }

    @Test
    fun `numbers that disagree are kept as read and flagged`() {
        val f = read("""{"total": 82.99, "volume": 10.0, "price": 3.299, "unit": "gal"}""")!!
        assertEquals(listOf("82.99", "3.299", "10"), listOf(f.total, f.price, f.volume))
        assertTrue(f.needsCheck)
    }

    @Test
    fun `one missing number is calculated and named`() {
        val f = read("""{"total": 32.99, "volume": 10.0, "price": null, "unit": null}""")!!
        assertEquals("3.299", f.price)
        assertEquals("Couldn't read the price. Calculated from the other two.", f.note)
        assertTrue(f.needsCheck)
        assertEquals("10", read("""{"total": 32.99, "price": 3.299}""")!!.volume)
        assertEquals("32.99", read("""{"volume": 10, "price": 3.299}""")!!.total)
    }

    @Test
    fun `two missing numbers stay blank`() {
        val f = read("""{"total": 32.99, "volume": null, "price": null}""")!!
        assertEquals(listOf("32.99", "", ""), listOf(f.total, f.price, f.volume))
        assertEquals("Couldn't read the price or fuel amount.", f.note)
    }

    @Test
    fun `the photo's unit is converted to the form's`() {
        val f = read("""{"total": 50.00, "volume": 40.0, "price": 1.25, "unit": "L"}""")!!
        assertEquals("10.567", f.volume)
        assertEquals("4.732", f.price)
        assertFalse(f.needsCheck)
        assertEquals("40", read("""{"total": 50.00, "volume": 40.0, "price": 1.25, "unit": "L"}""", metric = true)!!.volume)
    }

    @Test
    fun `nothing usable gives nothing`() {
        assertNull(read("I can't see a pump in this photo."))
        assertNull(read("""{"total": null, "volume": null, "price": null, "unit": null}"""))
        assertNull(read("""{"total": 0, "volume": -4, "price": 9999}"""))
        assertNull(read("""{"total": 32.99, "volume": """))
        assertNull(read("""{"total": {"a": 1}, "volume": [2]}"""))
    }
}
