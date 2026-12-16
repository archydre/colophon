"""Servidor na rede local para baixar os livros direto no navegador do Kindle/Kobo/celular.

    pdf2book-serve [pasta_out] [--port 8451]

A página é HTML simples, sem JavaScript, para funcionar no navegador experimental do Kindle.
Só os arquivos de livro dentro da pasta são servidos.
"""

from __future__ import annotations

import argparse
import html
import socket
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import quote, unquote

TYPES = {  # (rótulo, mime) — os mimes que o Kindle reconhece como livro
    ".azw3": ("Kindle (AZW3)", "application/x-mobi8-ebook"),
    ".kepub.epub": ("Kobo (KEPUB)", "application/kepub+zip"),
    "_advanced.epub": ("EPUB avançado", "application/epub+zip"),
    ".epub": ("EPUB", "application/epub+zip"),
    ".pdf": ("PDF", "application/pdf"),
}


def _kind(name: str) -> tuple[str, str] | None:
    for suf, v in TYPES.items():
        if name.endswith(suf):
            return v
    return None


def _books(root: Path) -> list[tuple[str, list[Path]]]:
    out = []
    for d in sorted(p for p in root.iterdir() if p.is_dir()):
        files = sorted((f for f in d.iterdir() if f.is_file() and _kind(f.name)),
                       key=lambda f: list(TYPES).index(next(s for s in TYPES if f.name.endswith(s))))
        if files:
            out.append((d.name, files))
    return out


def make_handler(root: Path):
    root = root.resolve()

    class Handler(BaseHTTPRequestHandler):
        def do_GET(self):
            path = unquote(self.path.split("?", 1)[0])
            if path in ("/", "/index.html"):
                return self._index()
            f = (root / path.lstrip("/")).resolve()
            if root not in f.parents or not f.is_file() or not _kind(f.name):
                return self.send_error(404)
            _, mime = _kind(f.name)
            data = f.read_bytes()
            self.send_response(200)
            self.send_header("Content-Type", mime)
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Content-Disposition", f'attachment; filename="{f.name}"')
            self.end_headers()
            self.wfile.write(data)

        def _index(self):
            rows = []
            for name, files in _books(root):
                title = name.split("_", 1)[-1].replace("-", " ").title()
                author = name.split("_", 1)[0].replace("-", " ").title() if "_" in name else ""
                links = "".join(
                    f'<li><a href="/{quote(name)}/{quote(f.name)}">{_kind(f.name)[0]}</a> '
                    f'<small>({f.stat().st_size // 1024} KB)</small></li>' for f in files)
                rows.append(f"<h2>{html.escape(title)}</h2><p>{html.escape(author)}</p><ul>{links}</ul><hr>")
            body = "".join(rows) or "<p>Nenhum livro ainda. Rode <code>pdf2book livro.pdf</code>.</p>"
            page = ("<!DOCTYPE html><html><head><meta charset='utf-8'><title>pdf2book</title>"
                    "<meta name='viewport' content='width=device-width'>"
                    "<style>body{font-family:serif;font-size:1.3em;margin:1em}li{margin:.6em 0}</style>"
                    f"</head><body><h1>Livros</h1>{body}</body></html>").encode()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(page)))
            self.end_headers()
            self.wfile.write(page)

        def log_message(self, fmt, *args):
            print(f"  {self.client_address[0]}  {fmt % args}")

    return Handler


def lan_ip() -> str:
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.0.2.1", 9))  # não envia nada; só escolhe a interface da rede local
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


def main(argv=None) -> int:
    ap = argparse.ArgumentParser(prog="pdf2book-serve", description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("dir", nargs="?", type=Path, default=Path("out"), help="pasta de saída (padrão: out)")
    ap.add_argument("--port", type=int, default=8451)
    args = ap.parse_args(argv)
    srv = ThreadingHTTPServer(("0.0.0.0", args.port), make_handler(args.dir))
    print(f"Abra no Kindle (Navegador experimental):  http://{lan_ip()}:{args.port}/")
    print("Ctrl+C para parar.", flush=True)
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
