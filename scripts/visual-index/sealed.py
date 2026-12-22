#!/usr/bin/env python3
"""Réapprend l'index visuel des produits scellés (`crates/pricedex-vision/data/sealed-index.bin`).

    python3 scripts/visual-index/sealed.py catalogue.db dossier-de-travail sealed-index.bin

Même méthode et même format que `train.py` pour les cartes. Deux différences : l'image du
catalogue montre le produit sur fond blanc, qu'il faut détourer, et les produits n'ont pas tous la
même forme : chacun est étiré aux dimensions de la vue. Les cartons de revente (« case ») sont
laissés de côté : ils se ressemblent tous et ne se scannent pas.

À relancer quand le catalogue gagne des produits. Les images appartiennent à leurs ayants droit :
elles restent dans le dossier de travail et ne doivent pas entrer dans le dépôt.
"""
import os
import sqlite3
import sys
import time
from concurrent.futures import ThreadPoolExecutor
from multiprocessing import Pool

import cv2
import numpy as np
import requests

from train import H, W, damaged, discriminate, features, write

PHOTOS_EACH = 10
BACKGROUND = 128


def download(catalog, work):
    db = sqlite3.connect(f"file:{catalog}?mode=ro", uri=True)
    ids = [r[0] for r in db.execute("select id from sealed_products where category != 'case' order by id")]
    session = requests.Session()

    def fetch(product):
        number = product.rsplit("-", 1)[-1]
        path = os.path.join(work, number + ".jpg")
        if number.isdigit() and not os.path.exists(path):
            answer = session.get(f"https://tcgplayer-cdn.tcgplayer.com/product/{number}_in_400x400.jpg", timeout=20)
            if answer.status_code == 200:
                with open(path, "wb") as out:
                    out.write(answer.content)
            time.sleep(0.05)
        return product, path

    with ThreadPoolExecutor(5) as pool:
        return [(product, path) for product, path in pool.map(fetch, ids) if os.path.exists(path)]


def cut_out(path):
    """Produit sans son fond blanc, étiré aux dimensions de la vue, et son masque."""
    picture = cv2.imread(path)
    if picture is None:
        return None
    h, w = picture.shape[:2]
    outside = np.zeros((h + 2, w + 2), np.uint8)
    flags = 4 | cv2.FLOODFILL_FIXED_RANGE | cv2.FLOODFILL_MASK_ONLY | (255 << 8)
    for x in (0, w // 2, w - 1):
        for y in (0, h // 2, h - 1):
            on_edge = x in (0, w - 1) or y in (0, h - 1)
            if on_edge and picture[y, x].min() > 235 and not outside[y + 1, x + 1]:
                cv2.floodFill(picture, outside, (x, y), 0, (6,) * 3, (6,) * 3, flags)
    product = cv2.morphologyEx((outside[1:-1, 1:-1] == 0).astype(np.uint8), cv2.MORPH_OPEN, np.ones((3, 3)))
    ys, xs = np.where(product)
    if len(xs) < 800:
        return None
    box = np.s_[ys.min() : ys.max() + 1, xs.min() : xs.max() + 1]
    picture = cv2.resize(cv2.cvtColor(picture[box], cv2.COLOR_BGR2RGB), (W, H), interpolation=cv2.INTER_AREA)
    mask = cv2.resize(product[box] * 255, (W, H), interpolation=cv2.INTER_AREA)
    return picture, mask


def laid_on(product, colour):
    picture, mask = product
    a = mask[..., None] / 255
    return (picture * a + np.asarray(colour) * (1 - a)).astype(np.uint8)


def photographed(job):
    products, seed = job
    rng = np.random.default_rng(seed)
    return features(np.stack([damaged(laid_on(p, rng.uniform(0, 255, 3)), rng) for p in products for _ in range(PHOTOS_EACH)]))


if __name__ == "__main__":
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    catalog, work, target = sys.argv[1:]
    os.makedirs(work, exist_ok=True)
    found = download(catalog, work)
    with Pool() as pool:
        cut = pool.map(cut_out, [path for _, path in found], 50)
        kept = [(product, c) for (product, _), c in zip(found, cut) if c]
        products = [c for _, c in kept]
        photos = np.concatenate(pool.map(photographed, [(products[k : k + 200], k) for k in range(0, len(products), 200)]))
    pictures = np.stack([laid_on(p, (BACKGROUND,) * 3) for p in products])
    mean, projection = discriminate(features(pictures), photos, PHOTOS_EACH)
    write(target, [product for product, _ in kept], pictures, mean, projection)
