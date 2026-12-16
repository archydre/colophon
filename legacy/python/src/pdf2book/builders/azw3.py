"""AZW3 (Kindle) via Calibre, a partir do EPUB compatível — o mesmo caminho que o SE usa."""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
from pathlib import Path


def build_azw3(epub: Path, out: Path) -> Path | None:
    exe = shutil.which("ebook-convert")
    if not exe:
        return None
    cmd = [exe, str(epub), str(out), "--pretty-print", "--no-inline-toc"]
    # O ebook-convert usa `#!/usr/bin/env python3`: rodando de dentro de um venv (uv), ele pegaria o
    # Python do venv, não o do sistema com que o Calibre foi empacotado. Tira o venv do ambiente.
    env = dict(os.environ)
    venv = env.pop("VIRTUAL_ENV", None) or sys.prefix
    env.pop("PYTHONHOME", None)
    env.pop("PYTHONPATH", None)
    env["PATH"] = os.pathsep.join(p for p in env.get("PATH", "").split(os.pathsep)
                                  if p and not p.startswith(venv))
    r = subprocess.run(cmd, capture_output=True, text=True, env=env)
    if r.returncode != 0:
        raise RuntimeError(f"ebook-convert falhou:\n{r.stderr[-2000:]}")
    return out
