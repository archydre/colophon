"""Tipografia no estilo Standard Ebooks (inglês).

Opera sobre HTML inline: só o texto entre as tags é alterado, mas o contexto de
caracteres atravessa as tags (para acertar aspas como `<i>"Hello"</i>`).

Regras principais (SE Manual of Style, cap. 8):
- aspas e apóstrofos curvos;
- travessão (em dash) sem espaços, com word joiner (U+2060) antes;
- en dash em intervalos numéricos;
- reticências como "…" com hair space antes quando segue uma palavra;
- <abbr> em títulos (Mr., Dr.) com espaço não separável depois;
- hair space entre aspas aninhadas consecutivas.
"""

from __future__ import annotations

import re

WJ = "⁠"  # word joiner
NBSP = " "
HAIR = " "

TAG_RE = re.compile(r"(<[^>]+>)")

NAME_TITLES = ["Mr", "Mrs", "Messrs", "Mssrs", "Dr", "Drs", "Prof", "Rev", "Revd", "Capt", "Col", "Gen", "Lt",
               "Sgt", "Hon", "Gov", "Supt", "Insp", "Fr", "Mme", "Mlle", "Esq", "Jr", "Sr", "Bros"]
OPEN_CONTEXT = set(" \t\n" + NBSP + "([{—–‘“" + HAIR + WJ + "-/")

# apóstrofos iniciais comuns em inglês ('tis, 'em, '90s...)
ELISIONS = re.compile(r"^(?:tis|twas|twere|twill|em|n|cause|bout|neath|round|til|till|ere|e|im|er|ow|ave|appen|ad|\d\d)s?\b", re.I)


def _smart_quotes(segments: list[str]) -> list[str]:
    prev = " "
    out = []
    for seg in segments:
        if seg.startswith("<"):
            out.append(seg)
            continue
        chars = list(seg)
        for i, ch in enumerate(chars):
            nxt = chars[i + 1] if i + 1 < len(chars) else ""
            if ch == '"':
                chars[i] = "“" if prev in OPEN_CONTEXT else "”"
            elif ch == "'":
                if prev in OPEN_CONTEXT:
                    rest = "".join(chars[i + 1: i + 8])
                    chars[i] = "’" if ELISIONS.match(rest) else "‘"
                else:
                    chars[i] = "’"
            elif ch in "`":
                chars[i] = "‘"
            prev = chars[i]
            _ = nxt
        out.append("".join(chars))
    return out


def _text_rules(t: str) -> str:
    t = t.replace("\xad", "").replace("\u2015", "—")  # U+2015 (barra horizontal) usado como travessão
    t = re.sub(r"[ \t\r\n]+", " ", t)
    # reticências
    t = re.sub(r"\.\s?\.\s?\.", "…", t)
    # travessões: "--", " - ", " – " (en dash espaçado usado como em dash) e " — "
    t = re.sub(r"\s*---?\s*", "—", t)
    t = re.sub(r"(?<=\w) - (?=\w)", "—", t)
    t = re.sub(r"\s+[–—]\s+", "—", t)
    t = re.sub(r"\s+—", "—", t)
    t = re.sub(r"—\s+(?=[\w‘“])", "—", t)
    # intervalos numéricos: 1890-1900 -> 1890–1900
    t = re.sub(r"(?<=\d)-(?=\d)", "–", t)
    # espaço antes de pontuação
    t = re.sub(r" +([,.;:!?])", r"\1", t)
    # nome de títulos -> <abbr> + nbsp (feito antes de escapar? o texto já vem escapado)
    return t


def _abbr(html: str) -> str:
    pat = r"\b(" + "|".join(NAME_TITLES) + r")\.(\s+|" + NBSP + ")?"

    def rep(m: re.Match) -> str:
        space = NBSP if m.group(2) else ""
        return f'<abbr epub:type="z3998:name-title">{m.group(1)}.</abbr>{space}'

    parts = TAG_RE.split(html)
    inside_abbr = False
    for i, p in enumerate(parts):
        if p.startswith("<"):
            if p.startswith("<abbr"):
                inside_abbr = True
            elif p.startswith("</abbr"):
                inside_abbr = False
            continue
        if not inside_abbr:
            p = re.sub(pat, rep, p)
            p = re.sub(r"\b(etc|i\.e|e\.g|viz|cf|vs)\.", r"<abbr>\1.</abbr>", p)
            p = re.sub(r"\b([AP])\.\s?M\.", lambda m: f"<abbr>{m.group(1).lower()}.m.</abbr>", p)
        parts[i] = p
    return "".join(parts)


def typogrify(html: str) -> str:
    if not html:
        return html
    segs = TAG_RE.split(html)
    segs = [s if s.startswith("<") else _text_rules(s) for s in segs]
    segs = _smart_quotes(segs)
    out = "".join(segs)
    # word joiner antes do travessão (evita que ele comece uma linha)
    out = re.sub(f"{WJ}?—", f"{WJ}—", out)
    # espaço comum entre aspas aninhadas vira hair space: “ ‘ -> “‘  e  ’ ” -> ’”
    out = re.sub(r"([“‘])[ \u2009\u202f\u200a]([“‘’])", r"\1\2", out)  # inclui “ ’Fore (elisão)
    out = re.sub(r"([”’])[ \u2009\u202f]([”])", r"\1\2", out)
    # hair space entre aspas consecutivas: “‘ ou ’”
    out = re.sub(r"“([‘’])", rf"“{HAIR}\1", out)
    out = re.sub(r"‘([“])", rf"‘{HAIR}\1", out)
    out = re.sub(r"([”’])([”’])", rf"\1{HAIR}\2", out)
    # reticências depois de texto: word joiner + hair space + word joiner (como o SE), nunca no começo de linha
    out = re.sub(rf"(?<=[^\s“‘(\[{WJ}{HAIR}])[ {HAIR}{WJ}]*…", f"{WJ}{HAIR}{WJ}…", out)
    out = _abbr(out)
    # aspas fora de itálico: <i>“Hello”</i> fica como está; espaços duplos residuais
    out = re.sub(r" {2,}", " ", out)
    return out.strip()


def smart_title(text: str) -> str:
    """Normaliza títulos em CAIXA ALTA para Title Case (o SE nunca usa caixa alta em títulos)."""
    letters = re.sub(r"[^A-Za-z]", "", re.sub(r"<[^>]+>", "", text))
    if len(letters) < 3 or not letters.isupper():
        return text
    small = {"a", "an", "the", "and", "but", "or", "nor", "for", "so", "yet", "at", "by", "in", "of", "on", "to",
             "up", "as", "from", "into", "with", "over",
             # português/espanhol, para títulos em caixa alta de outros idiomas
             "de", "da", "do", "das", "dos", "e", "em", "no", "na", "nos", "nas", "o", "os", "um", "uma", "por",
             "para", "com", "del", "la", "las", "el", "los", "y"}
    parts = TAG_RE.split(text)
    first = True
    for i, p in enumerate(parts):
        if p.startswith("<"):
            continue
        words = re.split(r"(\s+)", p)
        for j, w in enumerate(words):
            if not w.strip():
                continue
            lw = w.lower()
            if re.fullmatch(r"[IVXLCDM]+[.:]?", w):
                words[j] = w  # numerais romanos ficam em maiúsculas
            elif not first and lw in small:
                words[j] = lw
            else:
                words[j] = re.sub(r"[a-z]", lambda m: m.group(0).upper(), lw, count=1)
            first = False
        parts[i] = "".join(words)
    return "".join(parts)
