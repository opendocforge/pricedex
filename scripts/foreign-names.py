#!/usr/bin/env python3
"""Refait `crates/pricedex-domain/data/foreign-names.tsv` : le nom allemand, italien et espagnol des
cartes, d'après leur nom anglais. La recherche, l'import et le scanner s'en servent ; la carte, elle,
reste celle du catalogue (même extension, même numéro, même fiche Cardmarket).

    scripts/foreign-names.py android/app/src/main/assets/pricedex-catalog.db [dossier-de-cache]

Source : l'API de TCGdex, une requête par extension et par langue (environ 520). À relancer quand
plusieurs extensions sont sorties. Une case vide : même nom qu'en anglais, ou nom inconnu.
"""
import collections
import json
import re
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

API = "https://api.tcgdex.net/v2"
LANGUAGES = ("de", "it", "es")
OUT = Path(__file__).resolve().parent.parent / "crates/pricedex-domain/data/foreign-names.tsv"


def fetch(path: str, cache: Path | None):
    kept = cache / (path.replace("/", "_") + ".json") if cache else None
    if kept and kept.exists():
        return json.loads(kept.read_text(encoding="utf-8"))
    request = urllib.request.Request(f"{API}/{path}", headers={"User-Agent": "foreign-names/1"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=30) as answer:
                text = answer.read().decode("utf-8")
            break
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
        except OSError:
            pass
        time.sleep(2 * (attempt + 1))
    else:
        raise SystemExit(f"TCGdex ne répond pas : {path}")
    if kept:
        kept.write_text(text, encoding="utf-8")
    time.sleep(0.1)
    return json.loads(text)


def clean(name: str) -> str:
    """Sans précision entre parenthèses (« Dragoran (Dragonit) ») ni espace double."""
    return re.sub(r"\s+", " ", re.sub(r"\s*\([^)]*\)$", "", name.replace("\t", " "))).strip()


def main() -> None:
    if len(sys.argv) not in (2, 3):
        raise SystemExit(__doc__)
    cache = Path(sys.argv[2]) if len(sys.argv) == 3 else None
    if cache:
        cache.mkdir(parents=True, exist_ok=True)
    english = dict(sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True).execute(
        "SELECT id, name_en FROM cards WHERE game = 'pokemon' AND id NOT LIKE 'pkmn-jp-%'"))
    # Nom anglais → langue → noms rencontrés : le plus fréquent l'emporte, les coquilles s'éliminent.
    seen = collections.defaultdict(lambda: collections.defaultdict(collections.Counter))
    for lang in LANGUAGES:
        for brief in fetch(f"{lang}/sets", cache):
            for card in (fetch(f"{lang}/sets/{brief['id']}", cache) or {}).get("cards", []):
                name_en = english.get(f"pkmn-{card['id']}")
                if name_en and card.get("name"):
                    seen[name_en][lang][clean(card["name"])] += 1
    lines = []
    for name_en in sorted(seen):
        row = []
        for lang in LANGUAGES:
            names = seen[name_en][lang]
            best = min(names, key=lambda n: (-names[n], n)) if names else ""
            row.append("" if best == name_en else best)
        if any(row):
            lines.append("\t".join([name_en, *row]))
    if len(lines) < 3000:
        raise SystemExit(f"seulement {len(lines)} noms : la source a changé, rien n'est écrit")
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"{len(lines)} noms anglais traduits, {OUT.stat().st_size // 1024} Ko")


if __name__ == "__main__":
    main()
