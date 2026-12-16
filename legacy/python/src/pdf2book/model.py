"""Modelo intermediário do livro: a fonte única de verdade para todos os formatos.

Tudo que é texto aqui já é *HTML inline* escapado (pode conter <i>, <b>, <abbr>, <a>),
pronto para entrar num XHTML. O `book.json` salvo com --save-json é a serialização disto,
e pode ser editado à mão e reconstruído com `pdf2book book.json`.
"""

from __future__ import annotations

import base64
import json
from dataclasses import asdict, dataclass, field
from pathlib import Path

# Tipos de seção e em qual "matter" do livro eles caem (convenção SE / EPUB 3 Structural Semantics).
FRONT_KINDS = {"dedication", "epigraph", "foreword", "preface", "introduction", "acknowledgments", "prologue-front"}
BACK_KINDS = {"afterword", "appendix", "glossary", "bibliography", "endnotes", "acknowledgments-back"}
BODY_KINDS = {"part", "chapter", "prologue", "epilogue", "interlude"}
ALL_KINDS = FRONT_KINDS | BACK_KINDS | BODY_KINDS


@dataclass
class Block:
    """Um bloco de conteúdo dentro de uma seção."""

    kind: str  # p | quote | break | figure | heading (sub-cabeçalho dentro do capítulo) | verse
    html: str = ""  # conteúdo inline
    src: str = ""  # para figure: nome do arquivo em Book.images
    alt: str = ""
    page: int = 0  # página de origem no PDF (para o relatório)


@dataclass
class Section:
    kind: str = "chapter"
    title: str = ""  # HTML inline, ex.: "The Red Room"
    label: str = ""  # ex.: "Chapter", "Book", "Part"
    number: str = ""  # ex.: "IV" ou "4"
    blocks: list[Block] = field(default_factory=list)
    children: list["Section"] = field(default_factory=list)  # capítulos dentro de uma parte
    page: int = 0
    id: str = ""  # preenchido na montagem (chapter-3, preface...)

    @property
    def is_roman(self) -> bool:
        import re

        return bool(self.number) and bool(re.fullmatch(r"[IVXLCDM]+", self.number))

    def toc_label(self) -> str:
        """Texto da entrada no sumário, no estilo SE: 'IV: The Red Room'."""
        num = self.number
        if num and self.title:
            return f"{num}: {self.title}"
        if num:
            return f"{self.label} {num}".strip() if self.label and not self.is_roman else num
        return self.title or self.kind.capitalize()


@dataclass
class Note:
    id: int
    html: str
    ref_file: str = ""  # arquivo XHTML onde o noteref aparece (preenchido na montagem)


@dataclass
class Book:
    title: str = "Untitled"
    subtitle: str = ""
    author: str = "Unknown"
    lang: str = "en-US"
    description: str = ""
    subjects: list[str] = field(default_factory=list)
    publisher: str = ""
    year: str = ""
    rights: str = ""
    public_domain: bool = False
    fiction: bool | None = None
    source: str = ""  # nome do PDF de origem
    sections: list[Section] = field(default_factory=list)
    notes: list[Note] = field(default_factory=list)
    images: dict[str, bytes] = field(default_factory=dict)  # nome -> bytes (jpg/png)
    cover_image: bytes | None = None  # imagem de fundo da capa (opcional)
    report: list[str] = field(default_factory=list)  # avisos para revisão humana

    # ---------- serialização para --save-json / reconstrução ----------
    def to_json(self) -> str:
        d = asdict(self)
        d["images"] = {k: base64.b64encode(v).decode() for k, v in self.images.items()}
        d["cover_image"] = base64.b64encode(self.cover_image).decode() if self.cover_image else None
        return json.dumps(d, ensure_ascii=False, indent=1)

    @classmethod
    def from_json(cls, text: str) -> "Book":
        d = json.loads(text)

        def sec(sd: dict) -> Section:
            sd = dict(sd)
            sd["blocks"] = [Block(**b) for b in sd.get("blocks", [])]
            sd["children"] = [sec(c) for c in sd.get("children", [])]
            return Section(**sd)

        d["sections"] = [sec(s) for s in d.get("sections", [])]
        d["notes"] = [Note(**n) for n in d.get("notes", [])]
        d["images"] = {k: base64.b64decode(v) for k, v in d.get("images", {}).items()}
        d["cover_image"] = base64.b64decode(d["cover_image"]) if d.get("cover_image") else None
        return cls(**d)

    @classmethod
    def load(cls, path: Path) -> "Book":
        return cls.from_json(Path(path).read_text(encoding="utf-8"))

    def all_sections(self):
        for s in self.sections:
            yield s
            yield from s.children

    def word_count(self) -> int:
        import re

        n = 0
        for s in self.all_sections():
            for b in s.blocks:
                n += len(re.sub(r"<[^>]+>", " ", b.html).split())
        return n
