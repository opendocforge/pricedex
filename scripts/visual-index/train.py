#!/usr/bin/env python3
"""Réapprend l'index visuel du scanner (`crates/pricedex-vision/data/visual-index.bin`).

    pip install numpy scipy opencv-python-headless pillow requests
    python3 scripts/visual-index/train.py catalogue.db dossier-de-travail visual-index.bin

À refaire seulement pour changer la méthode : pour de nouvelles cartes, il suffit de
`cargo run --release -p pricedex-importer --bin pricedex-visualindex -- --catalog catalogue.db`.

1. miniatures 64 × 88 des cartes papier du catalogue (reprise possible, rythme modéré) ;
2. chaque carte est abîmée au hasard comme sur une vraie photo : mauvais cadrage, reflet, bande
   holo, doigt, ombre, couleurs, flou, bruit ;
3. analyse discriminante : les 64 directions qui séparent les cartes entre elles et bougent le
   moins quand la photo est mauvaise ;
4. fichier relu par `visual_index.rs` : en-tête, moyenne, projection, puis pour chaque carte
   l'empreinte de son identifiant et 64 octets.

Les miniatures appartiennent à leurs ayants droit : elles restent dans le dossier de travail et ne
doivent pas entrer dans le dépôt.
"""
import io
import json
import os
import queue
import sqlite3
import struct
import sys
import threading
import time
from multiprocessing import Pool

import cv2
import numpy as np
import requests
from PIL import Image
from scipy.linalg import eigh

cv2.setNumThreads(1)
W, H = 64, 88  # miniature
GRID_W, GRID_H = 16, 22
DIM = 64
CARDS, PHOTOS_PER_CARD = 16_000, 4


def download(catalog, work):
    db = sqlite3.connect(f"file:{catalog}?mode=ro", uri=True)
    rows = db.execute(
        "select c.id, c.image_url from cards c join sets s on s.id = c.set_id"
        " where c.image_url is not null and s.series not like '%Pokémon Pocket%' order by c.id"
    ).fetchall()
    index = os.path.join(work, "ids.json")
    ids = [r[0] for r in rows]
    if os.path.exists(index) and json.load(open(index)) != ids:
        sys.exit(f"{work} contient les miniatures d'un autre catalogue : choisir un autre dossier")
    json.dump(ids, open(index, "w"))
    path = os.path.join(work, "thumbs.u8")
    mode = "r+" if os.path.exists(path) else "w+"
    thumbs = np.memmap(path, np.uint8, mode, shape=(len(rows), H, W, 3))
    done = np.memmap(os.path.join(work, "done.u8"), np.uint8, mode, shape=(len(rows),))
    hosts = {}
    for i, (_, url) in enumerate(rows):
        if not done[i]:
            url = url.replace("/high.webp", "/low.webp").replace("_in_400x400", "_in_200x200")
            hosts.setdefault(url.split("/")[2], queue.Queue()).put((i, url))

    def worker(todo):
        session = requests.Session()
        while True:
            try:
                i, url = todo.get_nowait()
            except queue.Empty:
                return
            for attempt in range(3):
                try:
                    answer = session.get(url, timeout=20)
                    if answer.status_code == 200:
                        picture = Image.open(io.BytesIO(answer.content)).convert("RGB")
                        thumbs[i] = np.asarray(picture.resize((W, H), Image.LANCZOS))
                        done[i] = 1
                        break
                    if answer.status_code in (403, 404):
                        done[i] = 2
                        break
                except Exception:
                    pass
                time.sleep(1 + attempt)
            time.sleep(0.02)

    threads = [threading.Thread(target=worker, args=(q,), daemon=True) for q in hosts.values() for _ in range(6)]
    for t in threads:
        t.start()
    while any(t.is_alive() for t in threads):
        time.sleep(30)
        print(f"{int((done == 1).sum())}/{len(rows)} miniatures", flush=True)
    ok = np.where(np.asarray(done) == 1)[0]
    return [ids[i] for i in ok], np.asarray(thumbs)[ok]


