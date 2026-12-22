#!/usr/bin/env python3
"""Vérifie qu'un APK minifié garde les classes qu'Android et ses bibliothèques créent par leur nom.

La minification peut les retirer sans qu'aucun test ne le voie : l'app se lance, puis le scanner, les
alertes ou la base ne marchent plus. Usage : scripts/check-minified.py <app-release.apk>
"""
import os
import pathlib
import re
import subprocess
import sys
import tempfile
import zipfile

# Créées par leur nom sans être dans le manifeste.
ALSO = ["androidx.work.impl.WorkDatabase_Impl"]
EMPTY = "()V"
WORKER = "(Landroid/content/Context;Landroidx/work/WorkerParameters;)V"


def build_tools() -> pathlib.Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or ""
    found = sorted(pathlib.Path(sdk, "build-tools").glob("*/dexdump"), key=lambda p: [int(n) for n in re.findall(r"\d+", p.parent.name)])
    if not found:
        sys.exit("dexdump introuvable : ANDROID_HOME doit pointer vers le SDK Android")
    return found[-1].parent


def constructors(tools: pathlib.Path, apk: str) -> dict[str, set[str]]:
    """Constructeurs de chaque classe, d'après les fichiers .dex."""
    out: dict[str, set[str]] = {}
    with tempfile.TemporaryDirectory() as folder, zipfile.ZipFile(apk) as archive:
        for entry in archive.namelist():
            if not re.fullmatch(r"classes\d*\.dex", entry):
                continue
            dump = subprocess.run([tools / "dexdump", archive.extract(entry, folder)], capture_output=True, check=True)
            cls = name = ""
            for line in dump.stdout.decode(errors="replace").splitlines():
                if m := re.match(r"\s+Class descriptor\s+: 'L(.*);'", line):
                    cls = m[1].replace("/", ".")
                    out[cls] = set()
                elif m := re.match(r"\s+name\s+: '(.*)'", line):
                    name = m[1]
                elif (m := re.match(r"\s+type\s+: '(.*)'", line)) and name == "<init>":
                    out[cls].add(m[1])
    return out


def main() -> None:
    apk = sys.argv[1]
    tools = build_tools()
    manifest = subprocess.run(
        [tools / "aapt2", "dump", "xmltree", "--file", "AndroidManifest.xml", apk], capture_output=True, check=True, text=True
    ).stdout
    wanted = {name: EMPTY for name in ALSO}
    element = ""
    for line in manifest.splitlines():
        if m := re.match(r"\s*E: ([\w-]+)", line):
            element = m[1]
        elif m := re.search(r':name\(0x01010003\)="([^"]+)"', line):
            if element in ("application", "activity", "service", "receiver", "provider"):
                wanted[m[1]] = EMPTY
            elif m[1].startswith("com.google.firebase.components:"):
                wanted[m[1].split(":")[1]] = EMPTY
    found = constructors(tools, apk)
    wanted |= {name: WORKER for name in found if name.startswith("fr.pepite.") and name.endswith("Worker")}
    lost = [name for name, signature in sorted(wanted.items()) if signature not in found.get(name, set())]
    for name in lost:
        print(f"✗ {name} : {'sans son constructeur' if name in found else 'absente'}")
    if lost:
        sys.exit("La minification a retiré des classes créées par leur nom : voir android/app/proguard-rules.pro")
    if len(wanted) < 10:
        sys.exit(f"Seulement {len(wanted)} classes à vérifier : le manifeste n'a pas été lu comme prévu")
    print(f"✓ {len(wanted)} classes créées par leur nom, toutes gardées")


if __name__ == "__main__":
    main()
