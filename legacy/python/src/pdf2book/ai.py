"""Revisão opcional da estrutura com o Claude.

Só é usada quando há credenciais (ANTHROPIC_API_KEY ou `ant auth login`) e --no-ai não foi passado.
Envia apenas os *candidatos a título* (texto curto + pistas de estilo) e o começo do livro,
nunca o texto inteiro, então o custo fica baixo. Qualquer erro cai de volta na heurística.
"""

from __future__ import annotations

import html
from typing import Literal

from pydantic import BaseModel, Field

from .clean import Cleaned
from .structure import Heading, heading_score, normalize_number

MODEL = "claude-opus-5-5"

Kind = Literal["part", "chapter", "preface", "foreword", "introduction", "prologue", "epilogue", "afterword",
               "appendix", "dedication", "epigraph", "acknowledgments", "glossary", "bibliography", "interlude",
               "drop"]


class AIHeading(BaseModel):
    index: int = Field(description="The candidate's index, exactly as given.")
    level: Literal[1, 2, 3] = Field(description="1 = part/book division, 2 = chapter-level section, 3 = subheading inside a chapter.")
    kind: Kind = Field(description="Semantic type. Use 'drop' for content that should not be in the ebook: printed table of contents, copyright page, index, 'also by', title-page leftovers.")
    label: str = Field(description="Label word such as 'Chapter', 'Part', 'Book', or empty.")
    number: str = Field(description="Number as printed (e.g. 'IV', '4', 'Four'), or empty.")
    title: str = Field(description="Title text in normal Title Case (not ALL CAPS), without label/number, or empty.")
    consumes_next: bool = Field(description="True if the NEXT candidate/paragraph is this heading's title line and must be merged into it.")


class AIBook(BaseModel):
    title: str
    subtitle: str
    author: str
    year: str = Field(description="Year of original publication if stated, else empty.")
    fiction: bool | None = Field(description="True for fiction, False for non-fiction, null if unsure.")
    headings: list[AIHeading]


SYSTEM = """You are an expert ebook producer working to Standard Ebooks conventions.
You receive lines extracted from a PDF book: candidate headings with typographic hints, plus the first lines of the book.
Decide which candidates are real structural headings (parts, chapters, front/back matter) and which are ordinary text,
running heads, or table-of-contents entries. Only output real headings, in document order, using the given indexes.
Chapters inside a part are level 2; the part itself is level 1. A heading split over two candidates (e.g. 'CHAPTER I'
followed by 'THE BEGINNING') is one heading: output the first index with consumes_next=true.
Content to omit from the ebook (printed contents page, copyright page, index) gets kind 'drop'."""


def available() -> bool:
    try:
        import anthropic  # noqa: F401
    except ImportError:
        return False
    import os
    from pathlib import Path

    # chave/token no ambiente, ou um perfil salvo por `ant auth login` (o SDK lê os dois sozinho)
    return bool(os.environ.get("ANTHROPIC_API_KEY") or os.environ.get("ANTHROPIC_AUTH_TOKEN")
                or os.environ.get("ANTHROPIC_PROFILE") or any(Path("~/.config/anthropic").expanduser().glob("*")))


def refine(cl: Cleaned, meta: dict, report: list[str]) -> list[Heading] | None:
    import anthropic

    paras = cl.paras
    body = cl.body_size
    cands = [i for i, p in enumerate(paras) if heading_score(p, body) >= 1.0][:800]
    if not cands:
        return None
    lines = []
    for i in cands:
        p = paras[i]
        flags = "".join(f for f, on in (("C", p.centered), ("B", p.bold), ("T", p.page_top), ("U", p.text.isupper())) if on)
        nxt = paras[i + 1].text[:80] if i + 1 < len(paras) else ""
        lines.append(f"[{i}] p{p.page + 1} size×{p.size / body:.2f} {flags or '-'} | {p.text[:120]} || next: {nxt}")
    opening = "\n".join(p.text[:200] for p in paras[:40] if p.text)
    prompt = (f"PDF metadata: title={meta.get('title')!r}, author={meta.get('author')!r}\n\n"
              f"First lines of the book:\n{opening}\n\n"
              "Candidates (flags: C=centered, B=bold, T=top of page, U=all caps):\n" + "\n".join(lines))

    client = anthropic.Anthropic()
    try:
        resp = client.beta.messages.parse(
            model=MODEL,
            max_tokens=16000,
            system=SYSTEM,
            messages=[{"role": "user", "content": prompt}],
            output_format=AIBook,
            betas=["server-side-fallback-2026-07-01"],
            fallbacks="default",
        )
    except anthropic.APIConnectionError:
        report.append("Claude: sem conexão; usando só a heurística.")
        return None
    except anthropic.AuthenticationError:
        report.append("Claude: credenciais inválidas; usando só a heurística.")
        return None
    except anthropic.APIStatusError as e:
        report.append(f"Claude: erro da API ({e.status_code}); usando só a heurística.")
        return None
    if resp.stop_reason == "refusal" or resp.parsed_output is None:
        report.append("Claude não retornou uma estrutura válida; usando só a heurística.")
        return None

    out: AIBook = resp.parsed_output
    for k in ("title", "author", "subtitle", "year"):
        v = getattr(out, k)
        if v and not meta.get(k):
            meta[k] = v
    if out.fiction is not None:
        meta["fiction"] = out.fiction

    valid = set(cands)
    heads: list[Heading] = []
    for h in sorted(out.headings, key=lambda h: h.index):
        if h.index not in valid:
            continue
        kind = "chapter" if h.kind == "drop" else h.kind
        hd = Heading(idx=h.index, level=h.level, kind=kind, label=h.label.strip().capitalize(),
                     number=normalize_number(h.number) if h.number else "",
                     title=html.escape(h.title.strip(), quote=False), consumed=2 if h.consumes_next else 1)
        if h.kind == "drop":
            hd.kind = "drop"
        if hd.kind == "part":
            hd.level = 1
        heads.append(hd)
    report.append(f"Estrutura revisada pelo Claude ({MODEL}): {len(heads)} cabeçalhos.")
    return heads
