"""EPUB "advanced" (fonte pura, no estilo do `_advanced.epub` do SE) + utilitários comuns:
OPF, NCX e empacotamento em ZIP."""

from __future__ import annotations

import html
import re
import uuid
import zipfile
from dataclasses import dataclass, field
from datetime import datetime, timezone
from importlib import resources
from pathlib import Path

from jinja2 import Environment, FunctionLoader
from lxml import etree

from .. import cover
from ..model import BACK_KINDS, FRONT_KINDS, Book, Section
from ..structure import NOTEREF_CLOSE, NOTEREF_OPEN

PKG = "pdf2book"
EPUB_NS = "http://www.idpf.org/2007/ops"

ROLES = {
    "chapter": "doc-chapter", "part": "doc-part", "preface": "doc-preface", "foreword": "doc-foreword",
    "introduction": "doc-introduction", "prologue": "doc-prologue", "epilogue": "doc-epilogue",
    "afterword": "doc-afterword", "appendix": "doc-appendix", "acknowledgments": "doc-acknowledgments",
    "dedication": "doc-dedication", "epigraph": "doc-epigraph", "glossary": "doc-glossary",
    "bibliography": "doc-bibliography",
}
EPUB_TYPES = {"interlude": "chapter", "prologue-front": "prologue", "acknowledgments-back": "acknowledgments"}
DISPLAY = {"acknowledgments": "Acknowledgments", "prologue-front": "Prologue"}

MEDIA = {".xhtml": "application/xhtml+xml", ".css": "text/css", ".svg": "image/svg+xml", ".png": "image/png",
         ".jpg": "image/jpeg", ".jpeg": "image/jpeg", ".gif": "image/gif", ".ncx": "application/x-dtbncx+xml",
         ".xml": "application/xml"}


def _load_template(name: str) -> str:
    return resources.files(PKG).joinpath("templates", name).read_text(encoding="utf-8")


env = Environment(loader=FunctionLoader(_load_template), autoescape=False, keep_trailing_newline=True)


def read_css(name: str) -> str:
    return resources.files(PKG).joinpath("css", name).read_text(encoding="utf-8")


def slugify(s: str) -> str:
    import unicodedata

    s = unicodedata.normalize("NFKD", html.unescape(re.sub(r"<[^>]+>", "", s)))
    s = s.encode("ascii", "ignore").decode().lower()
    s = re.sub(r"['’]", "", s)
    return re.sub(r"[^a-z0-9]+", "-", s).strip("-") or "book"


def file_as_title(t: str) -> str:
    m = re.match(r"^(The|A|An)\s+(.+)$", t)
    return f"{m.group(2)}, {m.group(1)}" if m else t


def file_as_name(n: str) -> str:
    parts = n.split()
    if len(parts) < 2:
        return n
    suffix = ""
    if parts[-1].rstrip(".") in ("Jr", "Sr", "II", "III", "IV"):
        suffix = ", " + parts.pop()
    return f"{parts[-1]}, {' '.join(parts[:-1])}{suffix}"


def esc(s: str) -> str:
    return html.escape(s, quote=False)


@dataclass
class TocEntry:
    label: str  # HTML inline
    href: str  # relativo a epub/
    children: list["TocEntry"] = field(default_factory=list)


@dataclass
class EpubTree:
    """Árvore de arquivos do EPUB (caminhos relativos a `epub/`) + ordem de leitura e sumário."""

    files: dict[str, bytes]
    spine: list[str]  # caminhos .xhtml em ordem de leitura
    toc: list[TocEntry]
    landmarks: list[tuple[str, str, str]]  # (href, epub:type, label)
    uid: str
    first_body: str = ""


# ------------------------------------------------------------------ marcação

def heading_html(sec: Section, level: int) -> str:
    h = f"h{level}"
    num = ""
    if sec.number:
        etype = "ordinal z3998:roman" if sec.is_roman else "ordinal"
        num = f'<span epub:type="{etype}">{sec.number}</span>'
    if sec.number and sec.label:
        head = f'<{h}><span epub:type="label">{esc(sec.label)}</span> {num}</{h}>'
    elif sec.number:
        etype = "ordinal z3998:roman" if sec.is_roman else "ordinal"
        head = f'<{h} epub:type="{etype}">{sec.number}</{h}>'
    else:
        head = ""
    if head and sec.title:
        return f'<hgroup>\n{head}\n<p epub:type="title">{sec.title}</p>\n</hgroup>'
    if head:
        return head
    if sec.title:
        return f'<{h} epub:type="title">{sec.title}</{h}>'
    return ""


