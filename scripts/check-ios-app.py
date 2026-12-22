#!/usr/bin/env python3
"""Vérifie une app iOS construite pour l'iPhone avant l'envoi à l'App Store.

- construite avec le SDK iOS 26 ou plus récent (exigé depuis le 28 avril 2026) ;
- manifeste de confidentialité présent dans l'app et dans chaque extension ;
- chaque API « à justifier » utilisée par le binaire est déclarée dans ce manifeste.

    scripts/check-ios-app.py chemin/vers/PriceDex.app
"""
import plistlib
import re
import subprocess
import sys
from pathlib import Path

# https://developer.apple.com/documentation/bundleresources/describing-use-of-required-reason-api
REQUIRED = {
    "FileTimestamp": r"_(stat|fstat|lstat|fstatat|getattrlist|fgetattrlist|getattrlistat|getattrlistbulk)(\$\w+)*",
    "SystemBootTime": r"_mach_absolute_time",
    "DiskSpace": r"_(statfs|statvfs|fstatfs|fstatvfs)(\$\w+)*",
    "UserDefaults": r"_OBJC_CLASS_\$_NSUserDefaults",
}


def check(bundle: Path) -> list[str]:
    errors = []
    info = plistlib.loads((bundle / "Info.plist").read_bytes())
    sdk = info.get("DTSDKName", "?")
    if int(re.sub(r"\D", " ", sdk).split()[0] if re.search(r"\d", sdk) else 0) < 26:
        errors.append(f"{bundle.name} : SDK {sdk}, il faut iOS 26 ou plus")
    manifest = bundle / "PrivacyInfo.xcprivacy"
    declared = set()
    if manifest.exists():
        for api in plistlib.loads(manifest.read_bytes()).get("NSPrivacyAccessedAPITypes", []):
            declared.add(api["NSPrivacyAccessedAPIType"].removeprefix("NSPrivacyAccessedAPICategory"))
    else:
        errors.append(f"{bundle.name} : PrivacyInfo.xcprivacy absent")
    symbols = subprocess.run(["nm", "-u", str(bundle / info["CFBundleExecutable"])],
                             capture_output=True, text=True, check=True).stdout.split()
    for category, pattern in REQUIRED.items():
        found = sorted({s for s in symbols if re.fullmatch(pattern, s)})
        if found and category not in declared:
            errors.append(f"{bundle.name} : {category} non déclaré alors que le binaire utilise {', '.join(found)}")
        print(f"{bundle.name} · {category} : {', '.join(found) or 'non utilisé'}"
              f"{'' if category in declared else ' (non déclaré)'}")
    print(f"{bundle.name} · SDK {sdk}")
    return errors


def main() -> int:
    app = Path(sys.argv[1])
    errors = check(app)
    for extension in sorted((app / "PlugIns").glob("*.appex")):
        errors += check(extension)
    for error in errors:
        print("✗", error)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
