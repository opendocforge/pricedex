#!/usr/bin/env bash
# Lance la version minifiée par-dessus celle des captures : elle seule va sur les téléphones, et la
# minification peut casser ce que la version de test fait très bien.
set -euo pipefail
PKG=fr.pepite.app
adb install -r "$1"
adb logcat -c
adb shell am start -W -n "$PKG/.MainActivity"
sleep 20
adb logcat -d > release.log
if grep -E "FATAL EXCEPTION|Invalid component registrar|Could not instantiate" -A15 release.log; then
  echo "::error::La version minifiée plante ou perd un composant"; exit 1
fi
adb shell pidof "$PKG" > /dev/null || { echo "::error::La version minifiée s'est fermée"; tail -60 release.log; exit 1; }
echo "✓ version minifiée lancée"
