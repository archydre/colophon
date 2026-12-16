"""Limpeza: remove cabeçalhos/rodapés/números de página, separa notas de rodapé,
desfaz a hifenização de fim de linha e reconstrói parágrafos a partir das linhas."""

from __future__ import annotations

import re
from collections import Counter, defaultdict
from dataclasses import dataclass, field
from statistics import median

from .extract import SUP_CLOSE, SUP_OPEN, Line

TERMINAL = tuple(".!?:;…\"”’)]»—")
ROMAN_RE = re.compile(r"^[ivxlcdm]+$", re.I)
NOTE_MARK_RE = re.compile(rf"^\s*(?:{SUP_OPEN}([^{SUP_CLOSE}]+){SUP_CLOSE}|(\d{{1,3}}|[*†‡§¶]{{1,3}})[.)]?\s)\s*")
SCENE_RE = re.compile(r"^[\s*•·⁂~#◆◇○●✦❧☙§=—–_-]{1,15}$")
WORD_RE = re.compile(r"[A-Za-zÀ-ÿ]+(?:-[A-Za-zÀ-ÿ]+)*")


@dataclass
class Para:
    html: str
    text: str
    size: float
    bold: bool
    italic: bool
    page: int
    x0: float
    x1: float
    left: float  # margem esquerda típica da página
    right: float
    nlines: int = 1
    centered: bool = False
    quote: bool = False
    gap_before: float = 0.0
    page_top: bool = False  # primeiro parágrafo da página
    is_image: bool = False
    image_name: str = ""
    lines: list[Line] = field(default_factory=list, repr=False)

    @property
    def short(self) -> bool:
        return len(self.text) <= 120


@dataclass
class Cleaned:
    paras: list[Para]
    body_size: float
    notes: dict[tuple[int, str], str]  # (página, marcador) -> html
    removed: list[str]
    stats: dict


def _norm_running(text: str) -> str:
    t = re.sub(r"\d+", "#", text.lower()).strip()
    t = re.sub(r"\b[ivxlcdm]+\b", "#", t)
    return re.sub(r"\s+", " ", t)


def body_font_size(lines: list[Line]) -> float:
    c: Counter = Counter()
    for l in lines:
        if not l.is_image:
            c[round(l.size * 2) / 2] += len(l.text)
    return c.most_common(1)[0][0] if c else 10.0


def _page_margins(lines: list[Line], body: float) -> dict[int, tuple[float, float]]:
    """Margens esquerda/direita típicas por página (páginas pares e ímpares podem diferir)."""
    by_page: dict[int, list[Line]] = defaultdict(list)
    for l in lines:
        if not l.is_image and abs(l.size - body) <= body * 0.12 and len(l.text) > 25:
            by_page[l.page].append(l)
    margins = {}
    all_x0 = [l.x0 for ls in by_page.values() for l in ls]
    all_x1 = [l.x1 for ls in by_page.values() for l in ls]
    default = (min(all_x0) if all_x0 else 50.0, max(all_x1) if all_x1 else 500.0)
    for p, ls in by_page.items():
        x0s = sorted(l.x0 for l in ls)
        x1s = sorted(l.x1 for l in ls)
        margins[p] = (x0s[int(len(x0s) * 0.1)], x1s[int(len(x1s) * 0.9)]) if len(ls) >= 4 else default
    margins["default"] = default  # type: ignore[index]
    return margins


