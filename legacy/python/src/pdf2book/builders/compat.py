"""EPUB "compatível": deriva da árvore avançada aplicando as mesmas transformações que
o SE aplica entre `_advanced.epub` e `.epub`:

- SVG → PNG 1x/2x com srcset; capa → cover.jpg;
- seletores modernos → classes (`[epub|type~="x"]` → `.epub-type-contains-word-x`,
  `:has(h2)` → `.has-h2`, `:nth-child(n)` → `.nth-child-n`, `:first-child` → `.first-child`...),
  e as classes correspondentes são gravadas no XHTML;
- shorthands de margin/padding expandidos; prefixos -webkit-/-moz-/adobe- e page-break-*;
- word joiner (U+2060) → U+FEFF, que leitores antigos entendem.
"""

from __future__ import annotations

import re
from dataclasses import replace

from lxml import etree

from .. import cover
from .epub import EPUB_NS, EpubTree

XHTML_NS = "http://www.w3.org/1999/xhtml"
EPUB_TYPE = f"{{{EPUB_NS}}}type"


def class_for_word(word: str) -> str:
    return "epub-type-contains-word-" + re.sub(r"[^a-z0-9]+", "-", word.lower()).strip("-")


# ------------------------------------------------------------------ CSS

def _expand_box(prop: str, value: str) -> list[tuple[str, str]]:
    important = ""
    if "!important" in value:
        value = value.replace("!important", "").strip()
        important = " !important"
    v = value.split()
    if len(v) == 1:
        t = r = b = l = v[0]
    elif len(v) == 2:
        t, r = v
        b, l = v
    elif len(v) == 3:
        t, r, b = v
        l = r
    elif len(v) == 4:
        t, r, b, l = v
    else:
        return [(prop, value + important)]
    return [(f"{prop}-top", t + important), (f"{prop}-right", r + important),
            (f"{prop}-bottom", b + important), (f"{prop}-left", l + important)]


def _compat_decls(body: str) -> str:
    out = []
    for decl in [d.strip() for d in body.split(";") if d.strip()]:
        if ":" not in decl:
            continue
        prop, value = [x.strip() for x in decl.split(":", 1)]
        if prop in ("margin", "padding"):
            out.extend(_expand_box(prop, value))
            continue
        if prop == "hyphens":
            out += [("adobe-hyphenate", "none" if value == "none" else "auto"), ("-webkit-hyphens", value),
                    ("-moz-hyphens", value), (prop, value)]
            continue
        if prop in ("break-after", "break-before", "break-inside"):
            out.append((prop, value))
            legacy = {"avoid": "avoid", "page": "always", "right": "right", "left": "left"}.get(value)
            if legacy:
                out.append(("page-" + prop, legacy))
            continue
        if prop == "text-wrap" or prop == "hanging-punctuation":
            out.append((prop, value))
            continue
        out.append((prop, value))
    return "".join(f"\t{p}: {v};\n" for p, v in out)


PSEUDOS = re.compile(r":(first-child|last-child|nth-child\((\d+)\)|nth-last-child\((\d+)\)|nth-of-type\((\d+)\)|"
                     r"first-of-type|last-of-type|has\(\s*>?\s*([a-z0-9]+)\s*\))")
ETYPE_SEL = re.compile(r'\[epub\|type~="([^"]+)"\]')


def _pseudo_class(m: re.Match) -> str:
    name = m.group(1)
    if name.startswith("nth-child"):
        return f".nth-child-{m.group(2)}"
    if name.startswith("nth-last-child"):
        return f".nth-last-child-{m.group(3)}"
    if name.startswith("nth-of-type"):
        return f".nth-of-type-{m.group(4)}"
    if name.startswith("has"):
        return f".has-{m.group(5)}"
    return "." + name


