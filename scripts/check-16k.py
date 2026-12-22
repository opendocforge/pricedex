#!/usr/bin/env python3
"""Vérifie qu'un APK ou un AAB fonctionne sur les téléphones à pages mémoire de 16 Ko.

Pour chaque bibliothèque native 64 bits : segments LOAD alignés sur 16 Ko au moins, et, dans un
APK où elle n'est pas compressée, position dans l'archive elle aussi multiple de 16 Ko.

    scripts/check-16k.py app-release.apk [app-release.aab ...]
"""
import struct
import sys
import zipfile

PAGE = 16 * 1024
PT_LOAD = 1


def load_alignments(elf: bytes) -> list[int]:
    if elf[:4] != b"\x7fELF" or elf[4] != 2:
        raise ValueError("pas un ELF 64 bits")
    phoff = struct.unpack_from("<Q", elf, 32)[0]
    size, count = struct.unpack_from("<HH", elf, 54)
    out = []
    for i in range(count):
        at = phoff + i * size
        if struct.unpack_from("<I", elf, at)[0] == PT_LOAD:
            out.append(struct.unpack_from("<Q", elf, at + 48)[0])
    return out


def data_offset(archive, info) -> int:
    archive.seek(info.header_offset + 26)
    name, extra = struct.unpack("<HH", archive.read(4))
    return info.header_offset + 30 + name + extra


def check(path: str) -> bool:
    ok, seen = True, 0
    with zipfile.ZipFile(path) as z, open(path, "rb") as raw:
        for info in z.infolist():
            if not info.filename.endswith(".so"):
                continue
            if "/arm64-v8a/" not in info.filename and "/x86_64/" not in info.filename:
                continue
            seen += 1
            align = min(load_alignments(z.read(info)))
            problems = []
            if align < PAGE:
                problems.append(f"segments alignés sur {align // 1024} Ko")
            if path.endswith(".apk") and info.compress_type == zipfile.ZIP_STORED:
                if data_offset(raw, info) % PAGE:
                    problems.append("mal placée dans l'archive")
            print(f"{'✗' if problems else '✓'} {info.filename} {', '.join(problems)}".rstrip())
            ok = ok and not problems
    if not seen:
        print(f"✗ {path} : aucune bibliothèque native 64 bits")
    return ok and seen > 0


if __name__ == "__main__":
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    results = [check(p) for p in sys.argv[1:]]
    sys.exit(0 if all(results) else 1)
