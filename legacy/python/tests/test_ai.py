"""O caminho com Claude, com o cliente da API simulado (nenhuma chamada real, nenhum custo)."""

from types import SimpleNamespace

import pytest

anthropic = pytest.importorskip("anthropic")  # extra opcional `ai`

from pdf2book import ai
from pdf2book.clean import Cleaned, Para


def _para(text, size=10.0, page=0, centered=False):
    return Para(html=text, text=text, size=size, bold=False, italic=False, page=page, x0=50, x1=300, left=50,
                right=300, centered=centered, page_top=True)


def test_refine_maps_model_output(monkeypatch):
    paras = [_para("THE BOOK", 24, 0, True), _para("CHAPTER ONE", 15, 1, True), _para("THE START", 13, 1, True),
             _para("Body text " * 30, 10, 1), _para("CONTENTS", 15, 2, True)]
    cl = Cleaned(paras=paras, body_size=10.0, notes={}, removed=[], stats={})
    parsed = ai.AIBook(title="The Book", subtitle="", author="A. Writer", year="1901", fiction=True, headings=[
        ai.AIHeading(index=1, level=2, kind="chapter", label="Chapter", number="One", title="The Start",
                     consumes_next=True),
        ai.AIHeading(index=4, level=2, kind="drop", label="", number="", title="Contents", consumes_next=False),
        ai.AIHeading(index=99, level=2, kind="chapter", label="", number="", title="bogus", consumes_next=False),
    ])
    sent = {}

    class FakeMessages:
        def parse(self, **kw):
            sent.update(kw)
            return SimpleNamespace(stop_reason="end_turn", parsed_output=parsed)

    monkeypatch.setattr(anthropic, "Anthropic", lambda: SimpleNamespace(beta=SimpleNamespace(messages=FakeMessages())))
    meta, report = {}, []
    heads = ai.refine(cl, meta, report)
    assert sent["model"] == ai.MODEL and sent["output_format"] is ai.AIBook
    candidates = sent["messages"][0]["content"].split("Candidates")[1]
    assert "[3]" not in candidates  # o parágrafo de corpo não é candidato; só 80 caracteres dele vão como contexto
    assert [(h.idx, h.kind, h.number, h.title, h.consumed) for h in heads] == [
        (1, "chapter", "I", "The Start", 2), (4, "drop", "", "Contents", 1)]  # índice inválido é ignorado
    assert meta == {"title": "The Book", "author": "A. Writer", "year": "1901", "fiction": True}


def test_refine_falls_back_on_refusal(monkeypatch):
    cl = Cleaned(paras=[_para("CHAPTER I", 15, 0, True)], body_size=10.0, notes={}, removed=[], stats={})

    class FakeMessages:
        def parse(self, **kw):
            return SimpleNamespace(stop_reason="refusal", parsed_output=None)

    monkeypatch.setattr(anthropic, "Anthropic", lambda: SimpleNamespace(beta=SimpleNamespace(messages=FakeMessages())))
    report = []
    assert ai.refine(cl, {}, report) is None and "heurística" in report[0]
