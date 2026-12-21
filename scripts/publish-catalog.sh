#!/usr/bin/env bash
# Publie un nouveau catalogue des cartes : crée une release GitHub « catalog-AAAA-MM-JJ » avec le
# fichier en pièce jointe, puis met à jour catalog/catalog.lock. Il reste à committer le .lock.
# Nécessite gh (connecté, droit d'écriture sur le dépôt).
#
# Usage : scripts/publish-catalog.sh <pricedex-catalog.db>
set -euo pipefail
cd "$(dirname "$0")/.."

db="${1:-}"
[ -f "$db" ] || { echo "Usage : $0 <pricedex-catalog.db>" >&2; exit 2; }

lock=catalog/catalog.lock
repo=$(sed -n 's/^repo=//p' "$lock")
file=pricedex-catalog.db
tag="catalog-$(date -u +%Y-%m-%d)"
if command -v sha256sum > /dev/null; then sha=$(sha256sum "$db" | cut -d' ' -f1); else sha=$(shasum -a 256 "$db" | cut -d' ' -f1); fi
size=$(wc -c < "$db" | tr -d ' ')
count() { python3 -c 'import sqlite3, sys; print(sqlite3.connect(sys.argv[1]).execute(f"SELECT count(*) FROM {sys.argv[2]}").fetchone()[0])' "$db" "$1" 2>/dev/null || echo "?"; }
cards=$(count cards)
sets=$(count card_sets)

if gh api "repos/$repo/releases/tags/$tag" > /dev/null 2>&1; then
  echo "La release $tag existe déjà : supprime-la ou attends demain." >&2
  exit 1
fi

release_id=$(gh api "repos/$repo/releases" \
  -f tag_name="$tag" \
  -f target_commitish="$(git rev-parse HEAD)" \
  -f name="Catalogue des cartes $(date -u +%Y-%m-%d)" \
  -f body="Catalogue SQLite embarqué dans les apps ($cards cartes, $sets extensions). Téléchargé à la construction par scripts/fetch-catalog.sh (empreinte SHA-256 $sha) : ne pas supprimer tant qu'un commit y fait référence." \
  -f make_latest=false \
  --jq .id)

gh api --method POST \
  -H "Content-Type: application/octet-stream" \
  "https://uploads.github.com/repos/$repo/releases/$release_id/assets?name=$file" \
  --input "$db" --jq .browser_download_url

sed -i.bak -e "s/^tag=.*/tag=$tag/" -e "s/^sha256=.*/sha256=$sha/" -e "s/^size=.*/size=$size/" "$lock"
rm -f "$lock.bak"
echo "✓ $tag publié ; catalog/catalog.lock mis à jour (à committer)."
