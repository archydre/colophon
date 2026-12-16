# Plano: benchmark automático + heurística que se auto-melhora

Objetivo: medir a precisão do pdf2book com números confiáveis, cobrindo o máximo de casos
(tipos de livro × layouts de PDF), e usar essa medida para ajustar a heurística sem regressões.

## Ideia central

Os livros do Standard Ebooks são o "gabarito". Para cada um:

1. pegamos o original do SE;
2. geramos vários PDFs dele com layouts diferentes (como se fossem edições impressas diferentes);
3. convertemos cada PDF com o pdf2book;
4. comparamos o resultado com o original, automaticamente.

Como sabemos exatamente o que foi colocado em cada PDF (texto, títulos, cabeçalhos, números de página),
qualquer diferença é um erro mensurável.

## 1. Corpus (bench/corpus.toml + bench/fetch.py)

Fonte: os repositórios públicos do SE no GitHub (`github.com/standardebooks/<slug>`, CC0), clonados
com `--depth 1` e com o commit fixado, para o resultado ser reproduzível. O site do SE mostra uma
página de doação nos downloads automáticos, então não o usamos.

~20 livros, escolhidos para cobrir os tipos de estrutura:

| Caso | Exemplos |
|---|---|
| Capítulos só com número romano | The Time Machine, The Great Gatsby |
| "Chapter N" + título | The Strange Case of Dr. Jekyll and Mr. Hyde |
| Partes/volumes com capítulos | Wuthering Heights, A Tale of Two Cities (grande; talvez parcial) |
| Coletânea de contos | The Casebook of Sherlock Holmes (já temos), Dubliners |
| Epistolar (cartas, diários) | Frankenstein, Dracula |
| Poesia e versos dentro da prosa | Alice’s Adventures in Wonderland, uma coletânea de poemas |
| Teatro | The Importance of Being Earnest |
| Não ficção com notas | Flatland, On Liberty |
| Muito front/back matter | livros com prefácio, dedicatória, epígrafe, introdução, apêndice, glossário |
| Ilustrações | Alice (ilustrado) |
| Itálico semântico (ênfase × títulos × estrangeirismos) | quase todos |

O gabarito de cada livro sai do código-fonte do SE (`src/epub`):
- metadados (título, autor, ano);
- árvore de seções (`toc.xhtml`), com tipo e nível;
- parágrafos;
- itálicos (`<em>` e `<i>`);
- notas, quebras de cena, citações e versos.

## 2. Gerador de PDFs (bench/render.py)

Cada PDF é uma combinação de "dimensões" independentes, e cada dimensão tem várias opções.
Para cobrir todos os casos sem explodir o número de PDFs, usamos amostragem por pares (pairwise):
toda dupla de opções aparece em pelo menos um PDF, com semente fixa.

| Dimensão | Opções |
|---|---|
| Página e margens | livro de bolso apertado; trade paperback; A4 com margens largas estilo TeX (caso Brave New World) |
| Fonte e tamanho | serifadas variadas, 9–15 pt, com e sem ligaduras (fi, fl) |
| Parágrafos | recuo na 1ª linha; blocos com espaço entre eles (estilo Word/Docs) |
| Alinhamento e hifenização | justificado com hífen ASCII; justificado com U+2010/soft hyphen; alinhado à esquerda sem hifenização |
| Cabeçalho corrente | nenhum; título do livro; título do capítulo; "nº + TÍTULO" alternando par/ímpar; URL/marca de quem digitalizou no rodapé (caso IDPH) |
| Número de página | rodapé centralizado; canto superior; ausente |
| Título de capítulo | "CHAPTER I" + título em outra linha; só número; só título; ornamento; centralizado × à esquerda; com ou sem quebra de página |
| Abertura do capítulo | normal; primeiras palavras em caixa alta (caso "A SQUAT"); capitular (letra grande separada) |
| Notas | de rodapé na página; no fim do capítulo; no fim do livro |
| Sumário | no início; no fim (caso Fahrenheit); ausente |
| Bookmarks do PDF | com; sem |
| Folha de rosto e créditos | completa; só título + "By autor" (caso BNW); com data de digitalização |
| Fragmentação do texto | linhas inteiras; uma palavra por pedaço de texto (caso Fahrenheit, gerado com PyMuPDF palavra a palavra) |
| Colunas | uma; duas |

