"""KEPUB (Kobo): igual ao EPUB compatível, mas cada frase é envolvida por
`<span class="koboSpan" id="kobo.P.S">`, o que habilita marcações, estatísticas de
leitura e a navegação precisa dos leitores Kobo. Sem toc.ncx, como no SE."""

from __future__ import annotations

import re
from dataclasses import replace

from lxml import etree

from .compat import XHTML_NS
from .epub import EpubTree

BLOCKS = {"p", "h1", "h2", "h3", "h4", "h5", "h6", "li", "figcaption", "td", "th", "dt", "dd", "blockquote", "header"}
SKIP = {"img", "br", "hr", "svg", "math", "script", "style"}
SENTENCE = re.compile(r"[^.!?…]*[.!?…]+[”’\"')\]]*\s*|[^.!?…]+$")


def _local(el) -> str:
    return etree.QName(el).localname if isinstance(el.tag, str) else ""


class Kobo:
    def __init__(self):
        self.para = 0
        self.seg = 0

    def spans(self, text: str) -> list:
        out = []
        for piece in SENTENCE.findall(text):
            if not piece:
                continue
            if not piece.strip():
                if out:
                    out[-1].tail = (out[-1].tail or "") + piece
                continue
            self.seg += 1
            sp = etree.Element(f"{{{XHTML_NS}}}span", id=f"kobo.{self.para}.{self.seg}")
            sp.set("class", "koboSpan")
            lead = piece[: len(piece) - len(piece.lstrip())]
            if lead and out:
                out[-1].tail = (out[-1].tail or "") + lead
            sp.text = piece.lstrip() if out else piece
            out.append(sp)
        return out

    def wrap(self, el) -> None:
        kids = list(el)
        if el.text and el.text.strip():
            for k, sp in enumerate(self.spans(el.text)):
                el.insert(k, sp)
            el.text = None
        for kid in kids:
            if isinstance(kid.tag, str) and _local(kid) not in SKIP:
                self.wrap(kid)
            if kid.tail and kid.tail.strip():
                spans = self.spans(kid.tail)
                kid.tail = None
                idx = list(el).index(kid)
                for k, sp in enumerate(spans):
                    el.insert(idx + 1 + k, sp)

    def walk(self, el) -> None:
        for child in el:
            if not isinstance(child.tag, str):
                continue
            name = _local(child)
            has_block_child = any(_local(c) in BLOCKS | {"section", "article", "div", "ol", "ul", "figure", "hgroup"} for c in child)
            if name in BLOCKS and not has_block_child:
                if "".join(child.itertext()).strip():
                    self.para += 1
                    self.seg = 0
                    self.wrap(child)
            else:
                self.walk(child)


def kepubify(data: bytes) -> bytes:
    root = etree.fromstring(data)
    body = root.find(f"{{{XHTML_NS}}}body")
    if body is None:
        return data
    Kobo().walk(body)
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + etree.tostring(root, encoding="unicode") + "\n").encode()


def build_kepub(compat: EpubTree) -> EpubTree:
    files = {}
    for path, data in compat.files.items():
        if path.endswith(".ncx"):
            continue
        files[path] = kepubify(data) if path.startswith("text/") and path.endswith(".xhtml") else data
    return replace(compat, files=files)
