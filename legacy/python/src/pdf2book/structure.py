"""Detecção da estrutura do livro (partes, capítulos, front/back matter) a partir dos parágrafos."""

from __future__ import annotations

import difflib
import html
import re
from dataclasses import replace as dc_replace
from collections import Counter
from dataclasses import dataclass

from .clean import Cleaned, Para
from .extract import SUP_CLOSE, SUP_OPEN
from .model import Block, Book, Note, Section
from .typogrify import smart_title, typogrify

NOTEREF_OPEN, NOTEREF_CLOSE = "", ""  # marcador interno: <id>

LABELS = r"chapter|part|book|section|letter|canto|act|scene|volume|stave|fit|tale|story"
SPECIAL = {
    "preface": "preface", "foreword": "foreword", "introduction": "introduction", "prologue": "prologue",
    "epilogue": "epilogue", "afterword": "afterword", "appendix": "appendix", "dedication": "dedication",
    "epigraph": "epigraph", "acknowledgments": "acknowledgments", "acknowledgements": "acknowledgments",
    "glossary": "glossary", "bibliography": "bibliography", "interlude": "interlude", "author's note": "preface",
    "prefácio": "preface", "introdução": "introduction", "apresentação": "foreword", "epílogo": "epilogue",
    "posfácio": "afterword", "apêndice": "appendix", "anexos": "appendix", "agradecimentos": "acknowledgments",
    "referências": "bibliography", "bibliografia": "bibliography", "glossário": "glossary", "dedicatória": "dedication",
    "author’s note": "preface", "note to the reader": "preface", "postscript": "afterword",
}
DECIMAL_RE = re.compile(r"^(\d{1,2})(\.\d{1,2})*\.?\s+[A-ZÀ-Ý]")  # "1. Visão geral", "2.3 Escopo"
DROP = re.compile(r"^(table of )?contents$|^sum[aá]rio$|^[ií]ndice$|^index$|^copyright|^all rights reserved|^also by\b|^title page$|^cover$"
                  r"|^about the (author|publisher)$|^notes?$|^footnotes$|^endnotes$|^half[- ]?title", re.I)
SCENE_BREAK = re.compile(r"^[\s*•·⁂~#◆◇○●✦❧☙§=—–_-]{1,15}$")
NUMBER_WORDS = {w: i + 1 for i, w in enumerate(
    "one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen "
    "eighteen nineteen twenty".split())}
ORDINAL_WORDS = {w: i + 1 for i, w in enumerate(
    "first second third fourth fifth sixth seventh eighth ninth tenth eleventh twelfth".split())}
LABEL_RE = re.compile(
    rf"^(?P<label>{LABELS})\s+(?P<num>[IVXLCDM]+|\d+|[a-z]+(?:[- ][a-z]+)?)\b\.?\s*(?:[:.—–-]\s*)?(?P<title>.*)$", re.I)
NUM_ONLY_RE = re.compile(r"^(?P<num>[IVXLCDM]+|\d{1,3})\.?$")
TOC_LINE_RE = re.compile(r"(\.{3,}|…|\s{2,})\s*\d+$|\s\d{1,4}$")


def to_roman(n: int) -> str:
    vals = [(1000, "M"), (900, "CM"), (500, "D"), (400, "CD"), (100, "C"), (90, "XC"), (50, "L"), (40, "XL"),
            (10, "X"), (9, "IX"), (5, "V"), (4, "IV"), (1, "I")]
    out = ""
    for v, s in vals:
        while n >= v:
            out += s
            n -= v
    return out


def normalize_number(num: str) -> str:
    """Números de capítulo viram romanos, como no padrão SE."""
    n = num.strip().rstrip(".").lower()
    if n.isdigit():
        return to_roman(int(n))
    if re.fullmatch(r"[ivxlcdm]+", n):
        return n.upper()
    n2 = n.replace("-", " ")
    if n2 in NUMBER_WORDS:
        return to_roman(NUMBER_WORDS[n2])
    if n2 in ORDINAL_WORDS:
        return to_roman(ORDINAL_WORDS[n2])
    if n2.startswith("twenty ") and n2.split()[1] in NUMBER_WORDS:
        return to_roman(20 + NUMBER_WORDS[n2.split()[1]])
    return ""


def strip_tags(h: str) -> str:
    return re.sub(r"<[^>]+>", "", h)


