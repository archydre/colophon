"""Capa, folha de rosto e logo em SVG, com o texto convertido em curvas (como o SE faz),
e rasterização SVG→PNG/JPG para o EPUB compatível. Tudo com PyMuPDF."""

from __future__ import annotations

import colorsys
import hashlib
import html
import re
import shutil
import subprocess
from functools import lru_cache

import pymupdf

W, H = 1400, 2100  # proporção 2:3, igual ao SE


@lru_cache(maxsize=None)
def find_font(pattern: str, fallback: str) -> tuple[str | None, str]:
    """Procura um arquivo de fonte via fontconfig. Retorna (arquivo, nome base PyMuPDF de reserva)."""
    if shutil.which("fc-match"):
        try:
            out = subprocess.run(["fc-match", "-f", "%{family}|%{file}", pattern], capture_output=True, text=True,
                                 timeout=5).stdout.strip()
            family, _, path = out.partition("|")
            wanted = pattern.split(":")[0].lower()
            # fc-match sempre devolve *alguma* fonte; só aceita se a família pedida existir mesmo
            if path.lower().endswith((".ttf", ".otf")) and (wanted in family.lower() or wanted in ("serif", "sans")):
                return path, fallback
        except Exception:
            pass
    return None, fallback


# Equivalentes livres das fontes do SE: League Spartan (geométrica) e Sorts Mill Goudy (serifada).
TITLE_FONT = ("League Spartan:style=Bold,URW Gothic:style=Demi,Nimbus Sans:style=Bold", "hebo")
SERIF_FONT = ("Sorts Mill Goudy,C059,P052,Liberation Serif,serif", "tiro")


def _font(spec: tuple[str, str]) -> tuple[pymupdf.Font, dict]:
    for pat in spec[0].split(","):
        f, _ = find_font(pat, spec[1])
        if f:
            return pymupdf.Font(fontfile=f), {"fontfile": f, "fontname": "F" + hashlib.md5(f.encode()).hexdigest()[:6]}
    return pymupdf.Font(spec[1]), {"fontname": spec[1]}


def _wrap(text: str, font: pymupdf.Font, size: float, width: float) -> list[str]:
    words, lines, cur = text.split(), [], ""
    for w in words:
        t = (cur + " " + w).strip()
        if font.text_length(t, size) <= width or not cur:
            cur = t
        else:
            lines.append(cur)
            cur = w
    if cur:
        lines.append(cur)
    return lines


def _fit(text: str, font: pymupdf.Font, width: float, start: float, minimum: float, max_lines: int) -> tuple[float, list[str]]:
    size = start
    while size > minimum:
        lines = _wrap(text, font, size, width)
        if len(lines) <= max_lines and all(font.text_length(l, size) <= width for l in lines):
            return size, lines
        size -= 4
    return minimum, _wrap(text, font, minimum, width)


def _plain(s: str) -> str:
    return html.unescape(re.sub(r"<[^>]+>", "", s)).replace("⁠", "").replace(" ", "")


def _svg(doc: pymupdf.Document, title: str) -> str:
    svg = doc[0].get_svg_image(text_as_path=True)
    svg = re.sub(r"<\?xml[^>]*>\s*", "", svg)
    svg = svg.replace(">", f">\n<title>{html.escape(title)}</title>", 1)
    return '<?xml version="1.0" encoding="utf-8"?>\n' + svg


def palette(seed: str) -> tuple[tuple[float, float, float], tuple[float, float, float]]:
    h = int(hashlib.sha1(seed.encode()).hexdigest()[:8], 16)
    hue = (h % 360) / 360
    base = colorsys.hls_to_rgb(hue, 0.28, 0.45)
    accent = colorsys.hls_to_rgb((hue + 0.08) % 1, 0.45, 0.35)
    return base, accent


