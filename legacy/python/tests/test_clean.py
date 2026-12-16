from pdf2book import clean


def test_dehyphenation_uses_book_vocabulary():
    clean._hyphens["distinct"] = False
    clean._vocab.clear()
    clean._vocab.update({"something": 3, "safety": 2, "catch": 2})
    assert clean._join_text("some-", "thing else") == "something else"
    assert clean._join_text("the safety-", "catch was") == "the safety-catch was"
    assert clean._join_text("con-", "tinued") == "continued"
    assert clean._join_text("Dun‐", "bar is") == "Dunbar is"


def test_join_keeps_em_dash_tight():
    assert clean._join_text("he said—", "and left") == "he said—and left"


def test_soft_hyphen():
    assert clean._join_text("exam\xad", "ple") == "example"


def test_distinct_hyphen_characters():
    """PDF que usa U+2010 na hifenização automática: "-" no fim da linha é composto real."""
    clean._vocab.clear()
    clean._vocab.update({"egg": 3, "shell": 2, "foster": 1, "father": 5})
    clean._hyphens["distinct"] = True
    try:
        assert clean._join_text("the egg\u2010", "shell pottery") == "the eggshell pottery"
        assert clean._join_text("his foster-", "father said") == "his foster-father said"
    finally:
        clean._hyphens["distinct"] = False


def test_hyphen_inside_italics():
    clean._vocab.clear()
    clean._vocab.update({"cyanea": 2})
    assert clean._join_text("<i>Cy\u2010</i>", "<i>anea capillata</i> is") == "<i>Cyanea capillata</i> is"


def test_words_on_same_baseline_are_one_line():
    from pdf2book.extract import Line, merge_same_baseline

    def mk(x0, x1, y0, t, block=0):
        return Line(5, x0, y0, x1, y0 + 18, 14.0, False, False, t, t, block, 600, 800)

    words = [mk(137, 167, 666, "the "), mk(179, 240, 666, "faintest "), mk(252, 319, 666, "whisper. "),
             mk(331, 418, 666, "Breathing? "), mk(430, 453, 666, "Or "), mk(465, 498, 666, "was "),
             mk(510, 535, 666, "the"), mk(77, 535, 684, "atmosphere compressed")]
    out = merge_same_baseline(words)
    assert len(out) == 2
    assert out[0].text == "the faintest whisper. Breathing? Or was the" and out[0].x0 == 137 and out[0].x1 == 535


def test_uppercase_hyphen_join():
    clean._hyphens["distinct"] = False
    clean._vocab.clear()
    assert clean._join_text("COMMUNITY, IDENTI-", "TY, STABI-") == "COMMUNITY, IDENTITY, STABI-"


def test_decap_opening_uses_book_casing():
    from pdf2book.structure import decap_opening

    casing = {"squat": "lower", "grey": "lower", "foster": "title", "bbc": "upper"}
    assert decap_opening("A SQUAT grey building", casing) == "A squat grey building"
    assert decap_opening("MR. FOSTER was there", casing) == "Mr. Foster was there"
    assert decap_opening("I WAS born", casing) == "I was born"
    assert decap_opening("The BBC said", casing) == "The BBC said"  # não começa em caixa alta: intacto
    assert decap_opening("Plain start here", casing) == "Plain start here"


def test_decap_opening_variants():
    from pdf2book.structure import decap_opening

    casing = {"park": "title", "lane": "title", "eight": "lower", "o’clock": "lower"}
    assert decap_opening("BY EIGHT O’CLOCK the light", casing) == "By eight o’clock the light"
    assert decap_opening("THE Park Lane Hospital", casing) == "The Park Lane Hospital"
    assert decap_opening("ART, SCIENCE-you seem", casing) == "Art, science-you seem"
    assert decap_opening("NO ENTRY", casing) == "NO ENTRY"  # tudo em maiúsculas: não mexe
