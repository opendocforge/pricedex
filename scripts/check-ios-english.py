#!/usr/bin/env python3
"""Vérifie que chaque phrase de l'app iPhone a sa traduction anglaise.

SwiftUI affiche en silence le français quand une clé manque dans en.lproj. Ce contrôle relève les
phrases traduisibles du code (`tr("…")`, `Text("…")`, `Label("…")`, titres passés aux composants
maison) et signale celles qui n'ont pas de clé, avec le bon type de valeur insérée (%@ ou %lld).

    scripts/check-ios-english.py
"""
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent / "ios"
STRINGS = ROOT / "PriceDexApp/Resources/en.lproj/Localizable.strings"
# Le widget a son propre fichier, qui couvre aussi les vues partagées avec l'app.
WIDGET_STRINGS = ROOT / "PriceDexWidget/en.lproj/Localizable.strings"

# Paramètres dont le littéral est traduit par SwiftUI ou par `uiText`.
CALLS = (
    "tr|uiText|Text|Label|Button|Picker|Toggle|TextField|SecureField|Section|SectionLabel|Menu|Link"
    r"|CollapsibleSection|FilterChip|ListTile|FirstStep|Entry|LedgerRow|PriceField|choices|EmptyListMessage|legendItem"
    r"|\.navigationTitle|\.alert|\.confirmationDialog|\.accessibilityLabel|\.accessibilityHint|\.searchable|\.configurationDisplayName|\.description"
)
# Identiques dans les deux langues : noms propres, sigles, marques.
SAME = {
    "Collection", "Scanner", "Wishlist", "Pépite", "Pépite Cloud", "Email", "PSA", "BGS", "ETB", "Displays",
    "Bundles", "Cases", "TCGplayer", "Cardmarket", "eBay", "Vinted", "Pokémon", "Pokémon JP", "One Piece",
    "Lorcana", "BOX", "OK", "FR", "EN", "JP", "Holo", "checkmark", "https://...",
}
# Bornes internes d'une valeur insérée.
OPEN, CLOSE = "\x02", "\x03"
LETTERS = re.compile(r"[A-Za-zÀ-ÿ]{3,}")


def literal(src: str, i: int) -> tuple[str, int]:
    """Littéral Swift ouvert en `i` : texte avec {expression} pour chaque valeur, et position de fin."""
    out, j = "", i + 1
    while src[j] != '"':
        if src.startswith("\\(", j):
            depth, j, start = 1, j + 2, j + 2
            while depth:
                if src[j] == '"':
                    _, j = literal(src, j)
                    continue
                depth += {"(": 1, ")": -1}.get(src[j], 0)
                j += 1
            out += OPEN + src[start:j - 1] + CLOSE
        elif src[j] == "\\":
            out += src[j:j + 2]
            j += 2
        else:
            out += src[j]
            j += 1
    return out, j + 1


def is_integer(expr: str) -> bool:
    """Valeur entière d'après son écriture : l'app convertit par `Int(…)` ou compte des éléments."""
    return bool(re.fullmatch(r"Int\(.*\)|[\w.?!]*\.count|\w*(?:Count|counts?\.\w+)|n|cols|columns|step|sets|index \+ 1"
                             r"|owned|activeAlerts|totalCloud|ageDays|\w+\.count - 1|\w*[sS]tep\w*(?: \+ 1)?"
                             r"|current \+ 1|total|count|http\.statusCode|doneCount|loaded|days|missing|page \+ 1|place\.\w+"
                             r"|(?:binder|selected)\.(?:owned|total)", expr.strip()))


def check(strings: Path, files: list[Path]) -> int:
    text = strings.read_text(encoding="utf-8")
    keys = set(re.findall(r'^"((?:[^"\\]|\\.)*)"\s*=', text, re.M))
    dup = [k for k in keys if len(re.findall(r'^"' + re.escape(k) + r'"\s*=', text, re.M)) > 1]
    missing, used = [], set()
    for path in files:
        if "Generated" in path.parts:
            continue
        src = "\n".join("" if line.strip().startswith("//") else line for line in path.read_text(encoding="utf-8").split("\n"))
        for m in re.finditer(rf'(?<![\w.])(?:{CALLS})\(\s*(?=(?:[^"\n]*\? *)?")|(?:title|subtitle|label|text|prompt): (?=")', src):
            i = src.index('"', m.end() - 1 if src[m.end() - 1] == '"' else m.end())
            if src.startswith('"""', i) or src[m.start():].startswith("label: \"fr.pepite"):
                continue
            # « condition ? "a" : "b" » : les deux branches sont traduites.
            phrases = []
            while True:
                phrase, end = literal(src, i)
                phrases.append(phrase)
                alt = re.match(r'\s*:\s*(?=")', src[end:]) if "?" in src[m.end():i] or len(phrases) > 1 else None
                if not alt:
                    break
                i = end + alt.end()
            for phrase in phrases:
                key = re.sub(f"{OPEN}(.*?){CLOSE}", lambda v: "%lld" if is_integer(v[1]) else "%@", phrase, flags=re.S)
                used.add(key)
                if key in keys or key in SAME or not LETTERS.search(re.sub(r"%@|%lld", "", key)):
                    continue
                missing.append(f"{path.relative_to(ROOT)}:{src.count(chr(10), 0, i) + 1}: {key}")
    for line in dict.fromkeys(missing):
        print("sans traduction :", line)
    for key in sorted(dup):
        print("clé en double :", key)
    print(f"{strings.relative_to(ROOT).parts[0]} : {len(keys)} traductions, {len(set(missing))} phrase(s) sans traduction")
    return 1 if missing or dup else 0


def main() -> int:
    app = sorted((ROOT / "PriceDexApp").rglob("*.swift"))
    widget = sorted([*(ROOT / "PriceDexWidget").rglob("*.swift"), *(ROOT / "PriceDexApp/Shared").rglob("*.swift")])
    return check(STRINGS, app) | check(WIDGET_STRINGS, widget)


if __name__ == "__main__":
    sys.exit(main())
