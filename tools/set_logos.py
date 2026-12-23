#!/usr/bin/env python3
"""Associe un logo à chaque extension du catalogue (crates/pricedex-ffi/data/set_logos.tsv).

Usage :
    python3 tools/set_logos.py android/app/src/main/assets/pricedex-catalog.db \
        crates/pricedex-ffi/data/set_logos.tsv [--cache DOSSIER]

Sources, de la plus sûre à la plus générale :
  1. le logo de l'extension elle-même : TCGdex (FR puis EN), Scrydex (EN et JP),
     pokemontcg.io, Limitless (extensions Pocket) ;
  2. celui de l'extension mère (« EX Forces Cachées Collection Zarbi » → Forces Cachées,
     « SV: Stellar Miracle Deck Build Box » → Stellar Miracle) ;
  3. le logo « PROMO » pour les ensembles de cartes promo ;
  4. le logo de l'époque (Écarlate et Violet, Épée et Bouclier…) d'après la date de sortie,
     pour les decks, coffrets et kits qui n'ont pas de logo à eux.

Chaque adresse retenue est téléchargée et vérifiée (image valide, pas le logo générique que
Scrydex renvoie pour une extension inconnue). Seules les adresses sont versionnées : les
images restent chez leurs hébergeurs.
"""
import argparse
import hashlib
import html
import io
import json
import os
import re
import sqlite3
import sys
import unicodedata
import urllib.request
from concurrent.futures import ThreadPoolExecutor

UA = {"User-Agent": "Mozilla/5.0 (PriceDex set-logo builder)"}


def fetch(url, cache, binary=False):
    name = hashlib.sha1(url.encode()).hexdigest()
    path = os.path.join(cache, name)
    if not os.path.exists(path):
        req = urllib.request.Request(url, headers=UA)
        try:
            with urllib.request.urlopen(req, timeout=40) as r:
                data = r.read()
        except Exception:
            data = b""
        with open(path, "wb") as f:
            f.write(data)
    with open(path, "rb") as f:
        data = f.read()
    return data if binary else data.decode("utf-8", "replace")


def norm(text):
    text = unicodedata.normalize("NFKD", text or "").encode("ascii", "ignore").decode().lower()
    text = text.replace("&", " and ").replace("pokemon", " ")
    return re.sub(r"[^a-z0-9]+", " ", text).strip()


def parse_scrydex(page):
    rows = []
    for m in re.finditer(r'data-url="/pokemon/expansions/[^/"]+/([^"]+)"(.*?)</tr>', page, re.S):
        sid, body = m.groups()
        name = re.search(r'transition-colors">([^<]+)</span>', body)
        cells = re.findall(r'font-mono text-sm">([^<]*)</span>', body)
        date = re.search(r'tracking-widest">([^<]*)</span>', body)
        rows.append({
            "id": sid,
            "name": html.unescape(name.group(1)) if name else "",
            "count": int(cells[1]) if len(cells) > 1 and cells[1].isdigit() else None,
            "date": date.group(1).replace("/", "-") if date else None,
            "logo": f"https://images.scrydex.com/pokemon/{sid}-logo/logo",
        })
    return rows


# Début de chaque époque (sorties internationales, puis japonaises) → série TCGdex.
ERAS_INTL = [("2000-12-16", "base"), ("2002-09-15", "neo"), ("2003-06-18", "ecard"), ("2007-05-01", "ex"),
             ("2009-02-11", "dp"), ("2010-02-10", "pl"), ("2011-04-25", "hgss"), ("2014-02-05", "bw"),
             ("2017-02-03", "xy"), ("2020-02-07", "sm"), ("2023-03-31", "swsh"), ("2025-09-26", "sv"),
             ("9999-12-31", "me")]
ERAS_JP = [("2000-07-01", "base"), ("2001-11-01", "neo"), ("2003-07-01", "ecard"), ("2006-09-30", "ex"),
           ("2008-09-01", "dp"), ("2009-12-01", "pl"), ("2010-09-18", "hgss"), ("2013-12-06", "bw"),
           ("2016-12-09", "xy"), ("2019-12-06", "sm"), ("2023-01-20", "swsh"), ("2025-08-01", "sv"),
           ("9999-12-31", "me")]

