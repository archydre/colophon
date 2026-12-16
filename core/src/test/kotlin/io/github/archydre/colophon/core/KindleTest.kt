package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.input.MobiReader
import io.github.archydre.colophon.core.kindle.Azw3
import io.github.archydre.colophon.core.kindle.PalmDoc
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class KindleTest {
    @Test fun palmDocRoundTrip() {
        val text = ("Mr. Sherlock Holmes — “It can’t hurt now,” was his comment. ".repeat(80)).toByteArray()
        val packed = PalmDoc.compress(text)
        assertTrue(packed.size < text.size / 2)
        assertContentEquals(text, MobiReader.palmdoc(packed))
        val rnd = Random(7)
        repeat(20) {
            val bytes = ByteArray(rnd.nextInt(1, 4096)) { (if (rnd.nextInt(4) == 0) rnd.nextInt(256) else rnd.nextInt(32, 48)).toByte() }
            assertContentEquals(bytes, MobiReader.palmdoc(PalmDoc.compress(bytes)))
        }
    }

    @Test fun base32() {
        assertEquals("0000", Azw3.base32(0, 4))
        assertEquals("002L", Azw3.base32(85, 4))
        assertEquals("000000006D", Azw3.base32(205, 10))
    }
}
