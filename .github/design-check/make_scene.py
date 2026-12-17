# TEMPORAIRE : fabrique une photo de test (carte inclinée posée sur une table) pour le scanner.
# Usage : python3 make_scene.py <carte.webp> <scene.jpg> <poster.png>
import random, sys
from PIL import Image, ImageDraw, ImageFilter

random.seed(7)
card = Image.open(sys.argv[1]).convert("RGBA")
W, H = 1200, 1600
bg = Image.new("RGB", (W, H), (122, 86, 58))
d = ImageDraw.Draw(bg)
for y in range(0, H, 3):  # veinage de bois
    t = random.randint(-14, 14)
    d.line([(0, y), (W, y + random.randint(-6, 6))], fill=(122 + t, 86 + t // 2, 58 + t // 3), width=3)
bg = bg.filter(ImageFilter.GaussianBlur(1.2))
cw = 640
card = card.resize((cw, round(cw * 88 / 63)), Image.LANCZOS)
rot = card.rotate(8, expand=True, resample=Image.BICUBIC)
shadow = Image.new("RGBA", rot.size, (0, 0, 0, 0))
shadow.paste((0, 0, 0, 110), mask=rot.split()[3])
shadow = shadow.filter(ImageFilter.GaussianBlur(14))
x, y = (W - rot.width) // 2 + 30, (H - rot.height) // 2 - 20
bg.paste(shadow, (x + 14, y + 18), shadow)
bg.paste(rot, (x, y), rot)
bg.save(sys.argv[2], quality=90)
bg.resize((800, 1067)).save(sys.argv[3])
print("scène", bg.size, "carte", rot.size)
