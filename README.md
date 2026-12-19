# Colophon

Colophon turns a **PDF, EPUB, MOBI or AZW3** into a carefully made ebook in the style of
[Standard Ebooks](https://standardebooks.org), on your phone, offline. *([Português](README.pt-BR.md))*

A *colophon* is the note at the end of a book that tells how it was made: the typefaces, the paper,
the printer. Standard Ebooks puts one in every book, and so does Colophon.

![The Machine Stops (E. M. Forster, 1909, public domain) rebuilt with Colophon: generated cover, table of contents, chapter opening, and typeset page](docs/images/machine-stops-showcase.png)

![Before and after on the repository's sample fixture (novel.pdf): source PDF vs. Colophon typeset PDF](docs/images/before-after.png)

It works out what the book is made of. Running heads and page numbers are dropped, words hyphenated
across lines are joined, and chapters and parts are found from the PDF's bookmarks or its layout.
Footnotes become endnotes linked both ways, and scene breaks, block quotes, verse and illustrations
are kept. The text then gets typographic quotes, dashes and spacing, and the book is rebuilt as:

| File | What it is |
|---|---|
| `author_title.epub` | Compatible EPUB (most reading apps, older devices) |
| `author_title.azw3` | Kindle (KF8), written directly: no Calibre or KindleGen |
| `author_title.kepub.epub` | Kobo: each sentence in a `koboSpan` (reading statistics, highlights) |
| `author_title_advanced.epub` | Pure EPUB 3: SVG cover and title page, modern CSS |
| `author_title.pdf` | A newly typeset PDF: justified, hyphenated (Knuth–Plass), contents with page numbers, chapters opening on right-hand pages, running heads, linked endnotes, bookmarks |
| `book.json` | The structured book: edit it and rebuild without reprocessing the source |
| `report.txt` | Sections found, and things to review |

**Send to the e-reader over Wi-Fi.** The app (or `colophon serve`) can share the converted books on
the local network. Open the address it shows in the Kindle's *Experimental Browser* (or Kobo's
browser) and download the AZW3 or KEPUB directly, with no cable and no email.

DRM-protected books are not supported.

## The Android app

Pick a file, or share it to Colophon from another app. Choose the formats and convert. The books stay
in the app's library, where you can open, share or save them, or send them to an e-reader over Wi-Fi.

Colophon needs no account, collects no data and works offline. The `INTERNET` permission is only
for the local-network server, which runs only while it is switched on.

## Command line

The same engine runs on the desktop (Java 17+):

```bash
./gradlew :cli:installDist
cli/build/install/colophon/bin/colophon book.pdf       # everything in ./out/<author>_<title>/
colophon book.epub --title "Dracula" --author "Bram Stoker" --year 1897 --public-domain
colophon book.pdf --formats azw3,pdf                     # only some formats
colophon out/<slug>/book.json                         # rebuild after editing the JSON
colophon serve out                                    # share ./out on the local network
```

Run `colophon --help` for every option.

## How it is built

```
core/   the conversion engine, plain Kotlin/JVM: no Android, no native code
  layout/     PDF glyphs → lines → paragraphs (running heads, hyphenation, footnotes)
  structure/  headings, parts, chapters, front and back matter
  input/      EPUB, MOBI (PalmDOC, HUFF/CDIC) and KF8/AZW3 readers
  epub/       EPUB 3, compatible EPUB, KEPUB
  kindle/     AZW3 writer (KF8 skeleton/fragments, INDX, TBS)
  pdf/        typesetter and PDF writer (TrueType subsetting, Liang hyphenation)
  cover/      generated cover and title page
  server/     tiny HTTP server for e-readers' browsers
cli/    desktop command line (PDF reading with Apache PDFBox)
app/    Android app (Jetpack Compose; PDF reading with PdfBox-Android)
legacy/python/  the original Python implementation, kept as a reference
```

The only libraries are [jsoup](https://jsoup.org), kotlinx.serialization and PDFBox (Apache 2.0).
Everything else is in the repository: the EPUB/AZW3/PDF writers, the TrueType parser and
rasterizer for covers, and the hyphenation.

### Building

```bash
./gradlew test                         # engine and CLI tests (JDK 17)
./gradlew :app:assembleDebug           # Android app (needs the Android SDK, platform 36)
scripts/android-check/run.sh a.epub b.mobi   # run the engine on a connected phone's runtime
```

The `app` module is included only when an Android SDK is found (`ANDROID_HOME` or `local.properties`).

Android's regular expressions (ICU) are stricter than Java's: an unescaped `]` or `}` that works in
the JVM tests throws on a phone. `scripts/android-check/run.sh` catches this kind of difference
without going through the app.

## License

Colophon is free software: [GPL-3.0-or-later](LICENSE).

Bundled fonts are under the [SIL Open Font License 1.1](core/src/main/resources/colophon/fonts): Gentium Book Plus
(SIL International), League Spartan (The League of Moveable Type) and Sorts Mill Goudy (Barry Schwartz).
The hyphenation patterns come from [hyph-utf8](https://hyphenation.org), under their own permissive
licenses (see `core/src/main/resources/colophon/hyphen/LICENSE.txt`). The trailing-byte-sequence
algorithm in `kindle/Tbs.kt` is ported from [Calibre](https://calibre-ebook.com) (GPL-3.0).

Colophon is not affiliated with Amazon, Kobo or Standard Ebooks. Kindle is a trademark of Amazon.com, Inc.