def cover_svg(title: str, author: str, background: bytes | None = None) -> str:
    title, author = _plain(title), _plain(author)
    doc = pymupdf.open()
    page = doc.new_page(width=W, height=H)
    if background:
        try:
            pix = pymupdf.Pixmap(background)
            iw, ih = pix.width, pix.height
            scale = max(W / iw, H / ih)  # "cover": preenche e corta o excesso
            rw, rh = iw * scale, ih * scale
            page.insert_image(pymupdf.Rect((W - rw) / 2, (H - rh) / 2, (W + rw) / 2, (H + rh) / 2),
                              stream=background, keep_proportion=False)
        except Exception:
            background = None
    if not background:
        base, accent = palette(title + author)
        page.draw_rect(page.rect, color=None, fill=base)
        # padrão geométrico discreto (arcos concêntricos)
        shape = page.new_shape()
        for r in range(120, 2600, 70):
            shape.draw_circle(pymupdf.Point(W * 0.85, H * 0.15), r)
        shape.finish(color=accent, width=6, stroke_opacity=0.35)
        shape.commit()

    tfont, targs = _font(TITLE_FONT)
    afont, aargs = _font(TITLE_FONT)
    size, tlines = _fit(title.upper(), tfont, W - 200, 120, 56, 4)
    asize = min(size * 0.55, 64)
    alines = _wrap(author.upper(), afont, asize, W - 200) if author and author != "Unknown" else []
    gap = size * 0.25
    box_h = len(tlines) * size * 1.05 + gap * 3 + len(alines) * asize * 1.1 + 120
    box_top = H * 0.80 - box_h / 2
    page.draw_rect(pymupdf.Rect(0, box_top, W, box_top + box_h), color=None, fill=(0, 0, 0), fill_opacity=0.75)
    y = box_top + 60 + size * 0.82
    for l in tlines:
        x = (W - tfont.text_length(l, size)) / 2
        page.insert_text((x, y), l, fontsize=size, color=(1, 1, 1), **targs)
        y += size * 1.05
    y += gap * 2
    for l in alines:
        x = (W - afont.text_length(l, asize)) / 2
        page.insert_text((x, y + asize * 0.6), l, fontsize=asize, color=(1, 1, 1), **aargs)
        y += asize * 1.1
    return _svg(doc, f"The cover for {title}, by {author}")


def titlepage_svg(title: str, author: str) -> str:
    title, author = _plain(title), _plain(author)
    tfont, targs = _font(TITLE_FONT)
    size, tlines = _fit(title.upper(), tfont, 1300, 100, 50, 5)
    asize = 60
    has_author = bool(author) and author != "Unknown"
    alines = _wrap(author.upper(), tfont, asize, 1300) if has_author else []
    height = 80 + size * 0.8 + len(tlines) * size * 1.05 + (150 + len(alines) * asize * 1.1 if has_author else 0) + 30
    doc = pymupdf.open()
    page = doc.new_page(width=W, height=height)
    y = 80 + size * 0.8
    for l in tlines:
        page.insert_text(((W - tfont.text_length(l, size)) / 2, y), l, fontsize=size, color=(0, 0, 0), **targs)
        y += size * 1.05
    if has_author:
        y += 50
        sfont, sargs = _font(SERIF_FONT)
        by = "BY"
        page.insert_text(((W - sfont.text_length(by, 40)) / 2, y + 10), by, fontsize=40, color=(0, 0, 0), **sargs)
        y += 100
    for l in alines:
        page.insert_text(((W - tfont.text_length(l, asize)) / 2, y + asize * 0.6), l, fontsize=asize, color=(0, 0, 0), **targs)
        y += asize * 1.1
    return _svg(doc, f"The titlepage for {title}, by {author}")


def logo_svg(name: str) -> str:
    """Logo genérico: um livro aberto estilizado + nome do selo editorial."""
    name = _plain(name) or "pdf2book"
    doc = pymupdf.open()
    page = doc.new_page(width=400, height=330)
    s = page.new_shape()
    # páginas do livro aberto
    s.draw_bezier((40, 60), (120, 30), (170, 40), (200, 70))
    s.draw_line((200, 70), (200, 230))
    s.draw_bezier((200, 230), (170, 200), (120, 190), (40, 220))
    s.draw_line((40, 220), (40, 60))
    s.draw_bezier((360, 60), (280, 30), (230, 40), (200, 70))
    s.draw_bezier((200, 230), (230, 200), (280, 190), (360, 220))
    s.draw_line((360, 220), (360, 60))
    s.finish(color=(0, 0, 0), width=10, closePath=False, lineJoin=1, lineCap=1)
    s.commit()
    f, args = _font(TITLE_FONT)
    size, lines = _fit(name.upper(), f, 380, 44, 20, 1)
    page.insert_text(((400 - f.text_length(lines[0], size)) / 2, 300), lines[0], fontsize=size, color=(0, 0, 0), **args)
    return _svg(doc, f"The {name} logo")


# ------------------------------------------------------------------ rasterização

def svg_to_png(svg: str, width: int) -> bytes:
    doc = pymupdf.open(stream=svg.encode(), filetype="svg")
    page = doc[0]
    zoom = width / page.rect.width
    return page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), alpha=True).tobytes("png")


def svg_to_jpg(svg: str, width: int, quality: int = 90) -> bytes:
    doc = pymupdf.open(stream=svg.encode(), filetype="svg")
    page = doc[0]
    zoom = width / page.rect.width
    pix = page.get_pixmap(matrix=pymupdf.Matrix(zoom, zoom), alpha=False)
    return pix.tobytes("jpeg", jpg_quality=quality)
