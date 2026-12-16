"""Extração bruta do PDF com PyMuPDF: linhas com estilo e posição, imagens e sumário (outline)."""

from __future__ import annotations

import html
import re
from dataclasses import dataclass, field
from statistics import median

import pymupdf

# Marcadores internos (Private Use Area) para referências de nota em sobrescrito.
SUP_OPEN, SUP_CLOSE = "", ""

BAD_CHARS = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\x7f\ue000-\uf8ff\ufffe\uffff]")

# Sem TEXT_PRESERVE_LIGATURES: "ﬁ" vira "fi" automaticamente.
TEXT_FLAGS = pymupdf.TEXT_PRESERVE_WHITESPACE | pymupdf.TEXT_MEDIABOX_CLIP


@dataclass
class Line:
    page: int  # índice da página (0-based)
    x0: float
    y0: float
    x1: float
    y1: float
    size: float
    bold: bool
    italic: bool
    html: str  # texto com <i>/<b> e marcadores de sobrescrito
    text: str  # texto puro
    block: int
    page_w: float
    page_h: float
    is_image: bool = False
    image_name: str = ""


@dataclass
class Extracted:
    lines: list[Line]
    images: dict[str, bytes]
    outline: list[tuple[int, str, int]]  # (nível, título, página 1-based)
    metadata: dict
    page_count: int
    first_page_png: bytes | None = None
    warnings: list[str] = field(default_factory=list)


def _span_style(span: dict) -> tuple[bool, bool]:
    font = span.get("font", "").lower()
    flags = span.get("flags", 0)
    bold = bool(flags & 16) or any(k in font for k in ("bold", "black", "heavy", "semibold", "demi"))
    italic = bool(flags & 2) or "italic" in font or "oblique" in font
    return bold, italic


def _line_html(spans: list[dict], line_size: float) -> tuple[str, str, bool, bool]:
    """Converte os spans de uma linha em HTML inline, juntando spans de mesmo estilo."""
    runs: list[tuple[str, bool, bool, bool]] = []  # (texto, bold, italic, sup)
    baseline = max(sp["origin"][1] for sp in spans)
    for s in spans:
        # remove caracteres de controle (inválidos em XML) e glifos da Private Use Area
        t = BAD_CHARS.sub("", s.get("text", ""))
        if not t:
            continue
        bold, italic = _span_style(s)
        # sobrescrito: flag do PDF, ou fonte menor com a linha de base elevada
        sup = bool(s.get("flags", 0) & 1) or (
            s["size"] < 0.8 * line_size and 0 < len(t.strip()) <= 3
            and s["origin"][1] < baseline - 0.2 * line_size
        )
        if runs and runs[-1][1:] == (bold, italic, sup):
            runs[-1] = (runs[-1][0] + t, bold, italic, sup)
        else:
            runs.append((t, bold, italic, sup))

    out, plain = [], []
    visible = [r for r in runs if r[0].strip() and not r[3]]
    all_bold = bool(visible) and all(r[1] for r in visible)
    all_italic = bool(visible) and all(r[2] for r in visible)
    for t, bold, italic, sup in runs:
        if sup and re.fullmatch(r"\s*[\d*†‡§¶]{1,3}\s*", t):
            out.append(f"{SUP_OPEN}{t.strip()}{SUP_CLOSE}")
            continue
        plain.append(t)
        esc = html.escape(t, quote=False)
        # Estilos que cobrem a linha inteira ficam como atributo da linha, não como tag
        # (assim um parágrafo todo em itálico não vira <i> quebrado linha a linha).
        if italic and not all_italic and t.strip():
            lead = esc[: len(esc) - len(esc.lstrip())]
            trail = esc[len(esc.rstrip()):]
            esc = f"{lead}<i>{esc.strip()}</i>{trail}"
        if bold and not all_bold and t.strip():
            lead = esc[: len(esc) - len(esc.lstrip())]
            trail = esc[len(esc.rstrip()):]
            esc = f"{lead}<b>{esc.strip()}</b>{trail}"
        out.append(esc)
    h = "".join(out)
    # junta tags adjacentes: "</i> <i>" -> " "
    h = re.sub(r"</i>(\s*)<i>", r"\1", h)
    h = re.sub(r"</b>(\s*)<b>", r"\1", h)
    return h, "".join(plain), all_bold, all_italic


def _wrap_style(l: Line, tag: str, on: bool) -> str:
    return f"<{tag}>{l.html.strip()}</{tag}>" if on else l.html.strip()


