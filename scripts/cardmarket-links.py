#!/usr/bin/env python3
"""Relève l'adresse Cardmarket de chaque carte : crates/pricedex-importer/data/cardmarket_links.tsv.

Usage : scripts/cardmarket-links.py android/app/src/main/assets/pricedex-catalog.db CACHE

pokemontcg.io relie chaque carte à sa fiche Cardmarket par une redirection. Son service ferme le
1er mars 2027 : l'app garde donc l'adresse d'arrivée au lieu de passer par lui. Le dossier CACHE
permet de reprendre un relevé interrompu (environ une heure en entier, quatre demandes à la fois).

Une adresse est gardée si elle finit par le numéro de la carte (« Pikachu-VMAX-VIV44 » pour la 044/185),
ou si elle n'est que son nom et que ce nom est unique dans l'extension (« Celebrations/Ho-Oh »). Les
autres visent peut-être une autre version : l'app ouvre alors une recherche. Aucune page de Cardmarket
n'est lue.
"""

import http.client
import json
import pathlib
import re
import sqlite3
import sys
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from concurrent.futures import ThreadPoolExecutor

DATA = "https://raw.githubusercontent.com/PokemonTCG/pokemon-tcg-data/master"
RELAY = "https://prices.pokemontcg.io/cardmarket/"
TARGET = re.compile(r"https://(?:www\.)?cardmarket\.com/en/Pokemon/Products/Singles/([\w.-]+/[\w.-]+)")
OUT = pathlib.Path(__file__).parent.parent / "crates/pricedex-importer/data/cardmarket_links.tsv"
AGENT = {"User-Agent": "cardmarket-links/1 (free companion app)"}
# Extensions dont ni l'identifiant ni le nom ne se correspondent, vérifiées à la main.
MANUAL = {"pkmn-fut2020": "fut20", "pkmn-30th-c": "me55c"}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *args):
        return None


OPENER = urllib.request.build_opener(NoRedirect)


def fetch(cache, name):
    path = cache / name
    if not path.exists():
        for attempt in range(4):
            try:
                with urllib.request.urlopen(urllib.request.Request(f"{DATA}/{name}", headers=AGENT), timeout=40) as r:
                    body = r.read()
                break
            except (OSError, http.client.IncompleteRead):
                time.sleep(2 * (attempt + 1))
        else:
            raise SystemExit(f"GitHub ne répond pas : {name}")
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(body)
    return json.loads(path.read_bytes())


def compact(text):
    folded = unicodedata.normalize("NFD", text.lower().replace("&", "and"))
    return re.sub("[^a-z0-9]", "", folded)


def short(number):
    """« 004/102 » → « 4 », « TG01 » reste « TG01 »."""
    head = number.split("/")[0].strip()
    return (head.lstrip("0") or "0") if head.isdigit() else head


def guesses(raw):
    """Identifiants pokemontcg.io probables : `sv03.5` → `sv3pt5`, `sv01` → `sv1`."""
    raw = raw.lower()
    m = re.match(r"([a-z]+)(\d+)(.*)$", raw)
    if not m:
        return [raw]
    letters, number, tail = m[1], m[2].lstrip("0") or "0", m[3]
    if tail.startswith(".5"):
        return [f"{letters}{number}pt5{tail[2:]}", f"{letters}{number}5{tail[2:]}"]
    return [f"{letters}{number}{tail}", raw]


