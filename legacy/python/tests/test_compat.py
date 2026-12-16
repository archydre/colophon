from pdf2book.builders.compat import compat_css, compat_xhtml


def test_css_selectors_and_shorthands():
    css, needed = compat_css('''@charset "utf-8";
hgroup:has(h2){ margin: 4.5em 0; }
section[epub|type~="z3998:letter"] p:first-child{ hyphens: none; break-after: avoid; }
@media all and (prefers-color-scheme: dark){ img[epub|type~="se:image.color-depth.black-on-transparent"]{ filter: invert(100%); } }
''')
    assert "hgroup.has-h2{" in css
    assert "margin-top: 4.5em;" in css and "margin-left: 0;" in css
    assert "section.epub-type-contains-word-z3998-letter p.first-child{" in css
    assert "-webkit-hyphens: none;" in css and "adobe-hyphenate: none;" in css
    assert "page-break-after: avoid;" in css
    assert "img.epub-type-contains-word-se-image-color-depth-black-on-transparent" in css
    assert {"has-h2", "first-child"} <= needed


def test_xhtml_gets_classes_and_png_srcset():
    x = ("""<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>t</title></head>
<body epub:type="bodymatter"><section epub:type="chapter"><hgroup><h2>I</h2><p>T</p></hgroup><p>a\u2060\u2014b</p>
<img alt="" src="../images/titlepage.svg"/></section></body></html>""").encode()
    out = compat_xhtml(x, {"has-h2", "first-child"}, {"images/titlepage.svg": ("images/titlepage.png", "images/titlepage-2x.png")}).decode()
    assert 'class="epub-type-contains-word-chapter' in out
    assert "has-h2" in out
    assert 'src="../images/titlepage.png"' in out and "titlepage-2x.png 2x" in out
    assert "﻿—" in out  # word joiner -> U+FEFF para leitores antigos
