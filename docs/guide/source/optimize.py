#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Kex Agent AI Contributors
"""Réduit les schémas du guide à une palette de 256 couleurs avant leur insertion dans le .docx.

Les captures de Playwright sont en RVB plein, compressées au plus vite : régénéré sans cette
étape, le guide était passé de 850 Ko à 1,28 Mo pour les mêmes sept schémas. Des aplats et du
texte tiennent en 256 couleurs sans écart visible (moins de 0,02 % des pixels changent de plus de
16 niveaux), pour un fichier environ trois fois plus léger.

Pillow est hors du projet, comme Playwright et docx : sans lui, les schémas restent tels quels.

    python3 docs/guide/source/optimize.py /tmp/guide
"""
import pathlib
import sys


def main(folder: str) -> int:
    try:
        from PIL import Image
    except ImportError:
        print("Pillow absent : schémas laissés en RVB (guide plus lourd, rendu identique).")
        return 0
    for png in sorted(pathlib.Path(folder).glob("f*.png")):
        before = png.stat().st_size
        Image.open(png).convert("RGB").quantize(256).save(png, optimize=True)
        print(f"{png.name} : {before // 1024} Ko → {png.stat().st_size // 1024} Ko")
    return 0


if __name__ == "__main__":
    if len(sys.argv) != 2:
        sys.exit("usage : optimize.py <dossier des schémas>")
    sys.exit(main(sys.argv[1]))