def toc_html(sec: Section) -> str:
    num = sec.number
    if num:
        nspan = f'<span epub:type="z3998:roman">{num}</span>' if sec.is_roman else num
        if sec.title:
            return f"{nspan}: {sec.title}"
        return f"{esc(sec.label)} {nspan}" if sec.label else nspan
    return sec.title or DISPLAY.get(sec.kind, sec.kind.capitalize())


def blocks_html(sec: Section, level: int, noteref) -> str:
    out: list[str] = []
    in_quote = False
    for b in sec.blocks:
        if b.kind == "quote" and not in_quote:
            out.append("<blockquote>")
            in_quote = True
        elif b.kind != "quote" and in_quote:
            out.append("</blockquote>")
            in_quote = False
        content = noteref(b.html) if b.html else ""
        if b.kind in ("p", "quote"):
            if content:
                out.append(f"<p>{content}</p>")
        elif b.kind == "break":
            out.append("<hr/>")
        elif b.kind == "heading":
            out.append(f'<h{min(level + 1, 6)} epub:type="bridgehead">{content}</h{min(level + 1, 6)}>')
        elif b.kind == "figure":
            fid = slugify(b.src.rsplit(".", 1)[0])
            out.append(f'<figure id="{fid}">\n<img alt="{html.escape(b.alt)}" src="../images/{b.src}" '
                       f'epub:type="z3998:illustration"/>\n</figure>')
        elif b.kind == "verse":
            lines = "".join(f'<span>{l}</span><br/>' for l in content.split("<br/>"))
            out.append(f'<blockquote epub:type="z3998:verse"><p>{lines}</p></blockquote>')
    if in_quote:
        out.append("</blockquote>")
    # um <hr/> no fim de seção não faz sentido
    while out and out[-1] == "<hr/>":
        out.pop()
    return "\n".join(out)


