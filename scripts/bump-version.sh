#!/usr/bin/env bash
# Change le numéro de version de Pépite partout à la fois :
#   - Cargo.toml (workspace : serveur, moteur, outils) et Cargo.lock ;
#   - android/app/build.gradle.kts (versionName) ;
#   - ios/project.yml (MARKETING_VERSION).
#
# Usage :
#   scripts/bump-version.sh 0.14.0   # change la version
#   scripts/bump-version.sh --check  # vérifie que les trois fichiers sont d'accord (CI)
#
# Le numéro de build (versionCode Android, CFBundleVersion iOS) est calculé par la CI à partir de
# la date du commit : il n'y a rien à changer à la main.
set -euo pipefail
cd "$(dirname "$0")/.."

cargo_version() { sed -n '/^\[workspace.package\]/,/^\[/{s/^version = "\(.*\)"/\1/p}' Cargo.toml; }
android_version() { sed -n 's/.*versionName = "\([^"]*\)".*/\1/p' android/app/build.gradle.kts; }
ios_version() { sed -n 's/.*MARKETING_VERSION: "\([^"]*\)".*/\1/p' ios/project.yml; }

if [ "${1:-}" = "--check" ]; then
  c=$(cargo_version) a=$(android_version) i=$(ios_version)
  echo "Cargo $c · Android $a · iOS $i"
  if [ "$c" != "$a" ] || [ "$c" != "$i" ]; then
    echo "Les numéros de version ne sont pas d'accord : lancer scripts/bump-version.sh $c" >&2
    exit 1
  fi
  exit 0
fi

new="${1:-}"
if ! [[ "$new" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  echo "Usage : $0 X.Y.Z   (ou --check)" >&2
  exit 2
fi

sed -i.bak "/^\[workspace.package\]/,/^\[/s/^version = \".*\"/version = \"$new\"/" Cargo.toml
sed -i.bak "s/versionName = \"[^\"]*\"/versionName = \"$new\"/" android/app/build.gradle.kts
sed -i.bak "s/MARKETING_VERSION: \"[^\"]*\"/MARKETING_VERSION: \"$new\"/" ios/project.yml
rm -f Cargo.toml.bak android/app/build.gradle.kts.bak ios/project.yml.bak

# Met à jour les versions des crates du workspace dans Cargo.lock, sans toucher aux dépendances.
cargo metadata --format-version 1 > /dev/null

"$0" --check