def match_sets(db, theirs):
    by_id = {s["id"]: s for s in theirs}
    by_name = {}
    for s in theirs:
        by_name.setdefault(compact(s["name"]), []).append(s["id"])
    for set_id, name, printed, count in db.execute(
        "SELECT s.id, s.name_en, s.total_cards, (SELECT COUNT(*) FROM cards c WHERE c.set_id = s.id) "
        "FROM card_sets s WHERE s.game = 'pokemon' OR s.id LIKE 'pkmn-%'"
    ):
        raw = set_id.removeprefix("pkmn-")
        # Japonaises : absentes de pokemontcg.io. A1, B1a, P-A… : cartes du jeu mobile.
        if raw.startswith("jp-") or re.match(r"[AB]\d|P-", raw):
            continue
        named = compact(name)

        def plausible(s):
            close = abs(s["total"] - count) <= max(3, s["total"] // 10)
            return compact(s["name"]) == named or close or abs(s["printedTotal"] - (printed or 0)) <= 1 or s["id"] == raw.lower()

        found = MANUAL.get(set_id) or next((g for g in guesses(raw) if g in by_id and plausible(by_id[g])), None)
        same_name = by_name.get(named, [])
        found = found or (same_name[0] if len(same_name) == 1 else None)
        if found in by_id:
            yield set_id, found


def follow(ptcg_id):
    """Adresse d'arrivée, « » si le relais n'en connaît pas, None s'il ne répond pas."""
    request = urllib.request.Request(RELAY + urllib.parse.quote(ptcg_id), headers=AGENT)
    for attempt in range(5):
        try:
            OPENER.open(request, timeout=30).close()
            return ""
        except urllib.error.HTTPError as e:
            if e.code in (301, 302, 307, 308):
                m = TARGET.match(e.headers.get("Location", ""))
                return m[1] if m else ""
            if e.code == 404:
                return ""
        except OSError:
            pass
        time.sleep(0.5 * 2**attempt)
    return None


def numbered(path, number):
    """L'adresse finit-elle par le numéro de la carte ? « POP-Series-8/Chimchar-Lv8-POP812 » pour la 12."""
    digits = re.search(r"\d+", number)
    tail = re.search(r"-[A-Za-z0-9]*?(\d+)[a-z]?$", path)
    return bool(digits and tail and tail[1].endswith(digits[0].lstrip("0") or "0"))


def letters(text):
    return re.sub(r"[^a-z0-9]", "", unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode().lower())


def named(path, name):
    """L'adresse porte-t-elle un mot du nom ? Le relais envoie Whirlipede sur la fiche d'un Venipede."""
    words = [w for w in re.findall(r"[^\W\d_]+", name) if len(w) > 3] or [name]
    return any(letters(w) in letters(path.split("/")[1]) for w in words)


def main():
    db = sqlite3.connect(f"file:{pathlib.Path(sys.argv[1]).resolve()}?mode=ro", uri=True)
    cache = pathlib.Path(sys.argv[2])
    wanted = {}
    # Cartes dont aucune autre de l'extension ne porte le nom.
    alone = {}
    called = {}
    for set_id, theirs in sorted(match_sets(db, fetch(cache, "sets/en.json"))):
        cards = fetch(cache, f"cards/en/{theirs}.json")
        ids = {c["number"]: c["id"] for c in cards}
        names = [letters(c["name"]) for c in cards]
        called.update({c["id"]: c["name"] for c in cards})
        alone.update({c["id"]: n for c, n in zip(cards, names) if names.count(n) == 1})
        for card_id, number in db.execute("SELECT id, number FROM cards WHERE set_id = ?", (set_id,)):
            if short(number) in ids:
                wanted[card_id] = (ids[short(number)], short(number))
    log = cache / "redirections.tsv"
    known = dict(line.split("\t") for line in log.read_text().splitlines()) if log.exists() else {}
    todo = sorted({p for p, _ in wanted.values()} - known.keys())
    print(f"{len(wanted)} cartes reliées, {len(todo)} adresses à relever", flush=True)
    silent = 0
    with ThreadPoolExecutor(4) as pool, log.open("a", buffering=1) as out:
        for done, (ptcg_id, path) in enumerate(zip(todo, pool.map(follow, todo)), 1):
            if path is None:
                silent += 1
            else:
                known[ptcg_id] = path
                out.write(f"{ptcg_id}\t{path}\n")
            if done % 500 == 0:
                print(f"{done}/{len(todo)}, sans réponse : {silent}", flush=True)
    kept = {
        c: known[p] for c, (p, n) in wanted.items()
        if known.get(p) and named(known[p], called[p])
        and (numbered(known[p], n) or alone.get(p) == letters(known[p].split("/")[1]))
    }
    # Deux cartes différentes de pokemontcg.io sur la même fiche : l'une est mal reliée, sans qu'on
    # sache laquelle.
    owners = {}
    for card, path in kept.items():
        owners.setdefault(path, set()).add(wanted[card][0])
    shared = [c for c, path in kept.items() if len(owners[path]) > 1]
    for card in shared:
        del kept[card]
    print(f"{len(kept)} adresses gardées ; sans fiche : {sum(known.get(p) == '' for p, _ in wanted.values())} ; "
          f"incertaines : {sum(bool(known.get(p)) for p, _ in wanted.values()) - len(kept) - len(shared)} ; "
          f"fiche partagée : {len(shared)} ; sans réponse : {silent}")
    lines = ["# Carte du catalogue → fiche Cardmarket. Écrit par scripts/cardmarket-links.py."]
    lines += [f"{c}\t{path}" for c, path in sorted(kept.items())]
    OUT.write_text("\n".join(lines) + "\n")


main()