INLINE_BLOCK_TAGS = ("p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "a", "figcaption")


def pretty(xml: str, base: int = 2) -> str:
    """Pretty-print: blocos em linhas próprias, conteúdo inline intacto."""
    parser = etree.XMLParser(remove_blank_text=False)
    root = etree.fromstring(f'<root xmlns:epub="{EPUB_NS}">{xml}</root>'.encode(), parser)

    def walk(el, depth):
        children = list(el)
        tag = etree.QName(el).localname if isinstance(el.tag, str) else ""
        if tag in INLINE_BLOCK_TAGS or not children:
            return
        if (el.text or "").strip():
            return  # conteúdo misto: deixa como está
        el.text = "\n" + "\t" * (depth + 1)
        for i, c in enumerate(children):
            walk(c, depth + 1)
            c.tail = "\n" + "\t" * (depth + 1 if i < len(children) - 1 else depth)

    root.text = "\n" + "\t" * base
    kids = list(root)
    for i, c in enumerate(kids):
        walk(c, base)
        c.tail = "\n" + "\t" * (base if i < len(kids) - 1 else 0)
    s = etree.tostring(root, encoding="unicode")
    s = re.sub(r"^<root[^>]*>\n?|\n?</root>$", "", s)
    s = s.replace(f' xmlns:epub="{EPUB_NS}"', "")
    return s.rstrip()


def page(book: Book, title: str, content: str, body_type: str, styles=("core.css", "local.css")) -> bytes:
    xhtml = env.get_template("page.xhtml").render(
        lang=book.lang, title=esc(html.unescape(re.sub(r"<[^>]+>", "", title))), styles=styles, css_prefix="../",
        body_type=body_type, content=pretty(content))
    etree.fromstring(xhtml.encode())  # garante XML bem-formado
    return xhtml.encode("utf-8")


# ------------------------------------------------------------------ montagem do livro

def assign_ids(book: Book) -> None:
    counters: dict[str, int] = {}
    kinds_total: dict[str, int] = {}
    for s in book.all_sections():
        kinds_total[s.kind] = kinds_total.get(s.kind, 0) + 1
    for s in book.all_sections():
        k = s.kind if s.kind in ("chapter", "part") else EPUB_TYPES.get(s.kind, s.kind)
        counters[k] = counters.get(k, 0) + 1
        s.id = f"{k}-{counters[k]}" if k in ("chapter", "part") or kinds_total.get(s.kind, 0) > 1 else k


def matter(kind: str) -> str:
    if kind in FRONT_KINDS:
        return "frontmatter"
    if kind in BACK_KINDS:
        return "backmatter"
    return "bodymatter"


def build_advanced(book: Book, publisher_logo: str | None = None) -> EpubTree:
    assign_ids(book)
    files: dict[str, bytes] = {}
    spine: list[str] = []
    toc: list[TocEntry] = []
    landmarks: list[tuple[str, str, str]] = []
    fiction = " z3998:fiction" if book.fiction else (" z3998:non-fiction" if book.fiction is False else "")
    title_txt = book.title
    now = datetime.now(timezone.utc).replace(microsecond=0)
    uid = "urn:uuid:" + str(uuid.uuid5(uuid.NAMESPACE_URL, f"pdf2book:{book.author}:{book.title}"))

    # CSS e imagens
    files["css/core.css"] = read_css("core.css").encode()
    files["css/pages.css"] = read_css("pages.css").encode()
    files["css/local.css"] = read_css("local.css").encode()
    files["images/cover.svg"] = cover.cover_svg(book.title, book.author, book.cover_image).encode()
    files["images/titlepage.svg"] = cover.titlepage_svg(book.title, book.author).encode()
    files["images/logo.svg"] = cover.logo_svg(book.publisher or "pdf2book").encode()
    for name, data in book.images.items():
        files[f"images/{name}"] = data

    def add(name: str, data: bytes, toc_label: str | None = None, children=None) -> TocEntry | None:
        path = f"text/{name}.xhtml"
        files[path] = data
        spine.append(path)
        if toc_label is not None:
            e = TocEntry(toc_label, path, children or [])
            toc.append(e)
            return e
        return None

    pages_styles = ("core.css", "pages.css")

    # --- folha de rosto
    has_author = book.author and book.author != "Unknown"
    byline = f'<p>By <b epub:type="z3998:author z3998:personal-name">{book.author}</b>.</p>' if has_author else ""
    add("titlepage", page(book, "Titlepage", f"""<section id="titlepage" epub:type="titlepage">
<h1 epub:type="title">{book.title}</h1>
{byline}
<img alt="" src="../images/titlepage.svg" epub:type="se:image.color-depth.black-on-transparent"/>
</section>""", "frontmatter", pages_styles), "Titlepage")

    # --- imprint
    pub = esc(book.publisher) if book.publisher else "pdf2book"
    src = f" from <i>{esc(book.source)}</i>" if book.source else ""
    imprint = f"""<section id="imprint" epub:type="imprint">
<header>
<h2 epub:type="title">Imprint</h2>
<img alt="The {pub} logo." src="../images/logo.svg" epub:type="z3998:publisher-logo se:image.color-depth.black-on-transparent"/>
</header>
<p>This ebook edition was produced with pdf2book{src}. Its text was cleaned, restructured, and typeset following the conventions of modern, carefully produced public-domain ebooks: semantic markup, careful typography, and full navigation.</p>
<p>{_rights_html(book)}</p>
</section>"""
    add("imprint", page(book, "Imprint", imprint, "frontmatter", pages_styles), "Imprint")

    # --- notas: o noteref aponta para endnotes.xhtml; o backlink volta para o arquivo de origem
    current_file = {"name": ""}

    def noteref(h: str) -> str:
        def rep(m: re.Match) -> str:
            nid = int(m.group(1))
            for n in book.notes:
                if n.id == nid:
                    n.ref_file = current_file["name"]
            return (f'<a href="endnotes.xhtml#note-{nid}" id="noteref-{nid}" epub:type="noteref" '
                    f'role="doc-noteref">{nid}</a>')

        return re.sub(f"{NOTEREF_OPEN}(\\d+){NOTEREF_CLOSE}", rep, h)

    def section_markup(s: Section, level: int, parent: Section | None) -> str:
        etype = EPUB_TYPES.get(s.kind, s.kind)
        role = ROLES.get(etype)
        role_attr = f' role="{role}"' if role else ""
        inner = "\n".join(x for x in (heading_html(s, level), blocks_html(s, level, noteref)) if x)
        if not inner:
            inner = f'<h{level} epub:type="title">{DISPLAY.get(s.kind, s.kind.capitalize())}</h{level}>'
        aria = "" if (s.title or s.number or heading_html(s, level)) else f' aria-label="{DISPLAY.get(s.kind, s.kind.capitalize())}"'
        x = f'<section id="{s.id}" epub:type="{etype}"{role_attr}{aria}>\n{inner}\n</section>'
        if parent is not None:  # capítulo dentro de parte: reabre a seção-pai, como o SE faz
            x = f'<section id="{parent.id}" epub:type="part" role="doc-part">\n{x}\n</section>'
        return x

    front = [s for s in book.sections if matter(s.kind) == "frontmatter"]
    body = [s for s in book.sections if matter(s.kind) == "bodymatter"]
    back = [s for s in book.sections if matter(s.kind) == "backmatter"]

    for s in front:
        current_file["name"] = f"{s.id}.xhtml"
        add(s.id, page(book, toc_html(s), section_markup(s, 2, None), "frontmatter"), toc_html(s))

    # meia-folha de rosto: só quando há front matter antes do corpo (convenção SE)
    body_entries: list[TocEntry] = []
    half = None
    if front:
        half = add("halftitlepage", page(book, book.title, f"""<section id="halftitlepage" epub:type="halftitlepage">
<h2 epub:type="fulltitle">{book.title}</h2>
</section>""", "frontmatter", pages_styles), book.title)

    for s in body:
        current_file["name"] = f"{s.id}.xhtml"
        files_entry = TocEntry(toc_html(s), f"text/{s.id}.xhtml")
        data = page(book, toc_html(s), section_markup(s, 2, None), f"bodymatter{fiction}")
        files[f"text/{s.id}.xhtml"] = data
        spine.append(f"text/{s.id}.xhtml")
        body_entries.append(files_entry)
        for c in s.children:
            current_file["name"] = f"{c.id}.xhtml"
            files[f"text/{c.id}.xhtml"] = page(book, toc_html(c), section_markup(c, 3, s), f"bodymatter{fiction}")
            spine.append(f"text/{c.id}.xhtml")
            files_entry.children.append(TocEntry(toc_html(c), f"text/{c.id}.xhtml"))
    if half is not None:
        half.children = body_entries
    else:
        toc.extend(body_entries)
    first_body = f"text/{body[0].id}.xhtml" if body else (spine[2] if len(spine) > 2 else spine[0])
    landmarks.append((first_body, f"bodymatter{fiction}", book.title))

    for s in back:
        current_file["name"] = f"{s.id}.xhtml"
        add(s.id, page(book, toc_html(s), section_markup(s, 2, None), "backmatter"), toc_html(s))

    # --- notas finais
    if book.notes:
        items = []
        for n in book.notes:
            back_href = n.ref_file or "endnotes.xhtml"
            items.append(f'<li id="note-{n.id}" epub:type="endnote" role="doc-endnote">\n<p>{n.html} '
                         f'<a href="{back_href}#noteref-{n.id}" epub:type="backlink" role="doc-backlink">↩</a></p>\n</li>')
        add("endnotes", page(book, "Endnotes", f"""<section id="endnotes" epub:type="endnotes" role="doc-endnotes">
<h2 epub:type="title">Endnotes</h2>
<ol>
{chr(10).join(items)}
</ol>
</section>""", "backmatter"), "Endnotes")
        landmarks.append(("text/endnotes.xhtml", "endnotes", "Endnotes"))

    # --- colophon
    year = f" in <time>{esc(book.year)}</time>" if book.year else ""
    released = now.strftime("%B %-d, %Y, %-I:%M ") + f'<abbr class="eoc">{now.strftime("%p").lower()[0]}.m.</abbr>'
    tfont = _font_family(cover.TITLE_FONT)
    sfont = _font_family(cover.SERIF_FONT)
    colophon = f"""<section id="colophon" epub:type="colophon" role="doc-colophon">
<header>
<h2 epub:type="title">Colophon</h2>
<img alt="The {pub} logo." src="../images/logo.svg" epub:type="z3998:publisher-logo se:image.color-depth.black-on-transparent"/>
</header>
<p><i epub:type="se:name.publication.book">{book.title}</i><br/>
was published{year}{(" by<br/>" + chr(10) + '<b epub:type="z3998:personal-name">' + book.author + "</b>") if has_author else ""}.</p>
<p>This ebook was produced{(" for<br/>" + pub) if book.publisher else ""}<br/>
with <b>pdf2book</b>{("<br/>from <i>" + esc(book.source) + "</i>") if book.source else ""}.</p>
<p>The cover and title pages feature the<br/>
<b epub:type="se:name.visual-art.typeface">{esc(tfont)}</b> and <b epub:type="se:name.visual-art.typeface">{esc(sfont)}</b><br/>
typefaces.</p>
<p>This edition was released on<br/>
<b><time datetime="{now.isoformat().replace('+00:00', 'Z')}">{released}</time></b>.</p>
</section>"""
    add("colophon", page(book, "Colophon", colophon, "backmatter", pages_styles), "Colophon")

    # --- direitos
    if book.public_domain:
        add("uncopyright", page(book, "Uncopyright", f"""<section id="uncopyright" epub:type="copyright-page">
<h2 epub:type="title">Uncopyright</h2>
<p>The source text of this ebook is believed to be in the public domain in the United States. It may still be copyrighted in other countries; readers located outside of the United States must check their local laws before using this ebook.</p>
<p>The producers of this edition dedicate their own contributions to the worldwide public domain via the terms in the <a href="https://creativecommons.org/publicdomain/zero/1.0/">CC0 1.0 Universal Public Domain Dedication</a>.</p>
</section>""", "backmatter", pages_styles), "Uncopyright")
    elif book.rights:
        add("copyright", page(book, "Copyright", f"""<section id="copyright" epub:type="copyright-page">
<h2 epub:type="title">Copyright</h2>
<p>{esc(book.rights)}</p>
</section>""", "backmatter", pages_styles), "Copyright")

    # --- sumário (nav)
    files["toc.xhtml"] = _nav(book, toc, landmarks)
    return EpubTree(files=files, spine=spine, toc=toc, landmarks=landmarks, uid=uid, first_body=first_body)


def _font_family(spec) -> str:
    for pat in spec[0].split(","):
        f, _ = cover.find_font(pat, spec[1])
        if f:
            return pat.split(":")[0]
    return "Helvetica" if spec[1] == "hebo" else "Times"


def _rights_html(book: Book) -> str:
    if book.public_domain:
        return ("The source text is believed to be in the public domain in the United States. The producers of this "
                "edition dedicate their contributions to the worldwide public domain via the terms in the "
                '<a href="https://creativecommons.org/publicdomain/zero/1.0/">CC0 1.0 Universal Public Domain Dedication</a>.')
    if book.rights:
        return esc(book.rights)
    return "All rights in the original work remain with their respective holders. This edition is intended for personal reading."


def _nav(book: Book, toc: list[TocEntry], landmarks) -> bytes:
    def ol(entries: list[TocEntry], depth: int) -> str:
        items = []
        for e in entries:
            inner = f'<a href="{e.href}">{e.label}</a>'
            if e.children:
                inner += "\n" + ol(e.children, depth + 1)
            items.append(f"<li>\n{inner}\n</li>")
        return "<ol>\n" + "\n".join(items) + "\n</ol>"

    lm = "\n".join(f'<li>\n<a href="{h}" epub:type="{t}">{l}</a>\n</li>' for h, t, l in landmarks)
    content = f"""<nav id="toc" role="doc-toc" epub:type="toc" aria-labelledby="toc-title">
<h2 id="toc-title" epub:type="title">Table of Contents</h2>
{ol(toc, 0)}
</nav>
<nav id="landmarks" epub:type="landmarks" aria-labelledby="landmarks-title">
<h2 id="landmarks-title" epub:type="title">Landmarks</h2>
<ol>
{lm}
</ol>
</nav>"""
    xhtml = env.get_template("page.xhtml").render(lang=book.lang, title="Table of Contents", styles=(),
                                                  css_prefix="", body_type="frontmatter", content=pretty(content))
    etree.fromstring(xhtml.encode())
    return xhtml.encode()


# ------------------------------------------------------------------ OPF / NCX / ZIP

def render_opf(book: Book, tree: EpubTree, compat: bool, ncx: bool) -> bytes:
    manifest = []
    used_ids: set[str] = set()
    for path in sorted(tree.files):
        if path == "content.opf":
            continue
        ext = Path(path).suffix.lower()
        mid = Path(path).name
        if path.endswith(".ncx"):
            mid = "ncx"
        while mid in used_ids:
            mid = "x-" + mid
        used_ids.add(mid)
        props = []
        if path in ("images/cover.svg", "images/cover.jpg"):
            props.append("cover-image")
        if path == "toc.xhtml":
            props.append("nav")
        manifest.append({"href": path, "id": mid, "media_type": MEDIA.get(ext, "application/octet-stream"),
                         "properties": " ".join(props)})
    id_of = {m["href"]: m["id"] for m in manifest}
    now = datetime.now(timezone.utc).replace(microsecond=0).isoformat().replace("+00:00", "Z")
    opf = env.get_template("content.opf").render(
        book=book, uid=tree.uid, now=now, rights=_rights_html(book) if not book.public_domain else
        re.sub(r"<[^>]+>", "", _rights_html(book)), title=esc(html.unescape(re.sub(r"<[^>]+>", "", book.title))),
        title_file_as=esc(file_as_title(html.unescape(re.sub(r"<[^>]+>", "", book.title)))),
        subtitle=esc(book.subtitle), author=esc(html.unescape(book.author)),
        author_file_as=esc(file_as_name(html.unescape(book.author))), manifest=manifest,
        spine=[id_of[p] for p in tree.spine], ncx=ncx, compat=compat, first_body=tree.first_body,
        has_images=bool(book.images))
    opf = re.sub(r"<dc:rights>(.*?)</dc:rights>", lambda m: "<dc:rights>" + esc(html.unescape(re.sub(r"<[^>]+>", "", m.group(1)))) + "</dc:rights>", opf, flags=re.S)
    etree.fromstring(opf.encode())
    return opf.encode()


def render_ncx(book: Book, tree: EpubTree) -> bytes:
    order = 0
    depth = 1

    def nav(entries: list[TocEntry], level: int) -> str:
        nonlocal order, depth
        depth = max(depth, level)
        out = []
        for e in entries:
            order += 1
            label = esc(html.unescape(re.sub(r"<[^>]+>", "", e.label)))
            ind = "\t" * (level + 1)
            kids = ("\n" + nav(e.children, level + 1)) if e.children else ""
            out.append(f'{ind}<navPoint id="navpoint-{order}" playOrder="{order}">\n{ind}\t<navLabel>\n{ind}\t\t<text>{label}</text>\n'
                       f'{ind}\t</navLabel>\n{ind}\t<content src="{e.href}"/>{kids}\n{ind}</navPoint>')
        return "\n".join(out)

    points = nav(tree.toc, 1)
    ncx = env.get_template("toc.ncx").render(lang=book.lang, uid=tree.uid, depth=depth,
                                             title=esc(html.unescape(re.sub(r"<[^>]+>", "", book.title))),
                                             navpoints=points)
    etree.fromstring(ncx.encode())
    return ncx.encode()


CONTAINER = b"""<?xml version="1.0" encoding="utf-8"?>
<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
	<rootfiles>
		<rootfile full-path="epub/content.opf" media-type="application/oebps-package+xml"/>
	</rootfiles>
</container>
"""


def write_epub(book: Book, tree: EpubTree, out: Path, compat: bool, ncx: bool) -> Path:
    files = dict(tree.files)
    if ncx:
        files["toc.ncx"] = render_ncx(book, tree)
    t2 = EpubTree(files=files, spine=tree.spine, toc=tree.toc, landmarks=tree.landmarks, uid=tree.uid,
                  first_body=tree.first_body)
    opf = render_opf(book, t2, compat=compat, ncx=ncx)
    out.parent.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(out, "w") as z:
        z.writestr(zipfile.ZipInfo("mimetype"), b"application/epub+zip", compress_type=zipfile.ZIP_STORED)
        z.writestr("META-INF/container.xml", CONTAINER, compress_type=zipfile.ZIP_DEFLATED)
        z.writestr("epub/content.opf", opf, compress_type=zipfile.ZIP_DEFLATED)
        for path in sorted(files):
            z.writestr(f"epub/{path}", files[path], compress_type=zipfile.ZIP_DEFLATED)
    return out
