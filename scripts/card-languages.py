#!/usr/bin/env python3
"""Refait les deux fichiers des cartes dans les autres langues, d'après TCGdex :

- `crates/pricedex-domain/data/foreign-names.tsv` : le nom allemand, italien, espagnol et portugais des
  cartes, d'après leur nom anglais. La recherche, l'import et le scanner s'en servent ;
- `crates/pricedex-domain/data/card-images.tsv` : les cartes dont TCGdex a l'image dans chaque langue.

    scripts/card-languages.py android/app/src/main/assets/pricedex-catalog.db [dossier-de-cache]

La fiche, elle, reste celle du catalogue : même extension, même numéro, même fiche Cardmarket. Une requête
par extension et par langue (environ 1 100). À relancer quand plusieurs extensions sont sorties.
"""
import collections
import concurrent.futures
import json
import re
import sqlite3
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

API = "https://api.tcgdex.net/v2"
IMAGES = "https://assets.tcgdex.net"
NAMED = ("de", "it", "es", "pt")
LANGUAGES = ("fr", "en", *NAMED)
DATA = Path(__file__).resolve().parent.parent / "crates/pricedex-domain/data"


def fetch(path: str, cache: Path | None):
    kept = cache / (path.replace("/", "_") + ".json") if cache else None
    if kept and kept.exists():
        return json.loads(kept.read_text(encoding="utf-8"))
    request = urllib.request.Request(f"{API}/{path}", headers={"User-Agent": "card-languages/1"})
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


def exists(url: str) -> bool:
    """TCGdex annonce des images qu'il n'a pas : celle de Mew R/128 (30 ans), par exemple."""
    request = urllib.request.Request(url, method="HEAD", headers={"User-Agent": "card-languages/1"})
    for attempt in range(4):
        try:
            with urllib.request.urlopen(request, timeout=30):
                return True
        except urllib.error.HTTPError as e:
            if e.code in (403, 404):
                return False
        except OSError:
            pass
        time.sleep(2 * (attempt + 1))
    raise SystemExit(f"TCGdex ne répond pas : {url}")


def rule(numbers: list[str], pictured: set[str], elsewhere: bool) -> str | None:
    """« * » : toutes les cartes du catalogue ont leur image ; « -5,8 » : toutes sauf celles-là ; « +5,8 » :
    elles seules. Les deux premières ne valent dans l'app que pour les cartes dont l'image du catalogue vient
    de TCGdex : une extension qui en a d'autres (`elsewhere`) a toujours la liste complète."""
    if not pictured:
        return None
    missing = [n for n in numbers if n not in pictured]
    if not missing and not elsewhere:
        return "*"
    if len(missing) <= len(pictured) and not elsewhere:
        return "-" + ",".join(missing)
    return "+" + ",".join(n for n in numbers if n in pictured)


def main() -> None:
    if len(sys.argv) not in (2, 3):
        raise SystemExit(__doc__)
    cache = Path(sys.argv[2]) if len(sys.argv) == 3 else None
    if cache:
        cache.mkdir(parents=True, exist_ok=True)
    catalog = sqlite3.connect(f"file:{sys.argv[1]}?mode=ro", uri=True).execute(
        "SELECT id, name_en, image_url FROM cards WHERE game = 'pokemon' AND id NOT LIKE 'pkmn-jp-%'").fetchall()
    english = {card_id: name_en for card_id, name_en, _ in catalog}
    # Cartes dont l'image du catalogue vient d'ailleurs : TCGdex n'a pas toujours celles qu'il leur annonce.
    unsure = {card_id for card_id, _, image in catalog if not (image or "").startswith(IMAGES)}
    numbers = collections.defaultdict(list)
    for card_id in sorted(english):
        set_id, _, number = card_id.removeprefix("pkmn-").rpartition("-")
        numbers[set_id].append(number)
    # Nom anglais → langue → noms rencontrés : le plus fréquent l'emporte, les coquilles s'éliminent.
    seen = collections.defaultdict(lambda: collections.defaultdict(collections.Counter))
    images = []
    for lang in LANGUAGES:
        for brief in fetch(f"{lang}/sets", cache):
            found = fetch(f"{lang}/sets/{brief['id']}", cache) or {}
            series, pictured = found.get("serie", {}).get("id"), set()
            for card in found.get("cards", []):
                name_en = english.get(f"pkmn-{card['id']}")
                if not name_en:
                    continue
                if card.get("name") and lang in NAMED:
                    seen[name_en][lang][clean(card["name"])] += 1
                usual = f"{IMAGES}/{lang}/{series}/{brief['id']}/{card['localId']}"
                if card.get("image") == usual and card["id"] == f"{brief['id']}-{card['localId']}":
                    pictured.add(card["localId"])
            doubtful = [n for n in sorted(pictured) if f"pkmn-{brief['id']}-{n}" in unsure]
            urls = [f"{IMAGES}/{lang}/{series}/{brief['id']}/{n}/high.webp" for n in doubtful]
            with concurrent.futures.ThreadPoolExecutor(4) as pool:
                pictured -= {n for n, found_one in zip(doubtful, pool.map(exists, urls)) if not found_one}
            if found_rule := rule(numbers[brief["id"]], pictured, bool(doubtful)):
                images.append((brief["id"], series, lang, found_rule, len(pictured)))
    names = []
    for name_en in sorted(seen):
        row = []
        for lang in NAMED:
            known = seen[name_en][lang]
            best = min(known, key=lambda n: (-known[n], n)) if known else ""
            row.append("" if best == name_en else best)
        if any(row):
            names.append("\t".join([name_en, *row]))
    pictures = {lang: sum(i[4] for i in images if i[2] == lang) for lang in LANGUAGES}
    if len(names) < 3000 or min(pictures.values()) < 10_000:
        raise SystemExit(f"{len(names)} noms, images : {pictures}. La source a changé, rien n'est écrit")
    DATA.mkdir(parents=True, exist_ok=True)
    (DATA / "foreign-names.tsv").write_text("\n".join(names) + "\n", encoding="utf-8")
    (DATA / "card-images.tsv").write_text(
        "\n".join("\t".join(i[:4]) for i in sorted(images)) + "\n", encoding="utf-8")
    print(f"{len(names)} noms anglais traduits ; images : {pictures}")


if __name__ == "__main__":
    main()
