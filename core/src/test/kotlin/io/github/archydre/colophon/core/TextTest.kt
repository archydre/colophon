package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.layout.Dehyphenator
import io.github.archydre.colophon.core.layout.Extract
import io.github.archydre.colophon.core.layout.Line
import io.github.archydre.colophon.core.structure.Structure
import io.github.archydre.colophon.core.text.Typogrify.HAIR
import io.github.archydre.colophon.core.text.Typogrify.NBSP
import io.github.archydre.colophon.core.text.Typogrify.WJ
import io.github.archydre.colophon.core.text.Typogrify.smartTitle
import io.github.archydre.colophon.core.text.Typogrify.typogrify
import io.github.archydre.colophon.core.util.Counter
import io.github.archydre.colophon.core.util.SequenceMatcher
import kotlin.test.Test
import kotlin.test.assertEquals

class TypogrifyTest {
    @Test fun curlyQuotesAndApostrophes() =
        assertEquals("“Hello,” he said. “It’s fine.”", typogrify("\"Hello,\" he said. \"It's fine.\""))

    @Test fun quotesAcrossTags() = assertEquals("<i>“Alicia”</i>", typogrify("<i>\"Alicia\"</i>"))

    @Test fun quoteThenElision() = assertEquals("“$HAIR’Fore God", typogrify("“ ’Fore God"))

    @Test fun leadingElision() {
        assertEquals("’Tis the season", typogrify("'Tis the season"))
        assertEquals("‘Hello’", typogrify("'Hello'"))
    }

    @Test fun emDashWithWordJoiner() {
        assertEquals("Wait$WJ—now", typogrify("Wait--now"))
        assertEquals("Wait$WJ—now", typogrify("Wait - now"))
        assertEquals("never$WJ—quite", typogrify("never―quite"))
    }

    @Test fun numberRangeEnDash() = assertEquals("pages 10–20", typogrify("pages 10-20"))

    @Test fun ellipsis() {
        assertEquals("Well$WJ$HAIR$WJ…", typogrify("Well..."))
        assertEquals("the stuff.$WJ$HAIR$WJ… Now", typogrify("the stuff. … Now"))
    }

    @Test fun nameTitles() = assertEquals(
        "<abbr epub:type=\"z3998:name-title\">Mr.</abbr>${NBSP}Holmes and " +
            "<abbr epub:type=\"z3998:name-title\">Dr.</abbr>${NBSP}Watson",
        typogrify("Mr. Holmes and Dr. Watson"),
    )

    @Test fun nestedQuotesGetHairSpace() {
        assertEquals("“$HAIR‘Yes,’ said I.”", typogrify("\"'Yes,' said I.\""))
        assertEquals("“$HAIR‘Yes,’ said I. ’$HAIR”", typogrify("“ ‘Yes,’ said I. ’ ”"))
    }

    @Test fun smartTitles() {
        assertEquals("The Red-headed League", smartTitle("THE RED-HEADED LEAGUE"))
        assertEquals("Chapter IV of the End", smartTitle("CHAPTER IV OF THE END"))
        assertEquals("Already Fine", smartTitle("Already Fine"))
    }
}

class CleanTest {
    private fun dh(vararg words: Pair<String, Int>, distinct: Boolean = false) =
        Dehyphenator(Counter<String>().also { c -> words.forEach { (w, n) -> c.add(w, n) } }, distinct)

    @Test fun dehyphenationUsesBookVocabulary() {
        val d = dh("something" to 3, "safety" to 2, "catch" to 2)
        assertEquals("something else", d.join("some-", "thing else"))
        assertEquals("the safety-catch was", d.join("the safety-", "catch was"))
        assertEquals("continued", d.join("con-", "tinued"))
        assertEquals("Dunbar is", d.join("Dun‐", "bar is"))
    }

    @Test fun joinKeepsEmDashTight() = assertEquals("he said—and left", dh().join("he said—", "and left"))