@dataclass
class Heading:
    idx: int  # índice no vetor de parágrafos
    level: int  # 1 = parte, 2 = capítulo, 3 = subtítulo interno
    kind: str
    label: str = ""
    number: str = ""
    title: str = ""
    consumed: int = 1  # quantos parágrafos o cabeçalho ocupa (ex.: "Chapter I" + "The Title")


# ------------------------------------------------------------------ candidatos

def _plain_heading_html(p: Para) -> str:
    h = re.sub(r"</?b>", "", p.html)
    h = re.sub(f"{SUP_OPEN}[^{SUP_CLOSE}]*{SUP_CLOSE}", "", h)
    return h.strip().rstrip(".").strip() if not h.strip().endswith("..") else h.strip()


def heading_score(p: Para, body: float) -> float:
    if p.is_image or not p.text or len(p.text) > 150 or p.nlines > 3:
        return 0
    t = p.text.strip()
    if t.endswith((",", ";")) or TOC_LINE_RE.search(t) and not NUM_ONLY_RE.match(t):
        return 0
    ratio = p.size / body
    score = 0.0
    if ratio >= 1.15:
        score += 2 + min(ratio - 1.15, 1.5)
    if LABEL_RE.match(t) and len(t) < 90:
        score += 2
    if NUM_ONLY_RE.match(t):
        score += 1.5
    if DECIMAL_RE.match(t) and len(t) < 90 and (p.bold or ratio >= 1.1 or t.isupper()):
        score += 2 if re.match(r"^\d{1,2}\.?\s", t) else 1.5
    if t.lower().rstrip(".:") in SPECIAL or DROP.match(t):
        score += 2
    if p.centered:
        score += 0.8
    if p.bold:
        score += 0.6
    if t.isupper() and len(t) > 3:
        score += 0.5
    if p.page_top:
        score += 0.5
    if p.gap_before > body * 1.5:
        score += 0.5
    if ratio < 0.95:
        score -= 1.5
    if t.endswith((".", "!", "?")) and len(t.split()) > 6:
        score -= 1.5
    if re.search(r"[a-z]", t[:1] or "x") and not NUM_ONLY_RE.match(t):
        score -= 1.5  # começa com minúscula: continuação de texto
    return score


def _parse_heading(paras: list[Para], i: int, level: int) -> Heading:
    p = paras[i]
    t = strip_tags(_plain_heading_html(p)).strip()
    h = Heading(idx=i, level=level, kind="chapter")
    low = t.lower().rstrip(".:")
    m = LABEL_RE.match(t)
    if low in SPECIAL:
        h.kind = SPECIAL[low]
        h.title = smart_title(_plain_heading_html(p))
    elif m and normalize_number(m.group("num")):
        h.label = m.group("label").capitalize()
        h.number = normalize_number(m.group("num"))
        h.title = smart_title(m.group("title").strip()) if m.group("title").strip() else ""
        if h.label.lower() in ("part", "book", "volume") and level == 2:
            h.level = 1
        h.kind = "part" if h.level == 1 else "chapter"
    elif NUM_ONLY_RE.match(t):
        h.number = normalize_number(NUM_ONLY_RE.match(t).group("num"))
    else:
        h.title = smart_title(_plain_heading_html(p))
        if level == 1:
            h.kind = "part"
    # título na linha seguinte ("Chapter I" \n "The Beginning")
    if not h.title and h.kind in ("chapter", "part") and i + 1 < len(paras):
        n = paras[i + 1]
        if (not n.is_image and n.short and n.page == p.page and (n.centered or n.size > p.size * 0.85 and n.size >= paras[i].size * 0.7)
                and not n.text.rstrip().endswith((",", ";")) and len(n.text) < 120 and heading_score(n, p.size) > -1
                and (n.centered or n.bold or n.text.isupper() or n.size > 1.05 * min(p.size, n.size))):
            h.title = smart_title(_plain_heading_html(n))
            h.consumed = 2
    return h


