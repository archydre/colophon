from pdf2book.typogrify import HAIR, NBSP, WJ, smart_title, typogrify


def test_curly_quotes_and_apostrophes():
    assert typogrify('"Hello," he said. "It\'s fine."') == "“Hello,” he said. “It’s fine.”"


def test_quotes_across_tags():
    assert typogrify('<i>"Alicia"</i>') == "<i>“Alicia”</i>"


def test_quote_then_elision():
    assert typogrify("“ ’Fore God") == f"“{HAIR}’Fore God"


def test_leading_elision():
    assert typogrify("'Tis the season") == "’Tis the season"
    assert typogrify("'Hello'") == "‘Hello’"


def test_em_dash_with_word_joiner():
    assert typogrify("Wait--now") == f"Wait{WJ}—now"
    assert typogrify("Wait - now") == f"Wait{WJ}—now"
    assert typogrify("never\u2015quite") == f"never{WJ}—quite"


def test_number_range_en_dash():
    assert typogrify("pages 10-20") == "pages 10–20"


def test_ellipsis():
    assert typogrify("Well...") == f"Well{WJ}{HAIR}{WJ}…"
    assert typogrify("the stuff. … Now") == f"the stuff.{WJ}{HAIR}{WJ}… Now"


def test_name_titles():
    out = typogrify("Mr. Holmes and Dr. Watson")
    assert out == (f'<abbr epub:type="z3998:name-title">Mr.</abbr>{NBSP}Holmes and '
                   f'<abbr epub:type="z3998:name-title">Dr.</abbr>{NBSP}Watson')


def test_nested_quotes_get_hair_space():
    assert typogrify("\"'Yes,' said I.\"") == f"“{HAIR}‘Yes,’ said I.”"
    assert typogrify("“ ‘Yes,’ said I. ’ ”") == f"“{HAIR}‘Yes,’ said I. ’{HAIR}”"


def test_smart_title():
    assert smart_title("THE RED-HEADED LEAGUE") == "The Red-headed League"
    assert smart_title("CHAPTER IV OF THE END") == "Chapter IV of the End"
    assert smart_title("Already Fine") == "Already Fine"