def _edge_lines(lines: list[Line]) -> set[int]:
    """Índices das linhas que estão na borda do texto de cada página: na faixa de 10% do topo/rodapé
    ou, em PDFs de margens largas, a primeira/última linha separada do texto por um espaço maior
    que a entrelinha normal do livro. Até duas por borda (ex.: número de página + URL)."""
    by_page: dict[int, list[int]] = {}
    for i, l in enumerate(lines):
        if not l.is_image and l.text.strip():
            by_page.setdefault(l.page, []).append(i)
    pitches = []
    for idx in by_page.values():
        ys = sorted(lines[i].y0 for i in idx)
        pitches += [b - a for a, b in zip(ys, ys[1:]) if b - a > 0.5]
    pitch = sorted(pitches)[len(pitches) // 2] if pitches else 14.0
    edge: set[int] = set()
    for idx in by_page.values():
        for i in idx:
            l = lines[i]
            if l.y1 < l.page_h * 0.1 or l.y0 > l.page_h * 0.9:
                edge.add(i)
        order = sorted(idx, key=lambda i: lines[i].y0)
        for seq in (order, order[::-1]):
            for k in range(min(2, len(seq) - 1)):
                cur, nxt = lines[seq[k]], lines[seq[k + 1]]
                if abs(nxt.y0 - cur.y0) >= pitch * 1.4:
                    edge.add(seq[k])
                else:
                    break
    return edge


def remove_running_heads(lines: list[Line], body: float) -> tuple[list[Line], list[str]]:
    edge = _edge_lines(lines)
    counts: Counter = Counter()
    for i in edge:
        counts[_norm_running(lines[i].text)] += 1
    threshold = 3  # cabeçalhos correntes de capítulo se repetem só nas páginas daquele capítulo
    kept, removed = [], []
    for i, l in enumerate(lines):
        if i not in edge:
            kept.append(l)
            continue
        t = l.text.strip()
        is_folio = bool(re.fullmatch(r"[-–—\s]*(\d{1,4}|[ivxlcdm]{1,7})[-–—\s]*", t, re.I)) or bool(
            re.fullmatch(r"(page\s+)?\d+\s*(of|/)\s*\d+", t, re.I)
        )
        running = counts[_norm_running(t)] >= threshold and l.size <= body * 1.08
        if is_folio or running:
            removed.append(t)
        else:
            kept.append(l)
    return kept, removed


def split_footnotes(lines: list[Line], body: float) -> tuple[list[Line], dict[tuple[int, str], str]]:
    """Linhas pequenas no pé da página, depois do último texto de corpo, são notas de rodapé."""
    by_page: dict[int, list[Line]] = defaultdict(list)
    for l in lines:
        by_page[l.page].append(l)
    notes: dict[tuple[int, str], str] = {}
    kept: list[Line] = []
    last_note_key = None
    for p in sorted(by_page):
        pls = by_page[p]
        body_lines = [l for l in pls if not l.is_image and l.size > body * 0.92]
        last_body_y = max((l.y1 for l in body_lines), default=0)
        foot: list[Line] = []
        for l in pls:
            if (not l.is_image and l.size <= body * 0.92 and l.y0 >= last_body_y - 1
                    and l.y0 > l.page_h * 0.5 and body_lines):
                foot.append(l)
            else:
                kept.append(l)
        if not foot:
            continue
        # a área só vale como notas se a primeira linha começa com um marcador
        cont_ok = last_note_key is not None and last_note_key[0] == p - 1
        if not NOTE_MARK_RE.match(foot[0].html) and not cont_ok:
            kept.extend(foot)
            continue
        cur = None
        for l in foot:
            m = NOTE_MARK_RE.match(l.html)
            if m:
                marker = (m.group(1) or m.group(2)).strip()
                cur = (p, marker)
                notes[cur] = l.html[m.end():].strip()
            elif cur is not None:
                notes[cur] = _join_text(notes[cur], l.html.strip())
            elif cont_ok:  # nota que continua da página anterior
                notes[last_note_key] = _join_text(notes[last_note_key], l.html.strip())
        if cur is not None:
            last_note_key = cur
    return kept, notes


_vocab: Counter = Counter()
# "distinct": o PDF usa U+2010 (ou soft hyphen) na hifenização automática e "-" só em compostos reais
_hyphens = {"distinct": False}


def build_vocab(lines: list[Line]) -> None:
    soft = sum(1 for l in lines if l.text.rstrip().endswith(("\u2010", "\xad")))
    hard = sum(1 for l in lines if re.search(r"[A-Za-zÀ-ÿ]-$", l.text.rstrip()))
    _hyphens["distinct"] = soft >= 20 and soft > 3 * hard
    _vocab.clear()
    for l in lines:
        # ignora fragmentos de hifenização (começo e fim de linha) para não contá-los como palavras
        t = re.sub(r"[A-Za-zÀ-ÿ]+[-\u2010\xad]\s*$", "", l.text)
        t = re.sub(r"^\s*[a-zà-ÿ]+", "", t)
        for w in WORD_RE.findall(t):
            _vocab[w.lower()] += 1


def _join_text(a: str, b: str) -> str:
    """Junta duas linhas, resolvendo hifenização de quebra de linha com base no vocabulário do livro."""
    a = a.rstrip()
    b = b.lstrip()
    if not a:
        return b
    if not b:
        return a
    # mesma formatação dos dois lados da quebra (<i>Journ‐</i> + <i>al</i>): junta numa só tag
    for tag in ("i", "b"):
        if a.endswith(f"</{tag}>") and b.startswith(f"<{tag}>"):
            return _join_text(a[: -len(tag) - 3], b[len(tag) + 2:])
    if a.endswith("\xad"):
        return a[:-1] + b
    soft = a.endswith("\u2010")  # U+2010 HYPHEN, usado por hifenizadores automáticos
    if soft:
        a = a[:-1] + "-"
    elif _hyphens["distinct"] and a.endswith("-") and not a.endswith("--"):
        # o PDF marca a hifenização automática com outro caractere: este "-" é de um composto real
        return a + b
    caps = re.search(r"[A-ZÀ-Ý]{2,}-$", a) and re.match(r"[A-ZÀ-Ý]{2,}", b)  # "STABI-" + "LITY"
    if a.endswith("-") and not a.endswith("--") and (re.match(r"[a-zà-ÿ]", b) or caps):
        m1 = re.search(r"([A-Za-zÀ-ÿ]+)-$", a)
        m2 = re.match(r"([A-Za-zÀ-ÿ]+)", b) if caps else re.match(r"([a-zà-ÿ]+)", b)
        if m1 and m2:
            w1, w2 = m1.group(1).lower(), m2.group(1).lower()
            joined, hyph = w1 + w2, w1 + "-" + w2
            if _vocab[joined] > _vocab[hyph]:
                return a[:-1] + b  # a palavra aparece inteira em outro lugar do livro
            if _vocab[hyph] > 0:
                return a + b  # composto que aparece com hífen em outro lugar
            if (not (soft and _hyphens["distinct"]) and len(w1) >= 3 and len(w2) >= 3
                    and _vocab[w1] and _vocab[w2]):
                return a + b  # duas palavras reais: provável composto (point-blank, safety-catch)
            return a[:-1] + b
        return a[:-1] + b
    if a.endswith(("—", "–")) and not a.endswith((" —", " –")):
        return a + b
    return a + " " + b


def build_paragraphs(lines: list[Line], body: float) -> list[Para]:
    margins = _page_margins(lines, body)
    default = margins.pop("default")  # type: ignore[arg-type]

    # entrelinha típica do corpo
    gaps = []
    for a, b in zip(lines, lines[1:]):
        if a.page == b.page and not a.is_image and not b.is_image and abs(a.size - body) < 0.5 and abs(b.size - body) < 0.5:
            d = b.y0 - a.y0
            if 0 < d < body * 3:
                gaps.append(d)
    leading = median(gaps) if gaps else body * 1.25

    # estilo do livro: parágrafos com recuo na 1ª linha (mais comum) ou em bloco
    indents = 0
    for a, b in zip(lines, lines[1:]):
        if a.page == b.page and not a.is_image and not b.is_image:
            left = margins.get(b.page, default)[0]
            if b.x0 - left > body * 0.8 and b.x0 - left < body * 4 and a.x1 < margins.get(a.page, default)[1] - body * 2:
                indents += 1
    indent_style = indents > 5

    # recuo típico de primeira linha e se o texto é justificado (linhas cheias até a margem direita)
    indent_c: Counter = Counter()
    full = total = 0
    for a, b in zip(lines, lines[1:]):
        if a.page != b.page or a.is_image or b.is_image or abs(a.size - body) > 0.5:
            continue
        left, right = margins.get(b.page, default)
        if a.x1 < right - body * 2 and body * 0.8 < b.x0 - left < body * 4:
            indent_c[round(b.x0 - left)] += 1
        if abs(b.x0 - left) < 1 and len(a.text) > 40:
            total += 1
            full += abs(a.x1 - right) < 2.5
    indent_amt = indent_c.most_common(1)[0][0] if indent_c else None
    justified = total > 20 and full / total > 0.7

    paras: list[Para] = []
    cur: Para | None = None
    prev: Line | None = None

    def flush():
        nonlocal cur
        if cur is not None:
            _finish(cur, body)
            paras.append(cur)
        cur = None

    for l in lines:
        left, right = margins.get(l.page, default)
        if l.is_image:
            flush()
            paras.append(Para("", "", 0, False, False, l.page, l.x0, l.x1, left, right, is_image=True,
                              image_name=l.image_name, page_top=prev is None or prev.page != l.page))
            prev = l
            continue
        new = cur is None
        gap = 0.0
        if not new and prev is not None and not prev.is_image:
            a, b = prev, l
            pleft, pright = margins.get(a.page, default)
            a_terminal = a.text.rstrip().endswith(TERMINAL)
            a_short = a.x1 < pright - body * 2
            b_indented = b.x0 - left > body * 0.8
            if a.page != b.page:
                if abs(a.size - b.size) > body * 0.1 or a.bold != b.bold:
                    new = True
                elif indent_style:
                    new = b_indented and not re.match(r"[a-zà-ÿ]", b.text.lstrip())
                else:
                    new = a_terminal and a_short
            else:
                gap = b.y0 - a.y1
                expected = max(leading - (a.y1 - a.y0), 0)
                if abs(a.size - b.size) > max(body * 0.1, 0.6) or a.bold != b.bold:
                    new = True
                elif SCENE_RE.match(a.text) or SCENE_RE.match(b.text):
                    new = True  # quebra de cena (* * *) é sempre um bloco próprio
                elif gap > expected + body * 0.55:
                    new = True
                elif a.size > body * 1.08 and abs(a.size - b.size) < 0.3:
                    new = False  # título grande quebrado em várias linhas
                elif b.x0 > a.x0 + body * 0.6 and (a_terminal or a_short):
                    new = True  # recuo de primeira linha
                elif (indent_amt is not None and abs(b.x0 - left - indent_amt) < 1.5
                      and abs(a.x0 - pleft - indent_amt) < 1.5):
                    new = True  # parágrafo de uma linha só, seguido de outro parágrafo recuado
                elif (justified and a_short and a.x0 - pleft < (indent_amt or 0) + 1.5
                      and not a.text.rstrip().endswith(("-", "\u2010", "\xad"))):
                    new = True  # em texto justificado, linha curta = fim de parágrafo (cartas, endereços)
                elif a_short and a_terminal and not _is_centered(a, pleft, pright, body):
                    new = True
                elif (_is_centered(a, pleft, pright, body) and _is_centered(b, left, right, body) and len(a.text) < 70
                      and a.size <= body * 1.08):
                    new = True  # linhas centralizadas no tamanho do corpo (versos, epígrafes) ficam separadas;
                    # títulos grandes quebrados em várias linhas continuam juntos
                elif b.y0 < a.y0 - body:  # voltou para cima: nova coluna/bloco
                    new = True
        elif prev is not None and prev.is_image:
            new = True

        if new:
            flush()
            cur = Para(l.html.strip(), l.text.strip(), l.size, l.bold, l.italic, l.page, l.x0, l.x1, left, right,
                       gap_before=gap, page_top=prev is None or prev.page != l.page, lines=[l])
        else:
            assert cur is not None
            cur.html = _join_text(cur.html, l.html)
            cur.text = _join_text(cur.text, l.text)
            cur.nlines += 1
            cur.x0 = min(cur.x0, l.x0)
            cur.x1 = max(cur.x1, l.x1)
            cur.lines.append(l)
        prev = l
    flush()
    return paras


def _is_centered(l: Line, left: float, right: float, body: float) -> bool:
    lm, rm = l.x0 - left, right - l.x1
    # linhas quase da largura da coluna são texto justificado recuado (citação em bloco), não centralizado
    narrow = (l.x1 - l.x0) < (right - left) * 0.78
    return narrow and lm > body * 1.5 and rm > body * 1.5 and abs(lm - rm) < body * 2


def _finish(p: Para, body: float) -> None:
    ls = p.lines
    p.centered = bool(ls) and all(_is_centered(l, p.left, p.right, body) for l in ls)
    if not p.centered and p.nlines >= 2:
        # citação em bloco: todas as linhas recuadas dos dois lados
        p.quote = all(l.x0 - p.left > body * 1.5 for l in ls) and all(p.right - l.x1 > body * 1.2 for l in ls[:-1])
    p.html = re.sub(r"\s+", " ", p.html).strip()
    p.text = re.sub(r"\s+", " ", p.text).strip()


def clean(lines: list[Line]) -> Cleaned:
    body = body_font_size(lines)
    lines, removed = remove_running_heads(lines, body)
    build_vocab(lines)
    lines, notes = split_footnotes(lines, body)
    paras = build_paragraphs(lines, body)
    return Cleaned(paras=paras, body_size=body, notes=notes, removed=removed,
                   stats={"removed_running_heads": len(removed), "footnotes": len(notes)})