# Extensions internationales sans correspondance automatique : identifiant Scrydex/pokemontcg.io.
INTL_ALIASES = {
    "pkmn-30th-c": "me55c",
    "pkmn-tcg-classic": "clc",
    "pkmn-best": "bp",
    "pkmn-base-sl": "base1",
    "pkmn-exu": "ex10",
    "pkmn-tk-hs-g": "tk4b",
    "pkmn-tk-hs-r": "tk4a",
}


# Extensions japonaises : même extension sous un autre identifiant Scrydex, ou équivalent
# international certain (même liste de cartes) quand Scrydex n'a pas le logo japonais.
JP_ALIASES = {
    "BW8a": "bw8s_ja",  # ラセンフォース = Spiral Force
    "SVK": "sv7_ja",  # Deck Build Box Stellar Miracle
}
JP_INTL_EQUIVALENTS = {
    "PMCG1": "base1", "PMCG2": "base2", "PMCG3": "base3", "PMCG4": "base5", "PMCG5": "gym1", "PMCG6": "gym2",
    "neo1": "neo1", "neo2": "neo2", "neo3": "neo3", "neo4": "neo4",
    "ADV1": "ex1", "ADV2": "ex2", "ADV3": "ex3", "ADV4": "ex4", "ADV5": "ex5",
    "PCG1": "ex6", "PCG2": "ex8", "PCG3": "ex7", "PCG6": "ex11", "PCG7": "ex13", "PCG8": "ex14",
    "E1": "ecard1", "E2": "ecard2", "E3": "ecard2", "E4": "ecard3", "E5": "ecard3",
}
# Les mêmes, quand l'extension japonaise (ou un deck tiré d'elle) est nommée en anglais.
JP_NAME_EQUIVALENTS = {
    "Base Expansion Pack": "ecard1", "The Town on No Map": "ecard2", "Wind from the Sea": "ecard2",
    "Split Earth": "ecard3", "Mysterious Mountains": "ecard3", "Miracle of the Desert": "ex2",
    "Rulers of the Heavens": "ex3", "Magma VS Aqua": "ex4", "Undone Seal": "ex5", "Flight of Legends": "ex6",
    "Clash of the Blue Sky": "ex8", "Rocket Gang Strikes Back": "ex7", "Holon Research Tower": "ex11",
    "Holon Phantom": "ex13", "Miracle Crystal": "ex14", "TCG Classic": "clc",
    "Space-Time Creation": "dp1", "Secret of the Lakes": "dp2", "Shining Darkness": "dp3", "Dawn Dash": "dp4",
    "Moonlit Pursuit": "dp4", "Temple of Anger": "dp6", "Cry from the Mysterious": "dp6",
}
# Époques dont la première extension ne porte pas le nom de l'époque (« neo genesis »,
# « Expédition », « EX Rubis & Saphir », « Jungle ») : logo Pokémon TCG générique.
GENERIC_ERAS = {"base", "neo", "ecard", "ex"}


# Extensions créées par le moteur au démarrage (pricedex-db : seed.rs et multitcg.rs), absentes
# du catalogue livré : (identifiant, jeu, code, extension du catalogue dont reprendre le logo).
SEEDED_SETS = [
    ("pkmn-sv3pt5", "pokemon", "MEW", "pkmn-sv03.5"),
    ("pkmn-sv8pt5", "pokemon", "PRE", "pkmn-sv08.5"),
    ("op-op01", "one_piece", "OP01", None),
    ("op-op05", "one_piece", "OP05", None),
    ("op-op09", "one_piece", "OP09", None),
    ("lor-tfc", "lorcana", "TFC", None),
    ("lor-azur", "lorcana", "AZS", None),
]
SCRYDEX_GAME = {"one_piece": "onepiece", "lorcana": "lorcana"}