    @Test fun softHyphen() = assertEquals("example", dh().join("exam­", "ple"))

    @Test fun distinctHyphenCharacters() {
        val d = dh("egg" to 3, "shell" to 2, "foster" to 1, "father" to 5, distinct = true)
        assertEquals("the eggshell pottery", d.join("the egg‐", "shell pottery"))
        assertEquals("his foster-father said", d.join("his foster-", "father said"))
    }

    @Test fun hyphenInsideItalics() =
        assertEquals("<i>Cyanea capillata</i> is", dh("cyanea" to 2).join("<i>Cy‐</i>", "<i>anea capillata</i> is"))

    @Test fun uppercaseHyphenJoin() =
        assertEquals("COMMUNITY, IDENTITY, STABI-", dh().join("COMMUNITY, IDENTI-", "TY, STABI-"))

    @Test fun wordsOnSameBaselineAreOneLine() {
        fun mk(x0: Double, x1: Double, y0: Double, t: String) = Line(5, x0, y0, x1, y0 + 18, 14.0, false, false, t, t, 0, 600.0, 800.0)
        val words = listOf(
            mk(137.0, 167.0, 666.0, "the "), mk(179.0, 240.0, 666.0, "faintest "), mk(252.0, 319.0, 666.0, "whisper. "),
            mk(331.0, 418.0, 666.0, "Breathing? "), mk(430.0, 453.0, 666.0, "Or "), mk(465.0, 498.0, 666.0, "was "),
            mk(510.0, 535.0, 666.0, "the"), mk(77.0, 535.0, 684.0, "atmosphere compressed"),
        )
        val out = Extract.mergeSameBaseline(words)
        assertEquals(2, out.size)
        assertEquals("the faintest whisper. Breathing? Or was the", out[0].text)
        assertEquals(137.0, out[0].x0)
        assertEquals(535.0, out[0].x1)
    }

    @Test fun decapOpeningUsesBookCasing() {
        val casing = mapOf("squat" to "lower", "grey" to "lower", "foster" to "title", "bbc" to "upper")
        assertEquals("A squat grey building", Structure.decapOpening("A SQUAT grey building", casing))
        assertEquals("Mr. Foster was there", Structure.decapOpening("MR. FOSTER was there", casing))
        assertEquals("I was born", Structure.decapOpening("I WAS born", casing))
        assertEquals("The BBC said", Structure.decapOpening("The BBC said", casing))
        assertEquals("Plain start here", Structure.decapOpening("Plain start here", casing))
    }

    @Test fun decapOpeningVariants() {
        val casing = mapOf("park" to "title", "lane" to "title", "eight" to "lower", "o’clock" to "lower")
        assertEquals("By eight o’clock the light", Structure.decapOpening("BY EIGHT O’CLOCK the light", casing))
        assertEquals("The Park Lane Hospital", Structure.decapOpening("THE Park Lane Hospital", casing))
        assertEquals("Art, science-you seem", Structure.decapOpening("ART, SCIENCE-you seem", casing))
        assertEquals("NO ENTRY", Structure.decapOpening("NO ENTRY", casing))
    }

    @Test fun sequenceMatcherMatchesDifflib() {
        // values from Python's difflib.SequenceMatcher(None, a, b).ratio()
        assertEquals(0.75, SequenceMatcher.ratio("abcd", "bcde"))
        assertEquals(1.0, SequenceMatcher.ratio("chapter one", "chapter one"))
        assertEquals(0.8889, SequenceMatcher.ratio("the red room", "the red room is"), 0.001)
    }

    @Test fun normalizeNumbers() {
        assertEquals("IV", Structure.normalizeNumber("4"))
        assertEquals("XXIII", Structure.normalizeNumber("twenty-three"))
        assertEquals("III", Structure.normalizeNumber("third"))
        assertEquals("XII", Structure.normalizeNumber("xii"))
    }
}
