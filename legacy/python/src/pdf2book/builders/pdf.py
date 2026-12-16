"""PDF tipografado a partir do EPUB compatível, com WeasyPrint:
capa de página inteira, sumário com números de página, cabeçalhos correntes,
capítulos começando em página ímpar, notas clicáveis e bookmarks do PDF."""

from __future__ import annotations

import re
import tempfile
from pathlib import Path

from lxml import etree

from ..model import Book
from .compat import XHTML_NS
from .epub import EpubTree, read_css


def _matter(body_type: str) -> str:
    if "frontmatter" in body_type:
        return "pdf-front"
    if "backmatter" in body_type:
        return "pdf-back"
    return "pdf-body"


def build_pdf(book: Book, compat: EpubTree, out: Path) -> Path:
    from weasyprint import HTML  # import tardio: weasyprint é pesado

    with tempfile.TemporaryDirectory() as tmp:
        root = Path(tmp)
        for path, data in compat.files.items():
            p = root / path
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_bytes(data)

        file_ids = {}
        parts = ['<section class="pdf-cover"><img alt="" src="images/cover.jpg"/></section>']
        spine = []
        for s in compat.spine:
            spine.append(s)
            if s == "text/imprint.xhtml":
                spine.append("toc.xhtml")  # sumário logo depois do imprint, como num livro impresso
        for path in spine:
            file_ids[path.rsplit("/", 1)[-1]] = "file-" + path.rsplit("/", 1)[-1].replace(".xhtml", "")
        for path in spine:
            doc = etree.fromstring(compat.files[path])
            body = doc.find(f"{{{XHTML_NS}}}body")
            btype = body.get("{http://www.idpf.org/2007/ops}type", "")
            inner = "".join(etree.tostring(c, encoding="unicode") for c in body)
            # links entre arquivos viram âncoras internas
            def fix(m: re.Match) -> str:
                target = m.group(1).rsplit("/", 1)[-1]
                frag = m.group(2)
                if frag:
                    return f'href="#{frag}"'
                return f'href="#{file_ids.get(target, target)}"'

            inner = re.sub(r'href="([^"#:]+\.xhtml)(?:#([^"]+))?"', fix, inner)
            inner = inner.replace('src="../images/', 'src="images/').replace('srcset="../images/', 'srcset="images/')
            name = path.rsplit("/", 1)[-1]
            cls = "pdf-front" if name == "toc.xhtml" else _matter(btype)
            parts.append(f'<div class="pdf-file {cls}" id="{file_ids[name]}">{inner}</div>')

        css = "\n".join(compat.files[f"css/{n}"].decode() for n in ("core.css", "pages.css", "local.css")
                        if f"css/{n}" in compat.files)
        css += "\n" + read_css("print.css")
        html = (f'<!DOCTYPE html><html lang="{book.lang}"><head><meta charset="utf-8"/>'
                f"<title>{re.sub(r'<[^>]+>', '', book.title)}</title>"
                f'<meta name="author" content="{re.sub(r"<[^>]+>", "", book.author)}"/>'
                f"<style>{css}</style></head><body>{''.join(parts)}</body></html>")
        html = html.replace("﻿", "⁠")
        (root / "book.html").write_text(html, encoding="utf-8")
        HTML(filename=str(root / "book.html"), base_url=str(root)).write_pdf(out)
    return out