Os PDFs ficam em cache (`bench/cache/`), indexados pelo hash do livro + combinação + versão do
gerador, para não serem regerados à toa.

## 3. Placar (bench/score.py)

Para cada PDF, o resultado do pdf2book é comparado ao gabarito:

| Métrica | O que mede |
|---|---|
| Metadados | título e autor corretos |
| Estrutura | precisão/recall/F1 dos títulos de seção (texto + nível); aninhamento parte → capítulo; tipo de seção (prefácio, epílogo…) |
| Texto | similaridade de palavras por seção (WER); diferenças de caractere a cada 10 mil, separando tipografia (aspas, travessões, reticências) de caracteres invisíveis |
| Parágrafos | F1 das quebras de parágrafo (paragráfos colados ou partidos) |
| Itálicos | F1 por palavra; acerto `<em>` × `<i>` (hoje é 0, tudo vira `<i>`) |
| Vazamento de lixo | tokens de cabeçalho, rodapé, número de página ou sumário que foram parar no texto (sabemos exatamente quais foram inseridos) |
| Notas | quantidade e se cada uma está ligada ao ponto certo |
| Outros blocos | quebras de cena, citações, versos |
| Nota geral | média ponderada, para comparar versões |

## 4. Execução e relatório (comando `pdf2book-bench`)

- Roda tudo em paralelo (12 núcleos), com `--formats advanced --no-ai` para ser rápido.
- Gera `bench/results/<data>.json` e um relatório:
  - tabela por livro × layout;
  - piores casos primeiro, com o trecho do diff e a página do PDF onde o erro nasceu.
- Compara com `bench/baseline.json` e acusa regressões. Um subconjunto rápido entra no `pytest`.
- Modo `--ai`: mede o ganho da revisão pelo Claude contra o custo.
  Só roda quando você pedir, porque custa dinheiro.

## 5. Auto-melhoria

1. **Parâmetros explícitos.** Os números mágicos da heurística viram um `params.py` só. Exemplos:
   - fator de espaço que separa cabeçalho do texto (1.4×);
   - largura máxima de linha centralizada (78%);
   - repetições mínimas para cabeçalho corrente (3);
   - limiares de pontuação de título;
   - fatores de recuo e de espaçamento.
2. **Ajuste automático.** Busca por coordenadas / aleatória nos parâmetros, usando metade dos livros
   (treino). Uma mudança só é aceita se melhorar a outra metade (validação), sem piorar nenhuma
   métrica em mais que ε. Isso evita "decorar" o corpus.
3. **Mineração de falhas.** O relatório agrupa os erros por tipo, por exemplo "cabeçalho vazou",
   "título não detectado" ou "parágrafo partido". Erros de tipo novo pedem uma regra nova no código
   (eu escrevo), e o benchmark garante que a regra não quebra o resto.
4. **Cada bug real vira caso de teste.** Todo problema que você encontrar num PDF real vira uma nova
   opção numa das dimensões do gerador. Assim o benchmark cresce com o uso e o erro não volta.

Limite honesto: o ajuste automático só calibra números. Tipos novos de layout ainda precisam de uma
regra nova, e o benchmark torna isso seguro e medido.

## 6. PDFs reais (golden files)

Fahrenheit 451, Brave New World e os seus outros PDFs não têm gabarito do SE (não estão em domínio
público). Para eles:
- guardamos as expectativas já conferidas à mão em `bench/golden/<livro>.json`:
  - título e autor;
  - lista de seções;
  - nº de palavras ± tolerância;
  - trechos que não podem aparecer (ex.: "IDPH");
- rodamos a checagem de integridade contra o PDF de origem: nenhuma palavra do corpo pode sumir.

## Ordem de implementação

1. `fetch.py` + `corpus.toml`, com os ~20 livros fixados.
2. Extração do gabarito.
3. `render.py`, começando com 4–5 dimensões e crescendo até a tabela completa.
4. `score.py`.
5. Comando `pdf2book-bench`, relatório e baseline. Primeira medição real.
6. Corrigir os piores casos que aparecerem.
7. `params.py` + ajuste automático com treino/validação.
8. Golden files dos PDFs reais.

Estimativa: ~20 livros × ~8 layouts ≈ 160 conversões por rodada; na faixa de 10–20 min com 12
núcleos, e o subconjunto rápido em menos de 1 min.
