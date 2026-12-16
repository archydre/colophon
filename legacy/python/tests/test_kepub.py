from pdf2book.builders.kepub import kepubify


def test_sentences_wrapped_in_kobo_spans():
    x = b'''<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>t</title></head><body>
<h2>Title</h2><p>One sentence. Two <i>sentences</i> here! Three?</p></body></html>'''
    out = kepubify(x).decode()
    assert '<span id="kobo.1.1" class="koboSpan">Title</span>' in out
    assert 'id="kobo.2.1"' in out and 'id="kobo.2.2"' in out
    assert "<i><span" in out  # texto dentro de inline também é envolvido
    # o texto continua o mesmo
    import re
    assert re.sub(r"<[^>]+>", "", out).count("One sentence. Two sentences here! Three?") == 1
