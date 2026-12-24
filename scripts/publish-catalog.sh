#!/usr/bin/env bash
# Publie un nouveau catalogue des cartes : ajoute le fichier à la branche « catalogue » du dépôt, dans
# le dossier « catalog-AAAA-MM-JJ », puis met à jour catalog/catalog.lock. Il reste à committer le
# .lock. Les versions précédentes restent dans la branche : les anciens commits s'en servent encore.
# Ni la branche courante ni les fichiers du dossier de travail ne changent. Il faut le droit d'écriture
# sur « origin ».
#
# Usage : scripts/publish-catalog.sh <pricedex-catalog.db> [catalog-AAAA-MM-JJ]
#   CATALOG_NOTE : texte ajouté à la fin du message de commit (facultatif)
set -euo pipefail

db="${1:-}"
[ -f "$db" ] || { echo "Usage : $0 <pricedex-catalog.db> [catalog-AAAA-MM-JJ]" >&2; exit 2; }
db="$(cd "$(dirname "$db")" && pwd)/$(basename "$db")"
tag="${2:-catalog-$(date -u +%Y-%m-%d)}"
[[ $tag =~ ^catalog-[0-9]{4}-[0-9]{2}-[0-9]{2}$ ]] || { echo "Nom de version inattendu : $tag" >&2; exit 2; }
cd "$(dirname "$0")/.."

lock=catalog/catalog.lock
branch=$(sed -n 's/^branch=//p' "$lock")
file=$(sed -n 's/^file=//p' "$lock")
if command -v sha256sum > /dev/null; then sha=$(sha256sum "$db" | cut -d' ' -f1); else sha=$(shasum -a 256 "$db" | cut -d' ' -f1); fi
size=$(wc -c < "$db" | tr -d ' ')
count() { python3 -c 'import sqlite3, sys; print(sqlite3.connect(sys.argv[1]).execute(f"SELECT count(*) FROM {sys.argv[2]}").fetchone()[0])' "$db" "$1" 2>/dev/null || echo "?"; }

# La branche est construite à part, dans un index temporaire.
index=$(mktemp -d)
trap 'rm -rf "$index"' EXIT
export GIT_INDEX_FILE="$index/index"
parent=()
# Une panne du réseau ne doit pas passer pour une branche absente.
found=$(git ls-remote origin "refs/heads/$branch")
if [ -n "$found" ]; then
  git fetch -q origin "refs/heads/$branch"
  parent=(-p "$(git rev-parse FETCH_HEAD)")
  git read-tree FETCH_HEAD
  if git cat-file -e "FETCH_HEAD:$tag/$file" 2>/dev/null; then
    echo "La version $tag existe déjà dans la branche « $branch » : attends demain ou donne un autre nom." >&2
    exit 1
  fi
fi
blob=$(git hash-object -w --no-filters "$db")
git update-index --add --cacheinfo "100644,$blob,$tag/$file"
commit=$(printf '%s\n\n%s\n%s\n%s' "Catalogue des cartes $tag" \
  "$(count cards) cartes, $(count card_sets) extensions, SHA-256 $sha." \
  "Téléchargé à la construction par scripts/fetch-catalog.sh : ne pas supprimer." \
  "${CATALOG_NOTE:+$'\n'$CATALOG_NOTE$'\n'}" \
  | git commit-tree "$(git write-tree)" ${parent[@]+"${parent[@]}"})
# Sans --force : si quelqu'un a publié entre-temps, l'envoi est refusé.
git push -q origin "$commit:refs/heads/$branch"

sed -i.bak -e "s/^tag=.*/tag=$tag/" -e "s/^sha256=.*/sha256=$sha/" -e "s/^size=.*/size=$size/" "$lock"
rm -f "$lock.bak"
echo "✓ $tag publié dans la branche « $branch » ; catalog/catalog.lock mis à jour (à committer)."
