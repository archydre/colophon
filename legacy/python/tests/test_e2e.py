"""Teste de ponta a ponta: gera um PDF de "romance" sintético (sem bookmarks), converte e confere
estrutura, notas, quebras de cena, imagem e a integridade dos EPUBs gerados."""

import random
import re
import zipfile

import pymupdf
import pytest

from pdf2book.cli import main

WORDS = ("the quick brown fox jumps over a lazy dog while evening light falls across the quiet valley and "
         "somewhere a distant bell rings for those who wait patiently beside the old stone bridge").split()


def sentence(rng: random.Random) -> str:
    n = rng.randint(8, 18)
    s = " ".join(rng.choice(WORDS) for _ in range(n))
    return s[0].upper() + s[1:] + rng.choice([".", ".", "?", "!"])


def paragraph(rng: random.Random, k: int = 5) -> str:
    text = " ".join(sentence(rng) for _ in range(k))
    if rng.random() < 0.3:
        text = f'"{sentence(rng)[:-1]}," said Mr. Holmes. "{sentence(rng)}"'
    return f"<p>{text}</p>"


@pytest.fixture(scope="module")
def novel_pdf(tmp_path_factory):
    from weasyprint import HTML

    tmp = tmp_path_factory.mktemp("novel")
    rng = random.Random(42)
    # imagem simples
    doc = pymupdf.open()
    pg = doc.new_page(width=300, height=200)
    pg.draw_rect(pg.rect, fill=(0.2, 0.4, 0.6))
    (tmp / "fig.png").write_bytes(pg.get_pixmap().tobytes("png"))

    body = ['<div class="tp"><div class="big">THE SILENT VALLEY</div><p class="c">by Jane Example</p></div>']
    chapters = [("Part One", None), ("I", "The Arrival"), ("II", "Old Friends"), ("Part Two", None),
                ("III", "The Storm"), ("Epilogue", None)]
    for num, title in chapters:
        if num.startswith("Part"):
            body.append(f'<div class="part">{num.upper()}</div>')
            continue
        if num == "Epilogue":
            body.append('<div class="ch"><div class="h">EPILOGUE</div>')
        else:
            body.append(f'<div class="ch"><div class="h">CHAPTER {num}</div><div class="t">{title.upper()}</div>')
        for i in range(14):
            body.append(paragraph(rng))
            if num == "I" and i == 2:
                body.append('<p>It happened in the valley.<span class="fn">A real place, once.</span> '
                            + sentence(rng) + "</p>")
            if num == "II" and i == 6:
                body.append('<p class="sb">* * *</p>')
            if num == "III" and i == 3:
                body.append(f'<img src="{(tmp / "fig.png").as_uri()}" style="width:60%;display:block;margin:1em auto"/>')
        body.append("</div>")
    css = """
    @page { size: 5in 7.8in; margin: 0.7in 0.6in; @bottom-center { content: counter(page); font-size: 9pt; }
            @top-center { content: "THE SILENT VALLEY"; font-size: 8pt; } }
    body { font-family: 'Liberation Serif'; font-size: 11pt; line-height: 1.35; text-align: justify; }
    p { margin: 0; text-indent: 1.5em; }
    .tp { page-break-after: always; text-align: center; padding-top: 2in; }
    .big { font-size: 24pt; } .c { text-indent: 0; text-align: center; }
    .part { page-break-before: always; font-size: 20pt; text-align: center; padding-top: 2.5in; }
    .ch { page-break-before: always; }
    .h { font-size: 15pt; text-align: center; margin-top: 1in; }
    .t { font-size: 13pt; text-align: center; margin-bottom: 0.4in; }
    .sb { text-align: center; text-indent: 0; margin: 0.6em 0; }
    .fn { float: footnote; font-size: 8pt; }
    .fn::footnote-call { content: counter(footnote); font-size: 6pt; vertical-align: super; }
    .fn::footnote-marker { content: counter(footnote) " "; }
    """
    pdf = tmp / "novel.pdf"
    HTML(string=f"<html lang='en'><head><style>{css}</style></head><body>{''.join(body)}</body></html>").write_pdf(pdf)
    d = pymupdf.open(pdf)
    assert d.get_toc() == []  # garante que o teste exercita a heurística, não os bookmarks
    return pdf


@pytest.fixture(scope="module")
def built(novel_pdf, tmp_path_factory):
    out = tmp_path_factory.mktemp("out")
    assert main([str(novel_pdf), "-o", str(out), "--no-ai", "--formats", "advanced,epub,kepub"]) == 0
    (book_dir,) = list(out.iterdir())
    return book_dir


def test_metadata_and_slug(built):
    assert built.name == "jane-example_the-silent-valley"
    assert (built / "jane-example_the-silent-valley.epub").exists()
    assert (built / "jane-example_the-silent-valley_advanced.epub").exists()
    assert (built / "jane-example_the-silent-valley.kepub.epub").exists()


def test_structure(built):
    from pdf2book.model import Book

    book = Book.load(built / "book.json")
    tops = [(s.kind, s.number or s.title) for s in book.sections]
    assert tops[0] == ("part", "Part One") or tops[0][0] == "part"
    assert [s.kind for s in book.sections] == ["part", "part", "epilogue"]
    p1, p2, _ = book.sections
    assert [(c.number, c.title) for c in p1.children] == [("I", "The Arrival"), ("II", "Old Friends")]
    assert [(c.number, c.title) for c in p2.children] == [("III", "The Storm")]


def test_footnote_scene_break_and_image(built):
    from pdf2book.model import Book

    book = Book.load(built / "book.json")
    assert len(book.notes) == 1 and "real place" in book.notes[0].html
    ch2 = book.sections[0].children[1]
    assert any(b.kind == "break" for b in ch2.blocks)
    assert len(book.images) == 1
    assert any(b.kind == "figure" for c in book.sections[1].children for b in c.blocks)


def test_epub_container(built):
    for f in built.glob("*.epub"):
        z = zipfile.ZipFile(f)
        first = z.infolist()[0]
        assert first.filename == "mimetype" and first.compress_type == zipfile.ZIP_STORED
        assert z.read("mimetype") == b"application/epub+zip"
        names = set(z.namelist())
        assert "epub/content.opf" in names and "epub/toc.xhtml" in names
        assert ("epub/toc.ncx" in names) == (f.name.endswith(".epub") and "_advanced" not in f.name
                                              and not f.name.endswith(".kepub.epub"))
        opf = z.read("epub/content.opf").decode()
        for href in re.findall(r'href="([^"]+)"', opf):
            assert f"epub/{href}" in names, href  # tudo no manifesto existe


def test_noteref_roundtrip(built):
    z = zipfile.ZipFile(built / "jane-example_the-silent-valley.epub")
    ch = z.read("epub/text/chapter-1.xhtml").decode()
    assert 'href="endnotes.xhtml#note-1"' in ch
    notes = z.read("epub/text/endnotes.xhtml").decode()
    assert 'href="chapter-1.xhtml#noteref-1"' in notes


def test_kepub_spans(built):
    z = zipfile.ZipFile(built / "jane-example_the-silent-valley.kepub.epub")
    assert 'class="koboSpan"' in z.read("epub/text/chapter-1.xhtml").decode()
