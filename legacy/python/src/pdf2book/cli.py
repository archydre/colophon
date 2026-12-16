"""pdf2book: transforma um PDF em ebook no padrão Standard Ebooks (EPUB, EPUB avançado, KEPUB, AZW3)
e num PDF tipografado.

Uso:
    pdf2book livro.pdf                      # gera tudo em ./out/<autor>_<titulo>/
    pdf2book livro.pdf --title "X" --author "Y" --public-domain
    pdf2book out/<slug>/book.json           # reconstrói depois de editar o JSON à mão
"""

from __future__ import annotations

import argparse
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

from .model import Book

ALL_FORMATS = ("epub", "advanced", "kepub", "azw3", "pdf")
JUNK_TITLES = re.compile(r"^(untitled|microsoft word|document\d*|.*\.(docx?|indd|pdf|tex))", re.I)


def _log(msg: str) -> None:
    print(f"\033[2m›\033[0m {msg}", file=sys.stderr)


def parse_args(argv=None) -> argparse.Namespace:
    ap = argparse.ArgumentParser(prog="pdf2book", description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("input", type=Path, help="arquivo .pdf (ou book.json para reconstruir)")
    ap.add_argument("-o", "--output", type=Path, default=Path("out"), help="pasta de saída (padrão: ./out)")
    ap.add_argument("--title")
    ap.add_argument("--subtitle")
    ap.add_argument("--author")
    ap.add_argument("--lang", default=None, help="código de idioma (padrão: en-US)")
    ap.add_argument("--year", help="ano da publicação original")
    ap.add_argument("--publisher", help="nome do selo editorial no imprint/colophon")
    ap.add_argument("--description")
    ap.add_argument("--subject", action="append", default=[], help="assunto (pode repetir)")
    ap.add_argument("--rights", help="texto de direitos autorais")
    ap.add_argument("--public-domain", action="store_true", help="obra em domínio público (gera Uncopyright CC0)")
    g = ap.add_mutually_exclusive_group()
    g.add_argument("--fiction", dest="fiction", action="store_true", default=None)
    g.add_argument("--non-fiction", dest="fiction", action="store_false")
    ap.add_argument("--cover", type=Path, help="imagem de fundo da capa (jpg/png)")
    ap.add_argument("--cover-from-pdf", action="store_true", help="usa a 1ª página do PDF como fundo da capa")
    ap.add_argument("--no-ai", action="store_true", help="não usar o Claude mesmo com credenciais")
    ap.add_argument("--formats", default=",".join(ALL_FORMATS),
                    help=f"formatos separados por vírgula (padrão: {','.join(ALL_FORMATS)})")
    return ap.parse_args(argv)


def _clean_meta(meta: dict) -> dict:
    out = {}
    t = (meta.get("title") or "").strip()
    if t and not JUNK_TITLES.match(t):
        out["title"] = t
    a = (meta.get("author") or "").strip()
    if a and a.lower() not in ("unknown", "author", "admin", "user"):
        out["author"] = a
    if meta.get("subject"):
        out["description"] = meta["subject"].strip()
    return out


def from_pdf(path: Path, args: argparse.Namespace) -> Book:
    from .clean import clean
    from .extract import extract
    from .structure import assemble, detect_headings

    report: list[str] = []
    t0 = time.time()
    _log(f"Extraindo {path.name}…")
    ex = extract(str(path))
    report += ex.warnings
    _log(f"{ex.page_count} páginas, {len(ex.lines)} linhas, {len(ex.images)} imagens ({time.time() - t0:.1f}s)")

    cl = clean(ex.lines)
    _log(f"Corpo em {cl.body_size}pt; {len(cl.paras)} parágrafos; "
         f"{cl.stats['removed_running_heads']} cabeçalhos/rodapés removidos; {cl.stats['footnotes']} notas")

    meta = _clean_meta(ex.metadata)
    for k in ("title", "author"):
        if getattr(args, k):
            meta[k] = getattr(args, k)

    heads = None
    try:
        from . import ai  # extra opcional: `uv sync --extra ai`
    except ImportError:
        ai = None
    if not args.no_ai and ai is not None and ai.available():
        _log(f"Pedindo ao Claude ({ai.MODEL}) para revisar a estrutura…")
        try:
            heads = ai.refine(cl, meta, report)
        except Exception as e:  # nunca deixa a IA derrubar a conversão
            report.append(f"Claude: falhou ({type(e).__name__}: {e}); usando só a heurística.")
            heads = None
    if heads is None:
        heads = detect_headings(cl.paras, cl.body_size, ex.outline, report)

    book = assemble(cl.paras, heads, cl, meta, report)
    book.images = ex.images
    book.source = path.name
    book.subtitle = meta.get("subtitle", "")
    book.year = meta.get("year", "")
    book.description = meta.get("description", "")
    if "fiction" in meta:
        book.fiction = meta["fiction"]
    if args.cover_from_pdf and ex.first_page_png:
        book.cover_image = ex.first_page_png
    book.report = report + [f"Removidos como cabeçalho/rodapé (amostra): "
                           f"{sorted({r for r in cl.removed if not r.strip().isdigit()})[:12]}"]
    return book


def apply_overrides(book: Book, args: argparse.Namespace) -> None:
    for k in ("title", "subtitle", "author", "year", "publisher", "description", "rights"):
        v = getattr(args, k)
        if v:
            setattr(book, k, v)
    if args.lang:
        book.lang = args.lang
    if args.subject:
        book.subjects = args.subject
    if args.public_domain:
        book.public_domain = True
    if args.fiction is not None:
        book.fiction = args.fiction
    if args.cover:
        book.cover_image = args.cover.read_bytes()


def build_all(book: Book, outdir: Path, formats: set[str]) -> list[Path]:
    from .builders.azw3 import build_azw3
    from .builders.compat import build_compat
    from .builders.epub import build_advanced, slugify, write_epub
    from .builders.kepub import build_kepub

    slug = f"{slugify(book.author)}_{slugify(book.title)}"
    outdir.mkdir(parents=True, exist_ok=True)
    made: list[Path] = []

    _log("Montando o EPUB avançado…")
    adv = build_advanced(book)
    if "advanced" in formats:
        made.append(write_epub(book, adv, outdir / f"{slug}_advanced.epub", compat=False, ncx=False))

    compat = build_compat(adv)
    compat_path = outdir / f"{slug}.epub"
    if formats & {"epub", "azw3"}:
        _log("Montando o EPUB compatível…")
        made.append(write_epub(book, compat, compat_path, compat=True, ncx=True))
    if "kepub" in formats:
        _log("Montando o KEPUB…")
        made.append(write_epub(book, build_kepub(compat), outdir / f"{slug}.kepub.epub", compat=True, ncx=False))
    if "azw3" in formats:
        _log("Convertendo para AZW3 (Calibre)…")
        try:
            r = build_azw3(compat_path, outdir / f"{slug}.azw3")
            if r:
                made.append(r)
            else:
                book.report.append("AZW3 pulado: Calibre não instalado (sudo pacman -S calibre).")
        except RuntimeError as e:
            book.report.append(str(e))
    if "pdf" in formats:
        _log("Tipografando o PDF (WeasyPrint)…")
        from .builders.pdf import build_pdf

        made.append(build_pdf(book, compat, outdir / f"{slug}.pdf"))
    if "epub" not in formats and compat_path.exists() and compat_path not in made:
        compat_path.unlink()

    # validação opcional
    if shutil.which("epubcheck"):
        for p in made:
            if p.suffix == ".epub" and not p.name.endswith(".kepub.epub"):
                r = subprocess.run(["epubcheck", "--quiet", str(p)], capture_output=True, text=True)
                book.report.append(f"epubcheck {p.name}: {'OK' if r.returncode == 0 else r.stdout.strip()[-1500:]}")
    return made


def write_report(book: Book, outdir: Path) -> Path:
    lines = [f"{book.title} — {book.author}", f"Fonte: {book.source}", f"Palavras: {book.word_count():,}", "",
             "SEÇÕES DETECTADAS"]
    for s in book.sections:
        words = sum(len(re.sub(r"<[^>]+>", " ", b.html).split()) for b in s.blocks)
        lines.append(f"  [{s.kind}] {re.sub(r'<[^>]+>', '', s.toc_label())}  (pág. {s.page}, {words} palavras)")
        for c in s.children:
            w = sum(len(re.sub(r"<[^>]+>", " ", b.html).split()) for b in c.blocks)
            lines.append(f"      [{c.kind}] {re.sub(r'<[^>]+>', '', c.toc_label())}  (pág. {c.page}, {w} palavras)")
    lines += ["", f"Notas: {len(book.notes)}", f"Imagens: {len(book.images)}", "", "AVISOS E PONTOS PARA REVISAR"]
    lines += [f"  - {r}" for r in book.report] or ["  (nenhum)"]
    long = [(s, b) for s in book.all_sections() for b in s.blocks if len(b.html) > 4000]
    for s, b in long[:10]:
        lines.append(f"  - Parágrafo muito longo na pág. {b.page} ({len(b.html)} caracteres): possível junção indevida.")
    lines += ["", "Para corrigir: edite book.json (títulos, tipos de seção, blocos) e rode `pdf2book book.json`."]
    p = outdir / "report.txt"
    p.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return p


def main(argv=None) -> int:
    args = parse_args(argv)
    src: Path = args.input
    if not src.exists():
        print(f"Arquivo não encontrado: {src}", file=sys.stderr)
        return 1
    formats = {f.strip() for f in args.formats.split(",") if f.strip()}
    bad = formats - set(ALL_FORMATS)
    if bad:
        print(f"Formatos desconhecidos: {', '.join(sorted(bad))}", file=sys.stderr)
        return 1

    if src.suffix.lower() == ".json":
        book = Book.load(src)
        outdir = src.parent
    else:
        book = from_pdf(src, args)
        outdir = None
    apply_overrides(book, args)
    if outdir is None:
        from .builders.epub import slugify

        outdir = args.output / f"{slugify(book.author)}_{slugify(book.title)}"
    outdir.mkdir(parents=True, exist_ok=True)
    (outdir / "book.json").write_text(book.to_json(), encoding="utf-8")

    made = build_all(book, outdir, formats)
    rep = write_report(book, outdir)
    print(f"\n{book.title} — {book.author}: {len(list(book.all_sections()))} seções, {book.word_count():,} palavras")
    for p in made:
        print(f"  {p}  ({p.stat().st_size / 1024:.0f} KB)")
    print(f"  {rep}")
    print(f"  {outdir / 'book.json'}  (edite e rode `pdf2book {outdir / 'book.json'}` para reconstruir)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
