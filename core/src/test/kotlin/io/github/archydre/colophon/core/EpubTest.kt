package io.github.archydre.colophon.core

import io.github.archydre.colophon.core.epub.Compat
import io.github.archydre.colophon.core.epub.Kepub
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompatTest {
    @Test fun cssSelectorsAndShorthands() {
        val (css, needed) = Compat.compatCss(
            """@charset "utf-8";
hgroup:has(h2){ margin: 4.5em 0; }
section[epub|type~="z3998:letter"] p:first-child{ hyphens: none; break-after: avoid; }
@media all and (prefers-color-scheme: dark){ img[epub|type~="se:image.color-depth.black-on-transparent"]{ filter: invert(100%); } }
""",
        )
        assertTrue("hgroup.has-h2{" in css)
        assertTrue("margin-top: 4.5em;" in css && "margin-left: 0;" in css)
        assertTrue("section.epub-type-contains-word-z3998-letter p.first-child{" in css)
        assertTrue("-webkit-hyphens: none;" in css && "adobe-hyphenate: none;" in css)
        assertTrue("page-break-after: avoid;" in css)
        assertTrue("img.epub-type-contains-word-se-image-color-depth-black-on-transparent" in css)
        assertTrue(needed.containsAll(setOf("has-h2", "first-child")))
    }

    @Test fun xhtmlGetsClassesAndPngSrcset() {
        val x = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>t</title></head>
<body epub:type="bodymatter"><section epub:type="chapter"><hgroup><h2>I</h2><p>T</p></hgroup><p>a${'⁠'}—b</p>
<img alt="" src="../images/titlepage.svg"/></section></body></html>""".toByteArray()
        val out = Compat.compatXhtml(x, setOf("has-h2", "first-child"), mapOf("images/titlepage.svg" to ("images/titlepage.png" to "images/titlepage-2x.png")))
            .toString(Charsets.UTF_8)
        assertTrue("class=\"epub-type-contains-word-chapter" in out)
        assertTrue("has-h2" in out)
        assertTrue("src=\"../images/titlepage.png\"" in out && "titlepage-2x.png 2x" in out)
        assertTrue("﻿—" in out)
    }
}

class KepubTest {
    @Test fun sentencesWrappedInKoboSpans() {
        val x = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head><body>
<h2>Title</h2><p>One sentence. Two <i>sentences</i> here! Three?</p></body></html>""".toByteArray()
        val out = Kepub.kepubify(x).toString(Charsets.UTF_8)
        assertTrue("<span id=\"kobo.1.1\" class=\"koboSpan\">Title</span>" in out, out)
        assertTrue("id=\"kobo.2.1\"" in out && "id=\"kobo.2.2\"" in out)
        assertTrue("<i><span" in out)
        assertEquals(1, Regex("<[^>]+>").replace(out, "").split("One sentence. Two sentences here! Three?").size - 1)
    }
}