def compat_css(css: str) -> tuple[str, set[str]]:
    """Retorna o CSS compatível e o conjunto de pseudo-classes que precisam virar classes no XHTML."""
    needed: set[str] = set()

    def sel(s: str) -> str:
        for m in PSEUDOS.finditer(s):
            needed.add(_pseudo_class(m)[1:])
        s = PSEUDOS.sub(_pseudo_class, s)
        return ETYPE_SEL.sub(lambda m: "." + class_for_word(m.group(1)), s)

    def block(i: int, depth: int) -> tuple[str, int]:
        out = []
        ind = "\t" * depth
        while i < len(css):
            while i < len(css) and css[i].isspace():
                i += 1
            if i >= len(css):
                break
            if css.startswith("/*", i):
                j = css.index("*/", i) + 2
                out.append(ind + css[i:j] + "\n\n")
                i = j
                continue
            if css[i] == "}":
                return "".join(out), i + 1
            brace = css.find("{", i)
            semi = css.find(";", i)
            if css[i] == "@" and semi != -1 and (brace == -1 or semi < brace):
                i = semi + 1  # @charset/@namespace: recolocados no cabeçalho
                continue
            prelude = " ".join(css[i:brace].split())
            if prelude.startswith(("@media", "@supports", "@layer")):
                inner, i = block(brace + 1, depth + 1)
                out.append(f"{ind}{prelude}{{\n{inner}{ind}}}\n\n")
                continue
            end = css.index("}", brace)
            decls = _compat_decls(css[brace + 1:end]).replace("\n\t", "\n\t" + ind)
            decls = ("\t" + ind + decls[1:]) if decls else ""
            selectors = ",\n".join(ind + sel(x.strip()) for x in prelude.split(","))
            out.append(f"{selectors}{{\n{decls}{ind}}}\n\n")
            i = end + 1
        return "".join(out), i

    body, _ = block(0, 0)
    header = '@charset "utf-8";\n@namespace epub "http://www.idpf.org/2007/ops";\n\n'
    return header + body.rstrip() + "\n", needed


# ------------------------------------------------------------------ XHTML

def _add_class(el, cls: str) -> None:
    cur = el.get("class", "").split()
    if cls not in cur:
        cur.append(cls)
    el.set("class", " ".join(cur))


def compat_xhtml(data: bytes, needed: set[str], png_names: dict[str, tuple[str, str]]) -> bytes:
    root = etree.fromstring(data)
    for el in root.iter():
        if not isinstance(el.tag, str):
            continue
        et = el.get(EPUB_TYPE)
        if et:
            for w in et.split():
                _add_class(el, class_for_word(w))
        parent = el.getparent()
        if parent is not None and etree.QName(el).localname not in ("html", "head", "body"):
            sibs = [c for c in parent if isinstance(c.tag, str)]
            i = sibs.index(el)
            same = [c for c in sibs if c.tag == el.tag]
            j = same.index(el)
            if "first-child" in needed and i == 0:
                _add_class(el, "first-child")
            if "last-child" in needed and i == len(sibs) - 1:
                _add_class(el, "last-child")
            if f"nth-child-{i + 1}" in needed:
                _add_class(el, f"nth-child-{i + 1}")
            if f"nth-last-child-{len(sibs) - i}" in needed:
                _add_class(el, f"nth-last-child-{len(sibs) - i}")
            if f"nth-of-type-{j + 1}" in needed:
                _add_class(el, f"nth-of-type-{j + 1}")
            if "first-of-type" in needed and j == 0:
                _add_class(el, "first-of-type")
            if "last-of-type" in needed and j == len(same) - 1:
                _add_class(el, "last-of-type")
        for n in needed:
            if n.startswith("has-") and el.find(f".//{{{XHTML_NS}}}{n[4:]}") is not None:
                _add_class(el, n)
        # imagens SVG → PNG com srcset 2x
        if etree.QName(el).localname == "img":
            src = el.get("src", "")
            for svg, (png1, png2) in png_names.items():
                if src.endswith(svg):
                    base = src[: -len(svg)]
                    el.set("src", base + png1)
                    el.set("srcset", f"{base}{png2} 2x, {base}{png1} 1x")
    # o atributo class precisa vir antes? (ordem é irrelevante em XML) — serializa
    out = etree.tostring(root, encoding="unicode")
    out = out.replace("⁠", "﻿")
    return ('<?xml version="1.0" encoding="utf-8"?>\n' + out + "\n").encode()


def build_compat(tree: EpubTree) -> EpubTree:
    files: dict[str, bytes] = {}
    needed: set[str] = set()
    for path, data in tree.files.items():
        if path.endswith(".css"):
            css, n = compat_css(data.decode())
            files[path] = css.encode()
            needed |= n

    png_names: dict[str, tuple[str, str]] = {}
    for path, data in tree.files.items():
        if path == "images/cover.svg":
            files["images/cover.jpg"] = cover.svg_to_jpg(data.decode(), 1400)
        elif path.endswith(".svg"):
            name = path.rsplit("/", 1)[1][:-4]
            svg = data.decode()
            files[f"images/{name}.png"] = cover.svg_to_png(svg, 700 if name == "titlepage" else 220)
            files[f"images/{name}-2x.png"] = cover.svg_to_png(svg, 1400 if name == "titlepage" else 440)
            png_names[f"images/{name}.svg"] = (f"images/{name}.png", f"images/{name}-2x.png")

    for path, data in tree.files.items():
        if path.endswith(".xhtml"):
            files[path] = compat_xhtml(data, needed, png_names)
        elif not path.endswith((".css", ".svg")):
            files[path] = data
    return replace(tree, files=files)
