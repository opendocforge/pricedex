#!/usr/bin/env bash
# Télécharge le catalogue des cartes décrit par catalog/catalog.lock (branche « catalogue » du
# dépôt) et vérifie son empreinte SHA-256. Sans argument, le place dans l'app Android et dans l'app iOS ; rien n'est
# téléchargé si les fichiers en place ont déjà la bonne empreinte.
#
# Usage :
#   scripts/fetch-catalog.sh              # android/…/assets et ios/…/Resources
#   scripts/fetch-catalog.sh --out FILE   # un seul fichier (serveur, flux de prix)
set -euo pipefail
# Chemin de --out relatif au dossier d'appel, avant de passer à la racine du dépôt.
if [ "${1:-}" = "--out" ] && [ -n "${2:-}" ]; then
  case "$2" in /*) out="$2" ;; *) out="$PWD/$2" ;; esac
fi
cd "$(dirname "$0")/.."

lock=catalog/catalog.lock
field() { sed -n "s/^$1=//p" "$lock"; }
repo=$(field repo) branch=$(field branch) tag=$(field tag) file=$(field file) sha=$(field sha256)
url="https://raw.githubusercontent.com/$repo/$branch/$tag/$file"

if [ "${1:-}" = "--out" ]; then
  [ -n "${2:-}" ] || { echo "Usage : $0 [--out FICHIER]" >&2; exit 2; }
  targets=("$out")
else
  targets=(android/app/src/main/assets/pricedex-catalog.db ios/PriceDexApp/Resources/pricedex-catalog.db)
fi

sha256_of() {
  if command -v sha256sum > /dev/null; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi
}

missing=()
for t in "${targets[@]}"; do
  if [ -f "$t" ] && [ "$(sha256_of "$t")" = "$sha" ]; then
    echo "✓ $t déjà à jour ($tag)"
  else
    missing+=("$t")
  fi
done
[ ${#missing[@]} -eq 0 ] && exit 0

# Une copie déjà présente dans le dépôt (Android ou iOS) avec la bonne empreinte évite le
# téléchargement.
src=""
for c in android/app/src/main/assets/pricedex-catalog.db ios/PriceDexApp/Resources/pricedex-catalog.db; do
  if [ -f "$c" ] && [ "$(sha256_of "$c")" = "$sha" ]; then src="$c"; break; fi
done

tmp=$(mktemp)
trap 'rm -f "$tmp"' EXIT
if [ -n "$src" ]; then
  cp "$src" "$tmp"
else
  echo "Téléchargement du catalogue $tag…"
  curl -fsSL --retry 4 --retry-delay 5 -o "$tmp" "$url"
  got=$(sha256_of "$tmp")
  if [ "$got" != "$sha" ]; then
    echo "Empreinte inattendue pour $url : $got (attendu $sha)" >&2
    exit 1
  fi
fi
for t in "${missing[@]}"; do
  mkdir -p "$(dirname "$t")"
  cp "$tmp" "$t"
  chmod 644 "$t"
  echo "✓ $t ($tag)"
done