# Série du catalogue → époque. Les séries fourre-tout (promos, McDonald's, kits, « Classique &
# Promos ») n'y sont pas : leur époque vient de la date de sortie.
SERIES_ERAS = {
    "Méga-Évolution": "me", "Écarlate et Violet": "sv", "Épée et Bouclier": "swsh", "Soleil et Lune": "sm",
    "XY": "xy", "Noir & Blanc": "bw", "HeartGold SoulSilver": "hgss", "Platine": "pl", "Diamant & Perle": "dp",
    "EX": "ex", "e-cards": "ecard", "Neo": "neo", "Base": "base",
    "Japon · Méga-Évolution (MEGA)": "me", "Japon · Écarlate & Violet (SV)": "sv",
    "Japon · Épée & Bouclier (S)": "swsh", "Japon · Soleil & Lune (SM)": "sm", "Japon · XY": "xy",
    "Japon · Noir & Blanc (BW)": "bw", "Japon · LEGEND": "hgss", "Japon · Neo / VS": "neo",
    "Japon · ADV / PCG": "ex", "Japon · PCG / EX": "ex", "Japon · ADV / EX": "ex", "Japon · e-Card": "ecard",
    "Japon · Classique (1996-2000)": "base",
}


# Produits sans date, ou dont la date du catalogue est fausse (cartes distributeur de 1998-1999
# datées de 2026). « base » : logo Pokémon TCG générique.
NAME_ERAS = {"Vending Machine": "base", "XY Era": "xy", "LEGEND Era": "hgss", "Jumbo Cards": "base",
             "Mega Evolution Era": "me", "Scarlet & Violet Era": "sv", "Sword & Shield Era": "swsh",
             "Sun & Moon Era": "sm", "Unnumbered Energies": "base"}


def era_of(date, jp, series=None, name=None):
    for key, era in NAME_ERAS.items():
        if key in (name or ""):
            return era
    if series in SERIES_ERAS:
        return SERIES_ERAS[series]
    if jp and not date:
        return "base"
    for end, era in ERAS_JP if jp else ERAS_INTL:
        if (date or "9999") < end:
            return era
    return "me"