def detect_headings(paras: list[Para], body: float, outline: list[tuple[int, str, int]], report: list[str]) -> list[Heading]:
    # 1) PDF com sumário embutido (bookmarks): é a fonte mais confiável
    heads = _from_outline(paras, outline, report)
    if heads:
        return heads

    # 2) heurística por estilo
    scored = [(i, heading_score(p, body)) for i, p in enumerate(paras)]
    cands = [i for i, s in scored if s >= 2.5]
    if not cands:
        report.append("Nenhum capítulo detectado: o livro vai sair como uma seção única.")
        return []
    # "assinatura" visual de cada candidato (tamanho arredondado + negrito)
    sig = lambda p: (round(p.size / body, 1), p.bold)  # noqa: E731
    counts = Counter(sig(paras[i]) for i in cands)
    labeled = [i for i in cands if LABEL_RE.match(paras[i].text) or NUM_ONLY_RE.match(paras[i].text)
               or paras[i].text.lower().rstrip(".:") in SPECIAL or re.match(r"^\d{1,2}\.?\s", paras[i].text)]
    chapter_sig = Counter(sig(paras[i]) for i in labeled).most_common(1)[0][0] if labeled else counts.most_common(1)[0][0]
    chap_ratio = chapter_sig[0]

    heads: list[Heading] = []
    skip_until = -1
    for i in cands:
        if i <= skip_until:
            continue
        p = paras[i]
        r = round(p.size / body, 1)
        if r > chap_ratio + 0.15 and counts[sig(p)] < counts[chapter_sig]:
            level = 1
        elif r >= chap_ratio - 0.05 or sig(p) == chapter_sig or i in labeled:
            level = 2
        else:
            level = 3
        if re.match(r"^\d{1,2}\.\d", p.text):
            level = 3  # "2.1 Subseção" é subtítulo dentro do capítulo "2."
        h = _parse_heading(paras, i, level)
        heads.append(h)
        skip_until = i + h.consumed - 1
    # entradas de um sumário impresso: o mesmo título reaparece depois, e aqui não tem texto próprio
    original = list(heads)

    def words_after(k: int) -> int:  # medido contra a lista original, antes das remoções
        end = original[k + 1].idx if k + 1 < len(original) else len(paras)
        return sum(len(p.text.split()) for p in paras[original[k].idx + original[k].consumed:end])

    seen_later: dict[str, int] = {}
    for k in range(len(heads) - 1, -1, -1):
        key = re.sub(r"^[\d ]+", "", _norm(paras[heads[k].idx].text))  # "16 referencias" == "referencias"
        if key in seen_later and words_after(k) < 60:
            heads[k] = None  # type: ignore[call-overload]
        else:
            seen_later.setdefault(key, k)
    heads = [h for h in heads if h is not None]

    # folha de rosto: os primeiros "cabeçalhos" das páginas iniciais que não têm texto próprio
    # (título, "By Fulano", editora) não são partes nem capítulos; ficam para _guess_title_author
    pos = {id(h): k for k, h in enumerate(original)}
    while heads:
        h = heads[0]
        p = paras[h.idx]
        by_line = re.match(r"^by\s+\S", p.text.strip(), re.I)
        special = h.kind not in ("chapter", "part")
        if (p.page > 4 or special or LABEL_RE.match(p.text) or NUM_ONLY_RE.match(p.text.strip())
                or (words_after(pos[id(h)]) >= 40 and not by_line) or len(heads) == 1):
            break
        heads.pop(0)
    heads = [h for h in heads if not re.match(r"^by\s+\S", paras[h.idx].text.strip(), re.I)
             or words_after(pos[id(h)]) >= 150]
    # se não há capítulos "de verdade", sobe o nível 1 para capítulo
    if not any(h.level == 2 for h in heads):
        for h in heads:
            if h.level == 1:
                h.level, h.kind = 2, ("chapter" if h.kind == "part" else h.kind)
    # partes só fazem sentido se houver capítulos depois delas
    return heads


