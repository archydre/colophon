package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.font.TrueType
import kotlin.test.Test
import kotlin.test.assertTrue

class FontTest {
    @Test fun gposKerning() {
        val f = TrueType.bundled("GentiumBookPlus-Regular")
        val av = f.kerning(f.glyph('A'.code), f.glyph('V'.code))
        val to = f.kerning(f.glyph('T'.code), f.glyph('o'.code))
        assertTrue(av < 0 && to < 0, "AV=$av To=$to")
        assertTrue(f.width("AV", 10.0) < f.width("A", 10.0) + f.width("V", 10.0))
    }
}