def scrydex_jp_keys(suffix, name):
    """Identifiants Scrydex japonais plausibles pour un code PriceDex (S12a → swsh12a_ja…)."""
    keys = []
    for code in [suffix] + re.findall(r"^([A-Za-z0-9+\-]+):\s", name or "") + re.findall(r"\(([A-Za-z0-9\-]+)\)\s*$", name or ""):
        c = code.lower().replace("+", "plus")
        keys.append(c)
        keys.append(c.replace("-", ""))
        m = re.match(r"^s(\d+[a-z]?)$", c)
        if m:
            keys.append("swsh" + m.group(1))
        m = re.match(r"^e(\d)$", c)
        if m:
            keys.append("ecard" + m.group(1))
    return [k + "_ja" for k in dict.fromkeys(keys)]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("catalog")
    ap.add_argument("output")
    ap.add_argument("--cache", default=".set-logos-cache")
    ap.add_argument("--report")
    args = ap.parse_args()
    os.makedirs(args.cache, exist_ok=True)
    get = lambda url: fetch(url, args.cache)

    tcgdex = {lang: {s["id"].lower(): s for s in json.loads(get(f"https://api.tcgdex.net/v2/{lang}/sets"))}
              for lang in ("fr", "en")}
    eras = {}
    for lang in ("en", "fr"):  # le FR l'emporte quand il existe
        for s in json.loads(get(f"https://api.tcgdex.net/v2/{lang}/series")):
            if s.get("logo"):
                eras[s["id"]] = s["logo"] + ".webp"
    generic = tcgdex["en"]["base1"]["logo"] + ".webp"  # « Pokémon Trading Card Game »
    for era in GENERIC_ERAS:
        eras[era] = generic
    scrydex = parse_scrydex(get("https://scrydex.com/pokemon/expansions")) + \
        parse_scrydex(get("https://scrydex.com/pokemon/jp/expansions"))
    scr = {s["id"]: s for s in scrydex}
    ptcg = {s["id"]: s for s in json.loads(get("https://api.pokemontcg.io/v2/sets?pageSize=250"))["data"]}
    pocket = set(re.findall(r"https://s3\.limitlesstcg\.com/pocket/sets/([A-Za-z0-9]+)\.webp",
                            get("https://pocket.limitlesstcg.com/cards")))
    placeholder = hashlib.md5(fetch("https://images.scrydex.com/pokemon/zzzz-logo/logo", args.cache, True)).hexdigest()

    def usable(url):
        data = fetch(url, args.cache, True)
        if len(data) < 200 or hashlib.md5(data).hexdigest() == placeholder:
            return False
        return data[:4] in (b"\x89PNG", b"RIFF") or data[:3] == b"\xff\xd8\xff"

    # Préchargement parallèle de tous les logos candidats.
    candidates = [s["logo"] for s in scrydex] + [s["images"]["logo"] for s in ptcg.values()] + \
        [t["logo"] + ".webp" for lang in tcgdex.values() for t in lang.values() if t.get("logo")] + list(eras.values()) + \
        [f"https://s3.limitlesstcg.com/pocket/sets/{p}.webp" for p in pocket]
    with ThreadPoolExecutor(16) as pool:
        list(pool.map(lambda u: fetch(u, args.cache, True), candidates))

    scr_en = [s for s in scrydex if not s["id"].endswith("_ja") and usable(s["logo"])]
    scr_ja = [s for s in scrydex if s["id"].endswith("_ja") and usable(s["logo"])]
    promo_logo = scr["svp"]["logo"]

    def by_name(pool, name, date):
        n = norm(name)
        hits = [s for s in pool if n and norm(s["name"]) == n]
        hits.sort(key=lambda s: abs(int((s.get("date") or "0000")[:4]) - int((date or "0000")[:4])))
        return hits[0] if hits else None

    def by_date_count(pool, date, count):
        hits = [s for s in pool if date and s.get("date") == date and s.get("count") and count
                and abs(s["count"] - count) <= max(3, count // 10)]
        return hits[0] if len(hits) == 1 else None

    def years_apart(a, b):
        if not a or not b:
            return 0
        return abs(int(a[:4]) - int(b[:4]))

    def parent(pool, name, date):
        """Extension mère nommée dans le nom (« … Deck Build Box Stellar Miracle »), sortie peu
        avant. Rien si deux extensions sont nommées (« Ultra Sun & Ultra Moon … »)."""
        n = f" {norm(name)} "
        hits = []
        for s in pool:
            sn = norm(s["name"])
            if len(sn) >= 8 and f" {sn} " in n and n.strip() != sn and s.get("date") and date \
                    and s["date"] <= date and years_apart(s["date"], date) <= 2:
                hits.append(s)
        names = {norm(h["name"]) for h in hits}
        hits = [h for h in hits if not any(norm(h["name"]) != o and norm(h["name"]) in o for o in names)]
        return hits[0] if len({norm(h["name"]) for h in hits}) == 1 else None

    db = sqlite3.connect(args.catalog)
    sets = db.execute("SELECT id, code, name_fr, name_en, total_cards, release_date, series FROM card_sets ORDER BY id").fetchall()
    out, kinds = [], {}
    for sid, code, name_fr, name_en, total, date, series in sets:
        jp = sid.startswith("pkmn-jp-")
        suffix = sid[len("pkmn-jp-"):] if jp else sid[len("pkmn-"):]
        found = None
        if not jp:
            for lang in ("fr", "en"):
                t = tcgdex[lang].get(suffix.lower())
                if not found and t and t.get("logo") and usable(t["logo"] + ".webp"):
                    found = ("own", t["logo"] + ".webp")
            pid = re.sub(r"(?<=[a-z])0(\d)", r"\1", suffix.lower()).replace(".5", "pt5")
            hints = re.findall(r"https://images\.pokemontcg\.io/([^/]+)/",
                               " ".join(u for (u,) in db.execute("SELECT image_url FROM cards WHERE set_id = ? AND image_url LIKE 'https://images.pokemontcg.io/%'", (sid,))))
            mcd = re.search(r"McDonald.s (\d{4})", name_en or "")
            ids = [INTL_ALIASES.get(sid), pid] + sorted(set(hints)) + ([f"mcd{mcd.group(1)[2:]}"] if mcd else [])
            for i in filter(None, ids):
                if found:
                    break
                if i in scr and usable(scr[i]["logo"]):
                    found = ("own", scr[i]["logo"])
                elif i in ptcg and usable(ptcg[i]["images"]["logo"]):
                    found = ("own", ptcg[i]["images"]["logo"])
            if not found:
                h = by_name(scr_en, name_en, date)
                if h:
                    found = ("own", h["logo"])
            if not found and suffix in pocket:
                found = ("own", f"https://s3.limitlesstcg.com/pocket/sets/{suffix}.webp")
            if not found:
                p = parent(scr_en, name_en, date)
                if p:
                    found = ("parent", p["logo"])
        else:
            keys = ([JP_ALIASES[suffix]] if suffix in JP_ALIASES else []) + scrydex_jp_keys(suffix, name_en)
            for k in keys:
                if k in scr and usable(scr[k]["logo"]) and years_apart(scr[k]["date"], date) <= 2:
                    found = ("own", scr[k]["logo"])
                    break
            stripped = re.sub(r"^[A-Za-z0-9+\-]+:\s", "", name_en or "")
            if not found:
                # Sans date, « Champion Road » serait pris pour l'extension de 2018 du même nom.
                h = by_name(scr_ja, stripped, date) if date else None
                if h:
                    found = ("own", h["logo"])
            if not found:
                h = by_date_count(scr_ja, date, total)
                if h:
                    found = ("own", h["logo"])
            equivalent = JP_INTL_EQUIVALENTS.get(suffix) or next(
                (v for k, v in JP_NAME_EQUIVALENTS.items() if f" {norm(k)} " in f" {norm(name_en)} "), None)
            if not found and equivalent:
                t = tcgdex["fr"].get(equivalent) or {}
                t = t if t.get("logo") else tcgdex["en"].get(equivalent) or {}
                if t.get("logo") and usable(t["logo"] + ".webp"):
                    found = ("intl", t["logo"] + ".webp")
                elif equivalent in scr and usable(scr[equivalent]["logo"]):
                    found = ("intl", scr[equivalent]["logo"])
            if not found:
                p = parent(scr_ja, stripped, date)
                if p:
                    found = ("parent", p["logo"])
        if not found and re.search(r"promo|-p\b|プロモ", f"{name_fr} {name_en} {code}", re.I):
            found = ("promo", promo_logo)
        if not found:
            era = era_of(date, jp, series, name_en)
            found = ("era", eras.get(era) or eras["sv"])
        out.append((sid, found[1]))
        kinds[sid] = found[0]

    logos = dict(out)
    for sid, game, code, same_as in SEEDED_SETS:
        if same_as:
            url, kind = logos[same_as], kinds[same_as]
        else:
            url, kind = f"https://images.scrydex.com/{SCRYDEX_GAME[game]}/{code}-logo/logo", "own"
            if not usable(url):
                sys.exit(f"pas de logo pour {sid} ({url})")
        out.append((sid, url))
        kinds[sid] = kind
    out.sort()

    with open(args.output, "w", encoding="utf-8") as f:
        f.write("# Logo de chaque extension (généré par tools/set_logos.py, ne pas modifier à la main).\n")
        for sid, url in out:
            f.write(f"{sid}\t{url}\n")
    counts = {}
    for k in kinds.values():
        counts[k] = counts.get(k, 0) + 1
    print(f"{len(out)} extensions : " + ", ".join(f"{k} {v}" for k, v in sorted(counts.items())), file=sys.stderr)
    if args.report:
        with open(args.report, "w", encoding="utf-8") as f:
            json.dump([{"id": s[0], "code": s[1], "name": s[3], "date": s[5], "kind": kinds[s[0]], "logo": dict(out)[s[0]]}
                       for s in sets] + [{"id": s[0], "code": s[2], "name": s[0], "date": None, "kind": kinds[s[0]],
                                          "logo": dict(out)[s[0]]} for s in SEEDED_SETS], f, ensure_ascii=False, indent=0)


if __name__ == "__main__":
    main()