def _norm(s: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", strip_tags(s).lower()).strip()


def _from_outline(paras: list[Para], outline, report: list[str]) -> list[Heading]:
    entries = [(lvl, t, pg) for lvl, t, pg in outline if t and not DROP.match(t.strip()) and pg > 0]
    if len(entries) < 2:
        return []
    levels = sorted({lvl for lvl, _, _ in entries})
    # uma única entrada no nível mais alto (com tudo abaixo dela) é o título do livro, não uma parte
    if len(levels) > 1 and sum(1 for l, _, _ in entries if l == levels[0]) == 1:
        entries = [e for e in entries if e[0] != levels[0]]
        levels = levels[1:]
    if len(entries) < 2:
        return []
    n0 = sum(1 for l, _, _ in entries if l == levels[0])
    has_parts = len(levels) > 1 and 2 <= n0 < sum(1 for l, _, _ in entries if l == levels[1])
    heads: list[Heading] = []
    hits = 0
    used: set[int] = set()
    for lvl, title, pg in entries:
        target = _norm(title)
        best, best_r = None, 0.0
        for i, p in enumerate(paras):
            if p.page < pg - 1 or p.page > pg or p.is_image or i in used:
                continue
            cand = _norm(p.text)
            if i + 1 < len(paras):
                cand2 = _norm(p.text + " " + paras[i + 1].text)
            else:
                cand2 = cand
            r = max(difflib.SequenceMatcher(None, target, cand).ratio(), difflib.SequenceMatcher(None, target, cand2).ratio())
            if r > best_r:
                best, best_r = i, r
        if best is None or best_r < 0.6:
            continue
        hits += 1
        used.add(best)
        level = 1 if has_parts and lvl == levels[0] else (2 if not has_parts or lvl == levels[1] else 3)
        h = _parse_heading(paras, best, level)
        if not h.number and len(_norm(title)) > len(_norm(h.title)):
            h.title = smart_title(html.escape(title, quote=False))  # o bookmark tem o título completo
        heads.append(h)
    if hits < len(entries) * 0.6:
        report.append(f"Sumário do PDF (bookmarks) só bateu com {hits}/{len(entries)} títulos; usando heurística.")
        return []
    report.append(f"Estrutura obtida dos bookmarks do PDF ({hits} entradas).")
    heads.sort(key=lambda h: h.idx)
    return heads


# ------------------------------------------------------------------ montagem

class NoteResolver:
    def __init__(self, notes: dict[tuple[int, str], str]):
        self.raw = notes
        self.notes: list[Note] = []
        self.used: set[tuple[int, str]] = set()

    def resolve(self, html: str, page: int, pages: set[int]) -> str:
        def rep(m: re.Match) -> str:
            marker = m.group(1).strip()
            for pg in [page, *sorted(pages)]:
                key = (pg, marker)
                if key in self.raw and key not in self.used:
                    self.used.add(key)
                    nid = len(self.notes) + 1
                    self.notes.append(Note(id=nid, html=self.raw[key]))
                    return f"{NOTEREF_OPEN}{nid}{NOTEREF_CLOSE}"
            return ""  # sobrescrito sem nota correspondente: descarta

        return re.sub(f"{SUP_OPEN}([^{SUP_CLOSE}]*){SUP_CLOSE}", rep, html)


def _blocks(paras: list[Para], resolver: NoteResolver, sub_heads: set[int], offset: int = 0) -> list[Block]:
    """`offset` é o índice global do primeiro parágrafo (sub_heads usa índices globais)."""
    out: list[Block] = []
    for i, p in enumerate(paras, start=offset):
        if p.is_image:
            out.append(Block("figure", src=p.image_name, alt="", page=p.page + 1))
            continue
        if SCENE_BREAK.match(p.text) and len(p.text.strip()) <= 15:
            if out and out[-1].kind != "break":
                out.append(Block("break", page=p.page + 1))
            continue
        pages = {l.page for l in p.lines}
        h = resolver.resolve(p.html, p.page, pages)
        if p.italic and not p.bold:
            h = f"<i>{h}</i>"
        if i in sub_heads:
            out.append(Block("heading", typogrify(smart_title(_plain_heading_html(p))), page=p.page + 1))
        elif p.quote:
            out.append(Block("quote", typogrify(h), page=p.page + 1))
        else:
            out.append(Block("p", typogrify(h), page=p.page + 1))
    return out


def _cut_trailing_toc(body: list[Para], report: list[str]) -> list[Para]:
    """Sumário impresso no fim do livro (ou de uma seção): "Contents" seguido só de linhas curtas."""
    for k, p in enumerate(body):
        if not p.is_image and re.fullmatch(r"(table of )?contents|sum[aá]rio|[ií]ndice", p.text.strip().rstrip(".:"), re.I):
            rest = body[k + 1:]
            if all(len(r.text.split()) <= 12 for r in rest if not r.is_image):
                report.append(f"Descartado sumário impresso no fim (pág. {p.page + 1}, {len(rest)} linhas).")
                return body[:k]
    return body


def build_book(cl: Cleaned, outline, meta: dict, report: list[str]) -> Book:
    paras = cl.paras
    heads = detect_headings(paras, cl.body_size, outline, report)
    return assemble(paras, heads, cl, meta, report)


_NAME_TITLES = {"Mr", "Mrs", "Dr", "St", "Sir", "Lady", "Lord", "Miss", "Mme", "Capt", "Col", "Prof"}


def word_casing(paras: list[Para]) -> dict[str, str]:
    """Para cada palavra, a grafia mais comum no meio de frases (fora de começo de frase e de trechos
    todos em maiúsculas): diz se "FOSTER" deve virar "Foster" e "SQUAT" virar "squat"."""
    counts: dict[str, Counter] = {}
    for p in paras:
        if p.is_image or p.text.isupper():
            continue
        for m in re.finditer(r"(?<=[a-zà-ÿ,;:’\u2019)] )([A-Za-zÀ-ÿ’']+)", p.text):
            w = m.group(1)
            if w.isupper() and len(w) > 1:
                form = "upper"
            elif w[0].isupper():
                form = "title"
            else:
                form = "lower"
            counts.setdefault(w.lower(), Counter())[form] += 1
    return {w: c.most_common(1)[0][0] for w, c in counts.items()}


def decap_opening(html: str, casing: dict[str, str]) -> str:
    """Abertura de capítulo em caixa alta tipográfica ("A SQUAT grey building", "THE Park Lane",
    "BY EIGHT O’CLOCK the") volta ao normal, como no SE: o destaque da primeira linha é papel do CSS.
    A grafia de cada palavra vem do resto do livro (nome próprio continua com maiúscula)."""
    cut = html.find("<")
    head, tail = (html, "") if cut < 0 else (html[:cut], html[cut:])
    tokens = re.split(r"(\s+)", head)
    out: list[str] = []
    n_words = 0
    strong = False
    stopped = False
    for k, tok in enumerate(tokens):
        if stopped or not tok.strip():
            out.append(tok)
            continue
        letters = re.sub(r"[^A-Za-zÀ-ÿ]", "", tok)
        m = re.match(r"^(.*?[A-ZÀ-Ý])([-—–])([a-zà-ÿ].*)$", tok)  # "SCIENCE-you"
        if letters and letters.isupper():
            out.append(_recase(tok, casing, first=n_words == 0))
            strong |= sum(c.isupper() for c in letters) >= 2
            n_words += 1
            continue
        if m and m.group(1).upper() == m.group(1):
            out.append(_recase(m.group(1), casing, first=n_words == 0) + m.group(2) + m.group(3))
            strong |= len(re.sub(r"[^A-ZÀ-Ý]", "", m.group(1))) >= 2
            n_words += 1
        stopped = True
        if not (m and out[-1] != tok):
            out.append(tok)
    if not stopped or not strong:  # parágrafo todo em maiúsculas (placa, carta) ou sem caixa alta real
        return html
    return "".join(out) + tail


def _recase(word: str, casing: dict[str, str], first: bool) -> str:
    core = re.sub(r"^[^A-Za-zÀ-ÿ]+|[^A-Za-zÀ-ÿ]+$", "", word)
    if not core or core in ("I", "O") or re.fullmatch(r"I[’']\w+", core):  # I, I’M, I’LL
        return word
    key = core.lower()
    form = casing.get(key, "lower")
    if core.rstrip(".").capitalize() in _NAME_TITLES or form == "title" or first:
        new = key[0].upper() + key[1:]
    elif form == "upper":
        new = core
    else:
        new = key
    return word.replace(core, new, 1)


def assemble(paras: list[Para], heads: list[Heading], cl: Cleaned, meta: dict, report: list[str]) -> Book:
    book = Book()
    resolver = NoteResolver(cl.notes)
    top_heads = [h for h in heads if h.level <= 2]
    casing = word_casing(paras)
    sub_idx = {h.idx for h in heads if h.level == 3}

    # conteúdo antes do primeiro cabeçalho (folha de rosto, copyright, sumário impresso...)
    first = top_heads[0].idx if top_heads else len(paras)
    front = paras[:first]
    front_words = sum(len(p.text.split()) for p in front if not p.is_image)
    if front:
        _guess_title_author(front, cl.body_size, meta)
        if front_words > 400 and top_heads:
            s = Section(kind="preface", title="", page=front[0].page + 1, blocks=_blocks(front, resolver, sub_idx, 0))
            book.sections.append(s)
            report.append(f"Texto antes do 1º capítulo ({front_words} palavras) virou uma seção sem título "
                          "(edite o book.json se for folha de rosto/copyright).")
        elif front_words:
            report.append(f"Descartado texto inicial ({front_words} palavras: folha de rosto, créditos, sumário). "
                          f"Início: “{' '.join(p.text for p in front if p.text)[:160]}…”")
    if not top_heads:
        s = Section(kind="chapter", title="", blocks=_blocks(paras, resolver, sub_idx))
        book.sections.append(s)

    current_part: Section | None = None
    for n, h in enumerate(top_heads):
        end = top_heads[n + 1].idx if n + 1 < len(top_heads) else len(paras)
        body = _cut_trailing_toc(paras[h.idx + h.consumed: end], report)
        if body and not body[0].is_image:
            fixed = decap_opening(body[0].html, casing)
            if fixed != body[0].html:
                body = [dc_replace(body[0], html=fixed, text=strip_tags(fixed))] + body[1:]
        raw_title = strip_tags(paras[h.idx].text).strip()
        if h.kind == "drop" or DROP.match(raw_title.rstrip(".:")):
            words = sum(len(p.text.split()) for p in body)
            report.append(f"Seção descartada: “{raw_title}” ({words} palavras) na pág. {paras[h.idx].page + 1}.")
            continue
        sec = Section(kind=h.kind, label=h.label, number=h.number, title=typogrify(h.title),
                      page=paras[h.idx].page + 1, blocks=_blocks(body, resolver, sub_idx, h.idx + h.consumed))
        if h.level == 1 and h.kind in ("part", "chapter"):
            current_part = sec
            sec.kind = "part"
            # texto entre o título da parte e o 1º capítulo fica na própria parte
            book.sections.append(sec)
        elif current_part is not None and sec.kind in ("chapter", "interlude"):
            current_part.children.append(sec)
        else:
            if sec.kind not in ("chapter", "interlude"):
                current_part = None  # seção especial encerra a parte corrente
            book.sections.append(sec)

    book.notes = resolver.notes
    unused = len(cl.notes) - len(resolver.used)
    if unused:
        report.append(f"{unused} nota(s) de rodapé sem chamada correspondente no texto foram ignoradas.")
    book.title = meta.get("title") or "Untitled"
    book.author = meta.get("author") or "Unknown"
    return book


def _guess_title_author(front: list[Para], body: float, meta: dict) -> None:
    """Sem metadados no PDF, o maior texto das primeiras páginas é o título; 'by X' é o autor."""
    first_pages = [p for p in front if p.page <= 3 and not p.is_image and p.text]
    if not first_pages:
        return
    if not meta.get("title"):
        cands = [p for p in first_pages
                 if not re.match(r"^by\s", p.text.strip(), re.I) and not DROP.match(_norm(p.text))
                 and not re.search(r"https?://|www\.|@", p.text) and len(p.text.split()) <= 20]
        if cands:
            top = max(p.size for p in cands)
            biggest = next(p for p in cands if p.size == top)  # o primeiro entre os maiores
            if biggest.size > body * 1.2:
                meta["title"] = smart_title(strip_tags(biggest.text))
    if not meta.get("year"):
        # ano de publicação: linha de copyright/editora; datas completas ("18 de maio de 2002",
        # "May 18, 2002") costumam ser a data da digitalização, não da obra
        months = (r"jan|feb|fev|mar|apr|abr|may|mai|jun|jul|aug|ago|sep|set|oct|out|nov|dec|dez")
        scored = []
        for p in first_pages:
            t = p.text
            m = re.search(r"\b(1[5-9]\d\d|20\d\d)\b", t)
            if not m or re.search(rf"\b\d{{1,2}}\s*(de\s+)?({months})\w*|({months})\w*\.?\s+\d{{1,2}},", t, re.I):
                continue
            score = 2 if re.search(r"©|copyright|publish|edition|edição|printed|impresso|:.*,\s*\d{4}", t, re.I) else 1
            scored.append((score, m.group(1)))
        if scored:
            meta["year"] = max(scored, key=lambda x: x[0])[1]
    if not meta.get("author"):
        for p in first_pages:
            m = re.match(r"^by\s+(.+)$", p.text.strip(), re.I)
            if m:
                meta["author"] = smart_title(m.group(1).strip().rstrip("."))
                break
