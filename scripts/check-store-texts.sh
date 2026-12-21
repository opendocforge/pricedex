#!/usr/bin/env bash
# Vérifie la longueur des textes de store/ (limites de la Play Console et d'App Store Connect).
set -euo pipefail
cd "$(dirname "$0")/../store"
status=0
check() { # check <motif de fichier> <limite>
  local f n
  for f in $1; do
    [ -f "$f" ] || continue
    n=$(python3 -c 'import sys; print(len(open(sys.argv[1], encoding="utf-8").read().rstrip("\n")))' "$f")
    if [ "$n" -gt "$2" ]; then
      echo "TROP LONG : $f ($n caractères, limite $2)"
      status=1
    else
      echo "ok  $f ($n/$2)"
    fi
  done
}
check "play/*/title.txt" 30
check "play/*/short_description.txt" 80
check "play/*/full_description.txt" 4000
check "app-store/*/name.txt" 30
check "app-store/*/subtitle.txt" 30
check "app-store/*/keywords.txt" 100
check "app-store/*/promotional_text.txt" 170
check "app-store/*/description.txt" 4000
# Apple refuse les marques de tiers dans les mots-clés.
if grep -il "pok" app-store/*/keywords.txt; then
  echo "Les mots-clés App Store ne doivent pas contenir de marque Pokémon."
  status=1
fi
exit $status
