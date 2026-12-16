# pdf2book (Python): the reference implementation

Kindook started as `pdf2book`, a Python command-line tool (PyMuPDF + WeasyPrint + Calibre). Its
heuristics were ported to Kotlin in `core/`, and the port was checked against this code: on the
books used during development, both produce the same sections and paragraphs.

It is kept here as a reference for that comparison. It is not built or shipped with the app.

```bash
cd legacy/python
uv sync
uv run pdf2book book.pdf
```
