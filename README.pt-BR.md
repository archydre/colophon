# Colophon

O Colophon transforma um **PDF, EPUB, MOBI ou AZW3** num ebook bem-feito, no estilo do
[Standard Ebooks](https://standardebooks.org), no celular e offline. *([English](README.md))*

*Colophon* (colofão) é a nota no fim do livro que conta como ele foi feito: as fontes, o papel, a
gráfica. O Standard Ebooks põe uma em todo livro, e o Colophon também.

![The Machine Stops (E. M. Forster, 1909, domínio público) reconstruído com o Colophon: capa gerada, sumário, abertura de capítulo e página tipografada](docs/images/machine-stops-showcase.png)

![Antes e depois na fixture de exemplo do repositório (novel.pdf): PDF de origem vs. PDF tipografado pelo Colophon](docs/images/before-after.png)

Ele descobre do que o livro é feito. Remove cabeçalhos e números de página, junta palavras
hifenizadas entre linhas e encontra capítulos e partes pelos marcadores do PDF ou pelo layout. As
notas de rodapé viram notas finais ligadas nos dois sentidos, e quebras de cena, citações, versos e
ilustrações são preservados. O texto ganha aspas, travessões e espaços tipográficos, e o livro sai em:

| Arquivo | O que é |
|---|---|
| `autor_titulo.epub` | EPUB compatível (a maioria dos apps de leitura, aparelhos antigos) |
| `autor_titulo.azw3` | Kindle (KF8), escrito direto: sem Calibre nem KindleGen |
| `autor_titulo.kepub.epub` | Kobo: cada frase num `koboSpan` (estatísticas de leitura, marcações) |
| `autor_titulo_advanced.epub` | EPUB 3 puro: capa e folha de rosto em SVG, CSS moderno |
| `autor_titulo.pdf` | PDF tipografado: justificado, hifenizado (Knuth–Plass), sumário com páginas, capítulos em página ímpar, cabeçalhos correntes, notas com links, marcadores |
| `book.json` | O livro estruturado: edite e reconstrua sem reprocessar a fonte |
| `report.txt` | Seções encontradas e pontos para revisar |

**Envie para o e-reader pelo Wi-Fi.** O app (ou `colophon serve`) compartilha os livros na rede local.
Abra o endereço mostrado no *Navegador experimental* do Kindle (ou no navegador do Kobo) e baixe o
AZW3 ou o KEPUB direto no aparelho, sem cabo e sem e-mail.

Livros com DRM não são suportados.

## Linha de comando

```bash
./gradlew :cli:installDist
cli/build/install/colophon/bin/colophon livro.pdf      # tudo em ./out/<autor>_<titulo>/
colophon livro.epub --title "Dom Casmurro" --author "Machado de Assis" --year 1899 --public-domain
colophon livro.pdf --formats azw3,pdf
colophon out/<slug>/book.json                         # reconstrói depois de editar o JSON
colophon serve out                                    # compartilha ./out na rede local
```

Veja o [README em inglês](README.md) para a arquitetura, a compilação e as licenças
(GPL-3.0-or-later; fontes sob a SIL Open Font License).