def features(pictures):
    """Luminance et couleur moyennes par case, sans leur niveau moyen (mêmes calculs qu'en Rust)."""
    cells = pictures.reshape(len(pictures), GRID_H, H // GRID_H, GRID_W, W // GRID_W, 3)
    cells = cells.astype(np.float32).mean((2, 4))
    y = cells @ np.array([0.299, 0.587, 0.114], np.float32)
    planes = []
    for plane, weight in ((y, 1.0), (cells[..., 2] - y, 0.7), (cells[..., 0] - y, 0.7)):
        plane = plane.reshape(len(pictures), -1)
        planes.append((plane - plane.mean(1, keepdims=True)) * weight)
    out = np.concatenate(planes, 1)
    return out / (np.linalg.norm(out, axis=1, keepdims=True) + 1e-6)


def damaged(picture, rng):
    corners = np.float32([[0, 0], [W, 0], [W, H], [0, H]])
    spread = rng.choice([0.012, 0.03, 0.055], p=[0.4, 0.35, 0.25])
    moved = corners + rng.normal(0, spread * W, (4, 2)).astype(np.float32)
    if rng.random() < 0.35:  # contour pris sur la bordure imprimée ou la pochette
        centre = corners.mean(0)
        moved = (moved - centre) * (1 + rng.uniform(-0.09, 0.07)) + centre
    table = [float(v) for v in rng.uniform(0, 255, 3)]
    warp = cv2.getPerspectiveTransform(corners, moved.astype(np.float32))
    x = cv2.warpPerspective(picture, warp, (W, H), flags=cv2.INTER_LINEAR, borderValue=table).astype(np.float32)
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    if rng.random() < 0.6:  # reflet
        cx, cy, r = rng.uniform(0, W), rng.uniform(0, H), rng.uniform(0.15, 0.7) * W
        a = rng.uniform(0.15, 0.85) * np.clip(1 - ((xx - cx) ** 2 + (yy - cy) ** 2) / r**2, 0, 1)[..., None]
        x = x * (1 - a) + 255 * a
    if rng.random() < 0.3:  # bande holo
        t = rng.uniform(0, np.pi)
        near = np.abs(xx * np.cos(t) + yy * np.sin(t) - rng.uniform(0, 80)) < rng.uniform(1.5, 7)
        a = rng.uniform(0.1, 0.6) * near[..., None]
        x = x * (1 - a) + rng.uniform(120, 255, 3) * a
    if rng.random() < 0.3:  # doigt
        cx, cy = [
            (0, rng.uniform(20, H)),
            (W, rng.uniform(20, H)),
            (rng.uniform(0, W), H),
            (rng.uniform(0, W), H),
        ][rng.integers(4)]
        r = rng.uniform(5, 14)
        x[(xx - cx) ** 2 + (yy - cy) ** 2 < r * r] = [rng.uniform(130, 240), rng.uniform(80, 190), rng.uniform(50, 160)]
    t = rng.uniform(0, 2 * np.pi)
    shade = 1 - rng.uniform(0, 0.45) * np.clip((xx / W - 0.5) * np.cos(t) + (yy / H - 0.5) * np.sin(t) + 0.5, 0, 1)
    x = (x - 128) * rng.uniform(0.6, 1.25) + 128 + rng.uniform(-35, 30)
    x = x * rng.uniform(0.8, 1.2, 3) * shade[..., None]
    if rng.random() < 0.4:
        x = cv2.GaussianBlur(x, (0, 0), rng.uniform(0.4, 1.6))
    x += rng.normal(0, rng.uniform(0, 6), x.shape)
    return np.clip(255 * np.clip(x / 255, 0, 1) ** rng.uniform(0.75, 1.35), 0, 255).astype(np.uint8)


def damaged_features(job):
    pictures, seed = job
    rng = np.random.default_rng(seed)
    return features(np.stack([damaged(p, rng) for p in pictures for _ in range(PHOTOS_PER_CARD)]))


def learn(pictures):
    chosen = np.random.default_rng(5).permutation(len(pictures))[:CARDS]
    jobs = [(pictures[chosen[k : k + 500]], k) for k in range(0, len(chosen), 500)]
    with Pool() as pool:
        photos = np.concatenate(pool.map(damaged_features, jobs))
    return discriminate(features(pictures[chosen]), photos, PHOTOS_PER_CARD)


def discriminate(clean, photos, photos_each):
    """Directions qui séparent les images nettes et bougent le moins d'une photo à l'autre."""
    clean = clean.astype(np.float64)
    noise = photos.astype(np.float64) - np.repeat(clean, photos_each, 0)
    within = noise.T @ noise / len(noise)
    mean = clean.mean(0)
    between = (clean - mean).T @ (clean - mean) / len(clean)
    within += np.eye(len(within)) * 0.003 * np.trace(within) / len(within)
    size = len(between)
    values, vectors = eigh(between, within, subset_by_index=[size - DIM, size - 1])
    values, vectors = values[::-1], vectors[:, ::-1]
    return mean.astype(np.float32), (vectors * np.sqrt(values / (values + 1))).astype(np.float32)


def id_key(card_id):
    h = 0xCBF29CE484222325
    for byte in card_id.encode():
        h = ((h ^ byte) * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    return h


def write(path, ids, pictures, mean, projection):
    rows = (features(pictures) - mean) @ projection
    rows /= np.linalg.norm(rows, axis=1, keepdims=True) + 1e-9
    rows = np.clip(np.round(rows * 127 / 0.6), -127, 127).astype(np.int8)
    keys = np.array([id_key(i) for i in ids], np.uint64)
    order = np.argsort(keys)
    scales = np.abs(projection).max(0) / 32767
    with open(path, "wb") as out:
        out.write(b"PVI1" + struct.pack("<HHHHI", GRID_W, GRID_H, DIM, 0, len(ids)))
        out.write(mean.astype("<f4").tobytes())
        out.write(scales.astype("<f4").tobytes())
        out.write(np.round(projection / scales).astype("<i2").tobytes())
        out.write(keys[order].astype("<u8").tobytes())
        out.write(rows[order].tobytes())
    print(f"{path} : {len(ids)} images, {os.path.getsize(path)} octets")


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    catalog, work, target = sys.argv[1:]
    os.makedirs(work, exist_ok=True)
    ids, pictures = download(catalog, work)
    mean, projection = learn(pictures)
    write(target, ids, pictures, mean, projection)