def merge_same_baseline(lines: list[Line]) -> list[Line]:
    """Alguns PDFs gravam uma linha justificada como vários pedaços (às vezes uma palavra cada) na
    mesma altura. Junta pedaços consecutivos da mesma linha de base num Line só."""
    out: list[Line] = []
    for l in lines:
        if out and not out[-1].is_image:
            a = out[-1]
            size = max(a.size, l.size)
            gap = l.x0 - a.x1
            same_base = abs(a.y1 - l.y1) < size * 0.35 and abs(a.y0 - l.y0) < size * 0.6
            # mesmo bloco do PDF: junta mesmo com espaços enormes de justificação ("and   emptiness   and");
            # blocos diferentes só quando estão perto (evita grudar colunas vizinhas)
            if same_base and -1 <= gap and (a.block == l.block or gap < size * 1.2):
                n_a, n_l = len(a.text.strip()), len(l.text.strip())
                ha, hl = a.html, l.html
                if a.italic != l.italic:  # estilo de linha inteira vira tag só na parte que o tinha
                    ha, hl = _wrap_style(a, "i", a.italic), _wrap_style(l, "i", l.italic)
                if a.bold != l.bold:
                    ha = f"<b>{ha.strip()}</b>" if a.bold else ha
                    hl = f"<b>{hl.strip()}</b>" if l.bold else hl
                sep = "" if a.text.endswith(" ") or l.text.startswith(" ") else " "
                out[-1] = Line(a.page, a.x0, min(a.y0, l.y0), max(a.x1, l.x1), max(a.y1, l.y1),
                               round((a.size * n_a + l.size * n_l) / max(n_a + n_l, 1), 2),
                               a.bold and l.bold, a.italic and l.italic,
                               ha.rstrip() + sep + hl.lstrip() if sep else ha + hl,
                               a.text + sep + l.text, a.block, a.page_w, a.page_h)
                continue
        out.append(l)
    return out


def _image_bytes(doc: pymupdf.Document, xref: int) -> tuple[bytes, str] | None:
    try:
        info = doc.extract_image(xref)
    except Exception:
        return None
    if not info:
        return None
    ext = info.get("ext", "")
    if ext in ("jpeg", "jpg") and not info.get("smask"):
        return info["image"], "jpg"
    try:
        pix = pymupdf.Pixmap(doc, xref)
        if info.get("smask"):
            pix = pymupdf.Pixmap(pix, pymupdf.Pixmap(doc, info["smask"]))
        if pix.colorspace and pix.colorspace.n > 3:
            pix = pymupdf.Pixmap(pymupdf.csRGB, pix)
        return pix.tobytes("png"), "png"
    except Exception:
        return None


def extract(path: str) -> Extracted:
    doc = pymupdf.open(path)
    lines: list[Line] = []
    images: dict[str, bytes] = {}
    warnings: list[str] = []
    seen_xrefs: dict[int, str] = {}
    pages_without_text = 0

    for pno, page in enumerate(doc):
        pw, ph = page.rect.width, page.rect.height
        d = page.get_text("dict", flags=TEXT_FLAGS)
        page_lines: list[Line] = []
        for bno, block in enumerate(d["blocks"]):
            if block.get("type") != 0:
                continue
            for ln in block["lines"]:
                spans = [s for s in ln["spans"] if s.get("text")]
                if not spans or not "".join(s["text"] for s in spans).strip():
                    continue
                if abs(ln.get("dir", (1, 0))[1]) > 0.1:  # texto rotacionado (marcas d'água, lombadas)
                    continue
                sizes = [s["size"] for s in spans for _ in s["text"].strip()]
                size = median(sizes) if sizes else spans[0]["size"]
                h, plain, bold, italic = _line_html(spans, max(s["size"] for s in spans))
                if not plain.strip() and SUP_OPEN not in h:
                    continue
                x0, y0, x1, y1 = ln["bbox"]
                page_lines.append(Line(pno, x0, y0, x1, y1, round(size, 2), bold, italic, h, plain, bno, pw, ph))

        page_lines = merge_same_baseline(page_lines)
        if not page_lines:
            pages_without_text += 1

        # imagens relevantes (ignora ícones, fios e fundos minúsculos)
        img_lines: list[Line] = []
        for img in page.get_images(full=True):
            xref = img[0]
            try:
                rects = page.get_image_rects(xref)
            except Exception:
                rects = []
            for r in rects[:1]:
                if r.width < pw * 0.15 or r.height < 60:
                    continue
                if xref not in seen_xrefs:
                    got = _image_bytes(doc, xref)
                    if not got:
                        continue
                    data, ext = got
                    name = f"illustration-{len(seen_xrefs) + 1}.{ext}"
                    seen_xrefs[xref] = name
                    images[name] = data
                img_lines.append(Line(pno, r.x0, r.y0, r.x1, r.y1, 0, False, False, "", "", -1, pw, ph,
                                      is_image=True, image_name=seen_xrefs[xref]))

        # intercala imagens pela posição vertical, mantendo a ordem do texto
        for il in img_lines:
            idx = next((i for i, l in enumerate(page_lines) if l.y0 > il.y0 + 1), len(page_lines))
            page_lines.insert(idx, il)
        lines.extend(page_lines)

    if pages_without_text > max(2, doc.page_count * 0.5):
        warnings.append(
            f"{pages_without_text} de {doc.page_count} páginas não têm texto: o PDF parece escaneado. "
            "Rode um OCR antes (ex.: `ocrmypdf entrada.pdf saida.pdf`)."
        )

    first_png = None
    if doc.page_count:
        first_png = doc[0].get_pixmap(dpi=150).tobytes("png")

    return Extracted(
        lines=lines,
        images=images,
        outline=[(lvl, title.strip(), pg) for lvl, title, pg in doc.get_toc(simple=True)],
        metadata={k: (v or "").strip() for k, v in (doc.metadata or {}).items()},
        page_count=doc.page_count,
        first_page_png=first_png,
        warnings=warnings,
    )
