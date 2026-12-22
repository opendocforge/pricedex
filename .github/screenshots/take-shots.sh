#!/usr/bin/env bash
# Captures des écrans principaux de Pépite dans l'émulateur, pour les fiches des stores.
# Lancé par .github/workflows/screenshots.yml, depuis la racine du dépôt, une fois l'émulateur
# démarré. Il faut : l'APK debug, demo.db (collection de démonstration) et demo-cards.txt.
#
# Usage : take-shots.sh <locale> <dossier de sortie>     (ex. fr-FR shots/fr-FR)
set -uo pipefail
LOCALE="$1"
OUT="$2"
PKG=fr.pepite.app
mkdir -p "$OUT"

case "$LOCALE" in
  fr*) T_COLLECTION="Collection"; T_TRENDS="Tendances"; T_MORE="Plus" ;;
  *)   T_COLLECTION="Collection"; T_TRENDS="Trends";    T_MORE="More" ;;
esac

find_node() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb pull /sdcard/ui.xml ui.xml > /dev/null 2>&1
  python3 - "$@" <<'PY'
import re, sys, xml.etree.ElementTree as ET
try:
    root = ET.parse("ui.xml").getroot()
except Exception:
    sys.exit(0)
mode, keys = sys.argv[1], sys.argv[2:]
for n in root.iter("node"):
    t, c = n.get("text") or "", n.get("content-desc") or ""
    if mode == "exact":
        hit = t in keys or c in keys
    elif mode == "card":  # « Victini », « Victini ×2 », « Victini, 012/086 », mais pas « Victinidé »
        hit = any(s == k or (s.startswith(k) and not s[len(k)].isalnum()) for s in (t, c) if s for k in keys if k)
    else:
        hit = any(k in t or k in c for k in keys)
    if hit:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
}
shot() { adb exec-out screencap -p > "$OUT/$1.png"; echo "capture $LOCALE/$1"; }
tap() {
  local P
  P=$(find_node "$@")
  echo "tap $1 ${2} -> ${P:-introuvable}"
  [ -n "$P" ] && adb shell input tap $P
  [ -n "$P" ]
}
dismiss() {
  for _ in 1 2 3; do
    P=$(find_node exact "Close app" "Fermer l'application" "Wait" "Attendre")
    [ -z "$P" ] && return 0
    adb shell input tap $P
    sleep 2
  done
}
install_state() {  # <thème sombre : true/false> <style : bourse, vitrine ou classeur>
  adb shell am force-stop "$PKG"
  # Journal SQLite (-wal, -shm) du passage précédent effacé : gardé à côté d'une base remplacée,
  # il la rend illisible (« database disk image is malformed »).
  adb shell "cat /data/local/tmp/pricedex.db | run-as $PKG sh -c 'mkdir -p files && rm -f files/pricedex.db-wal files/pricedex.db-shm files/pricedex.db-journal && cat > files/pricedex.db && echo ok > files/.catalog_v0111_dhash_merged && echo ok > files/.prices_v0111_applied'"
  # « Premiers pas » masqué : les cartes de la collection montent dans le premier écran.
  printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="onboarding_done" value="true" />\n    <boolean name="first_steps_hidden" value="true" />\n    <boolean name="theme_dark" value="%s" />\n    <string name="app_style">%s</string>\n</map>\n' "$1" "$2" > prefs.xml
  adb push prefs.xml /data/local/tmp/prefs.xml > /dev/null
  adb shell "cat /data/local/tmp/prefs.xml | run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/pricedex_prefs.xml'"
  adb shell am start -W -n "$PKG/.MainActivity" > /dev/null
  sleep 25
  dismiss
  # L'app n'a pas planté mais affiche une erreur de démarrage : rien à capturer.
  if [ -n "$(find_node contains "Startup error" "Erreur au démarrage")" ]; then
    echo "ERREUR AU DÉMARRAGE ($LOCALE)"
    shot erreur-demarrage
    exit 1
  fi
}

adb shell cmd locale set-app-locales "$PKG" --locales "$LOCALE" || true
adb push demo.db /data/local/tmp/pricedex.db > /dev/null

mapfile -t NAMES < demo-cards.txt
# La première carte visible sur l'accueil de chaque style. Le nom affiché est celui de la langue de
# l'exemplaire, pas de l'interface : le fichier donne les deux. Un défilement si besoin.
open_first() { tap card "${NAMES[@]}" || { adb shell input swipe 540 1500 540 700 400; sleep 2; tap card "${NAMES[@]}"; }; }

install_state false bourse
# Tout premier lancement, plus lent : les cotes du jour doivent être arrivées avant la capture.
sleep 25
shot 01-accueil
# La fiche défile par la marge gauche, à côté de la carte.
open_first && { sleep 6; shot 02-fiche; for _ in 1 2; do adb shell input swipe 60 1500 60 500 400; sleep 1; done; sleep 2; shot 03-fiche-courbe; adb shell input keyevent 4; sleep 2; }
tap exact "$T_COLLECTION" && { sleep 5; dismiss; shot 04-collection; }
tap exact "$T_TRENDS" && { sleep 5; dismiss; shot 05-tendances; }
tap exact "$T_MORE" && { sleep 3; shot 06-plus; }

install_state true bourse
shot 07-accueil-sombre

# Les deux autres styles, au choix dans « Apparence ».
N=8
for STYLE in vitrine classeur; do
  install_state false "$STYLE"
  shot "$(printf %02d $N)-$STYLE-accueil"
  open_first && { sleep 6; shot "$(printf %02d $((N + 1)))-$STYLE-fiche"; adb shell input keyevent 4; sleep 2; }
  tap exact "$T_COLLECTION" && { sleep 5; dismiss; shot "$(printf %02d $((N + 2)))-$STYLE-collection"; }
  N=$((N + 3))
done

echo "=== Plantages ($LOCALE)"
adb logcat -d -b crash | tail -40
if adb shell pidof "$PKG" > /dev/null; then echo "APP EN VIE"; else echo "APP ARRÊTÉE"; exit 1; fi
