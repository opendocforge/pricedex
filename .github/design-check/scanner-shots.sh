#!/usr/bin/env bash
# TEMPORAIRE : parcours du scanner photo dans l'émulateur (viseur, puis analyse d'une photo de la galerie).
set -uo pipefail
PKG=fr.pricedex.app
TAG="${1:-run}"
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
adb shell cmd locale set-app-locales "$PKG" --locales fr-FR || true
adb shell pm grant "$PKG" android.permission.CAMERA || true
# L'écran d'accueil d'Android se fige sous la charge de la caméra simulée : on le coupe pendant l'essai.
adb shell settings put global hide_error_dialogs 1 || true
HOME_PKG=$(adb shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME | tail -1 | cut -d/ -f1 | tr -d '\r')
echo "Accueil Android : $HOME_PKG"
[ -n "$HOME_PKG" ] && [ "$HOME_PKG" != "$PKG" ] && adb shell pm disable-user --user 0 "$HOME_PKG" || true
adb push demo.db /data/local/tmp/pricedex.db
adb shell "cat /data/local/tmp/pricedex.db | run-as $PKG sh -c 'mkdir -p files && cat > files/pricedex.db && echo ok > files/.catalog_v0111_dhash_merged && echo ok > files/.prices_v0111_applied'"
printf '<?xml version="1.0" encoding="utf-8" standalone="yes" ?>\n<map>\n    <boolean name="onboarding_done" value="true" />\n</map>\n' > prefs.xml
adb push prefs.xml /data/local/tmp/prefs.xml
adb shell "cat /data/local/tmp/prefs.xml | run-as $PKG sh -c 'mkdir -p shared_prefs && cat > shared_prefs/pricedex_prefs.xml'"

# Photo de test dans la galerie.
adb shell mkdir -p /sdcard/Pictures
adb push scene.jpg /sdcard/Pictures/carte-test.jpg
adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Pictures/carte-test.jpg > /dev/null 2>&1 || true
adb shell content call --uri content://media --method scan_volume --arg external_primary > /dev/null 2>&1 || true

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
    hit = (t in keys or c in keys) if mode == "exact" else any(k in c for k in keys)
    if hit:
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
        print((x1 + x2) // 2, (y1 + y2) // 2)
        break
PY
}
shot() { adb exec-out screencap -p > "shot-$TAG-$1.png"; echo "capture $1"; }
# Ferme les fenêtres « … isn't responding » de l'émulateur, qui masquent l'appli.
dismiss() {
  for i in 1 2 3; do
    P=$(find_node exact "Close app" "Fermer l'application" "Wait" "Attendre")
    [ -z "$P" ] && return 0
    echo "fenêtre système fermée"
    adb shell input tap $P
    sleep 2
  done
}

adb logcat -c || true
adb shell am start -W -n "$PKG/.MainActivity"
sleep 35
dismiss
POS=$(find_node exact "Scanner")
echo "Onglet Scanner : $POS"
adb shell input tap ${POS:-540 2200}
sleep 4
shot 1-viseur
sleep 3
shot 2-viseur
sleep 6
shot 3-viseur

dismiss
# Si une capture automatique a eu lieu, revenir au viseur.
for label in "Re-scanner" "Réessayer"; do
  P=$(find_node exact "$label"); [ -n "$P" ] && { echo "retour viseur ($label)"; adb shell input tap $P; sleep 3; }
done

dismiss
P=$(find_node exact "Galerie")
echo "Galerie : $P"
if [ -n "$P" ]; then
  adb shell input tap $P
  sleep 5
  dismiss
  shot 4-selecteur
  PH=$(find_node contains "Photo taken" "Photo prise" "carte-test" "Image")
  echo "Photo : $PH"
  [ -n "$PH" ] && adb shell input tap $PH
  sleep 2
  shot 5-analyse
  sleep 12
  dismiss
  shot 6-resultat
  adb shell input swipe 540 1900 540 1100 400
  sleep 2
  shot 7-resultat-bas
  W=$(find_node exact "Pas la bonne carte ?")
  [ -n "$W" ] && { adb shell input tap $W; sleep 3; shot 8-alternatives; }
fi

echo "=== Journal du scanner"
adb logcat -d | grep -iE "pricedex|mlkit|camerax|AndroidRuntime" | tail -60
echo "=== Plantages"
adb logcat -d -b crash | tail -40
if adb shell pidof "$PKG" > /dev/null; then echo "APP EN VIE"; else echo "APP ARRETEE"; exit 1; fi
