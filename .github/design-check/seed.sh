#!/usr/bin/env bash
# TEMPORAIRE (design-check) : base de démonstration pour les captures d'écran.
# Usage : seed.sh <dossier contenant pricedex-catalog.db et prices.json> <base produite>
set -euo pipefail
RES="$1"
OUT="$2"
case "$OUT" in /*) ABS="$OUT" ;; *) ABS="$PWD/$OUT" ;; esac
mkdir -p crates/pricedex-ffi/examples
cp .github/design-check/seed_demo.rs crates/pricedex-ffi/examples/seed_demo.rs
rm -f "$OUT"
cargo run -q -p pricedex-ffi --example seed_demo -- "$ABS" "$RES/pricedex-catalog.db" "$RES/prices.json"
# Cotes antidatées : une courbe réaliste sur 7 jours à 1 an.
python3 - "$OUT" .github/design-check/backdate.sql <<'PY'
import sqlite3, sys
c = sqlite3.connect(sys.argv[1])
c.executescript(open(sys.argv[2]).read())
c.commit()
print("cotes :", c.execute("SELECT count(*) FROM price_quotes").fetchone()[0])
c.close()
PY
ls -la "$OUT"*
