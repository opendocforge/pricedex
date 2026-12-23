#!/usr/bin/env bash
# Copie les fiches coréennes, chinoises et japonaises du catalogue libre PTCG-database (licence MIT),
# sans ses images ni son historique. Usage : scripts/fetch-open-cards.sh <dossier>
set -euo pipefail

dir=${1:?dossier de destination}
rm -rf "$dir"
git clone -q --depth 1 --filter=blob:none --sparse https://github.com/type-null/PTCG-database.git "$dir"
git -C "$dir" sparse-checkout set data_jp data_ko data_tc
for language in jp ko tc; do
  count=$(find "$dir/data_$language" -name '*.json' | wc -l)
  echo "data_$language : $count cartes"
  if [ "$count" -lt 1000 ]; then
    echo "data_$language est presque vide : le catalogue libre a changé de forme." >&2
    exit 1
  fi
done
