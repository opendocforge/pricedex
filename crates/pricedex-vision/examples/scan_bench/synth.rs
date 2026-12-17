//! Fabrique des « photos de téléphone » à partir d'images officielles de cartes, avec la
//! position exacte de la carte comme vérité terrain : fond texturé, perspective, main,
//! pochette ou toploader, reflet, ombre, flou, bruit et compression JPEG.

use image::{imageops, DynamicImage, Rgb, RgbImage, RgbaImage};

pub struct Rng(u64);

impl Rng {
    pub fn new(seed: u64) -> Self {
        Self(seed.wrapping_mul(0x9E37_79B9_7F4A_7C15) | 1)
    }
    pub fn next_u64(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        x.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }
    pub fn f(&mut self) -> f32 {
        (self.next_u64() >> 40) as f32 / (1u64 << 24) as f32
    }
    pub fn range(&mut self, a: f32, b: f32) -> f32 {
        a + (b - a) * self.f()
    }
    pub fn chance(&mut self, p: f32) -> bool {
        self.f() < p
    }
    pub fn pick<'a, T>(&mut self, v: &'a [T]) -> &'a T {
        &v[(self.next_u64() % v.len() as u64) as usize]
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Holder {
    None,
    Sleeve,
    Toploader,
}

#[derive(Debug, Clone)]
pub struct SceneInfo {
    pub holder: Holder,
    pub hand: bool,
    pub distractor: bool,
    /// Largeur de la carte / largeur de la photo.
    pub card_frac: f32,
}

pub struct Scene {
    pub photo: RgbImage,
    /// Coins vrais de la carte : haut-gauche, haut-droit, bas-droit, bas-gauche.
    pub quad: [(f32, f32); 4],
    pub info: SceneInfo,
}

const CARD_W_MM: f32 = 63.0;
const CARD_H_MM: f32 = 88.0;

/// Homographie 3×3 (h22 = 1) qui envoie le rectangle `src` (4 points) sur `dst`.
fn homography(src: &[(f32, f32); 4], dst: &[(f32, f32); 4]) -> [f64; 9] {
    let mut a = [[0f64; 9]; 8];
    for i in 0..4 {
        let (x, y) = (src[i].0 as f64, src[i].1 as f64);
        let (u, v) = (dst[i].0 as f64, dst[i].1 as f64);
        a[2 * i] = [x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u];
        a[2 * i + 1] = [0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v];
    }
    for col in 0..8 {
        let mut piv = col;
        for r in col + 1..8 {
            if a[r][col].abs() > a[piv][col].abs() {
                piv = r;
            }
        }
        a.swap(col, piv);
        let d = a[col][col];
        for k in col..9 {
            a[col][k] /= d;
        }
        for r in 0..8 {
            if r != col {
                let f = a[r][col];
                for k in col..9 {
                    a[r][k] -= f * a[col][k];
                }
            }
        }
    }
    [a[0][8], a[1][8], a[2][8], a[3][8], a[4][8], a[5][8], a[6][8], a[7][8], 1.0]
}

fn apply(h: &[f64; 9], p: (f32, f32)) -> (f32, f32) {
    let (x, y) = (p.0 as f64, p.1 as f64);
    let d = h[6] * x + h[7] * y + h[8];
    (((h[0] * x + h[1] * y + h[2]) / d) as f32, ((h[3] * x + h[4] * y + h[5]) / d) as f32)
}

fn invert(h: &[f64; 9]) -> [f64; 9] {
    let [a, b, c, d, e, f, g, hh, i] = *h;
    let det = a * (e * i - f * hh) - b * (d * i - f * g) + c * (d * hh - e * g);
    [
        (e * i - f * hh) / det,
        (c * hh - b * i) / det,
        (b * f - c * e) / det,
        (f * g - d * i) / det,
        (a * i - c * g) / det,
        (c * d - a * f) / det,
        (d * hh - e * g) / det,
        (b * g - a * hh) / det,
        (a * e - b * d) / det,
    ]
}

// ---------------------------------------------------------------------------------------------
// Fonds

fn value_noise(w: u32, h: u32, cell: f32, rng: &mut Rng) -> Vec<f32> {
    let gw = (w as f32 / cell).ceil() as usize + 2;
    let gh = (h as f32 / cell).ceil() as usize + 2;
    let grid: Vec<f32> = (0..gw * gh).map(|_| rng.f()).collect();
    let mut out = vec![0f32; (w * h) as usize];
    for y in 0..h {
        for x in 0..w {
            let fx = x as f32 / cell;
            let fy = y as f32 / cell;
            let (x0, y0) = (fx.floor() as usize, fy.floor() as usize);
            let (tx, ty) = (fx - x0 as f32, fy - y0 as f32);
            let sx = tx * tx * (3.0 - 2.0 * tx);
            let sy = ty * ty * (3.0 - 2.0 * ty);
            let g = |i: usize, j: usize| grid[j * gw + i];
            let a = g(x0, y0) + (g(x0 + 1, y0) - g(x0, y0)) * sx;
            let b = g(x0, y0 + 1) + (g(x0 + 1, y0 + 1) - g(x0, y0 + 1)) * sx;
            out[(y * w + x) as usize] = a + (b - a) * sy;
        }
    }
    out
}

fn background(w: u32, h: u32, rng: &mut Rng) -> RgbImage {
    let kind = *rng.pick(&["bois", "tissu", "tapis", "clair", "sombre", "bureau"]);
    let mut img = RgbImage::new(w, h);
    match kind {
        "bois" => {
            let base = *rng.pick(&[[150f32, 105.0, 65.0], [190.0, 150.0, 105.0], [95.0, 62.0, 40.0]]);
            let n = value_noise(w, h, 90.0, rng);
            let freq = rng.range(0.03, 0.08);
            let ang = rng.range(-0.3, 0.3);
            for y in 0..h {
                for x in 0..w {
                    let u = x as f32 * ang.cos() + y as f32 * ang.sin();
                    let grain = ((u * freq + n[(y * w + x) as usize] * 9.0).sin() * 0.5 + 0.5) * 0.25 + 0.85;
                    img.put_pixel(x, y, Rgb(base.map(|c| (c * grain).clamp(0.0, 255.0) as u8)));
                }
            }
        }
        "tissu" | "tapis" => {
            let c1 = [rng.range(20.0, 230.0), rng.range(20.0, 230.0), rng.range(20.0, 230.0)];
            let c2 = [rng.range(20.0, 230.0), rng.range(20.0, 230.0), rng.range(20.0, 230.0)];
            let n1 = value_noise(w, h, if kind == "tissu" { 6.0 } else { 140.0 }, rng);
            let n2 = value_noise(w, h, 35.0, rng);
            for y in 0..h {
                for x in 0..w {
                    let i = (y * w + x) as usize;
                    let t = (n1[i] * 0.7 + n2[i] * 0.3).clamp(0.0, 1.0);
                    let px = [0, 1, 2].map(|k| (c1[k] + (c2[k] - c1[k]) * t) as u8);
                    img.put_pixel(x, y, Rgb(px));
                }
            }
        }
        "bureau" => {
            let base = [rng.range(150.0, 235.0); 3];
            for p in img.pixels_mut() {
                *p = Rgb(base.map(|c| c as u8));
            }
            for _ in 0..rng.range(4.0, 10.0) as usize {
                let col = Rgb([rng.range(0.0, 255.0) as u8, rng.range(0.0, 255.0) as u8, rng.range(0.0, 255.0) as u8]);
                let (x0, y0) = (rng.range(-0.2, 1.0) * w as f32, rng.range(-0.2, 1.0) * h as f32);
                let (rw, rh) = (rng.range(0.1, 0.5) * w as f32, rng.range(0.05, 0.4) * h as f32);
                for y in y0.max(0.0) as u32..((y0 + rh) as u32).min(h) {
                    for x in x0.max(0.0) as u32..((x0 + rw) as u32).min(w) {
                        img.put_pixel(x, y, col);
                    }
                }
            }
        }
        _ => {
            let v = if kind == "clair" { rng.range(185.0, 245.0) } else { rng.range(10.0, 60.0) };
            let n = value_noise(w, h, 60.0, rng);
            for y in 0..h {
                for x in 0..w {
                    let t = v + (n[(y * w + x) as usize] - 0.5) * 18.0;
                    let c = t.clamp(0.0, 255.0) as u8;
                    img.put_pixel(x, y, Rgb([c, c, c.saturating_sub(4)]));
                }
            }
        }
    }
    img
}

// ---------------------------------------------------------------------------------------------
// Dessin

fn blend(dst: &mut Rgb<u8>, src: [f32; 3], a: f32) {
    for k in 0..3 {
        dst.0[k] = (dst.0[k] as f32 * (1.0 - a) + src[k] * a).clamp(0.0, 255.0) as u8;
    }
}

/// Dessine une image de carte (RGBA) sur `quad` par homographie inverse, coins arrondis.
fn draw_card(img: &mut RgbImage, card: &RgbaImage, quad: &[(f32, f32); 4], opacity: f32) {
    let (cw, ch) = (card.width() as f32, card.height() as f32);
    let src = [(0.0, 0.0), (cw, 0.0), (cw, ch), (0.0, ch)];
    let inv = invert(&homography(&src, quad));
    let radius = cw * 3.0 / CARD_W_MM;
    let (minx, maxx) = quad.iter().fold((f32::MAX, f32::MIN), |a, p| (a.0.min(p.0), a.1.max(p.0)));
    let (miny, maxy) = quad.iter().fold((f32::MAX, f32::MIN), |a, p| (a.0.min(p.1), a.1.max(p.1)));
    for y in (miny.floor().max(0.0) as u32)..(maxy.ceil().min(img.height() as f32 - 1.0) as u32) {
        for x in (minx.floor().max(0.0) as u32)..(maxx.ceil().min(img.width() as f32 - 1.0) as u32) {
            // Couverture approchée par 4 sous-échantillons.
            let mut acc = [0f32; 3];
            let mut cov = 0f32;
            for (ox, oy) in [(0.25, 0.25), (0.75, 0.25), (0.25, 0.75), (0.75, 0.75)] {
                let (u, v) = apply(&inv, (x as f32 + ox, y as f32 + oy));
                if u < 0.0 || v < 0.0 || u >= cw || v >= ch {
                    continue;
                }
                // Coins arrondis.
                let cx = u.clamp(radius, cw - radius);
                let cy = v.clamp(radius, ch - radius);
                if (u - cx).powi(2) + (v - cy).powi(2) > radius * radius {
                    continue;
                }
                let p = sample(card, u, v);
                let a = p[3] / 255.0;
                for k in 0..3 {
                    acc[k] += p[k] * a;
                }
                cov += a;
            }
            if cov > 0.0 {
                let col = acc.map(|c| c / cov);
                blend(img.get_pixel_mut(x, y), col, opacity * cov / 4.0);
            }
        }
    }
}

fn sample(img: &RgbaImage, u: f32, v: f32) -> [f32; 4] {
    let x = (u - 0.5).clamp(0.0, img.width() as f32 - 1.001);
    let y = (v - 0.5).clamp(0.0, img.height() as f32 - 1.001);
    let (x0, y0) = (x.floor() as u32, y.floor() as u32);
    let (tx, ty) = (x - x0 as f32, y - y0 as f32);
    let p = |xx: u32, yy: u32| img.get_pixel(xx.min(img.width() - 1), yy.min(img.height() - 1)).0;
    let (a, b, c, d) = (p(x0, y0), p(x0 + 1, y0), p(x0, y0 + 1), p(x0 + 1, y0 + 1));
    let mut out = [0f32; 4];
    for k in 0..4 {
        let top = a[k] as f32 * (1.0 - tx) + b[k] as f32 * tx;
        let bot = c[k] as f32 * (1.0 - tx) + d[k] as f32 * tx;
        out[k] = top * (1.0 - ty) + bot * ty;
    }
    out
}

fn fill_quad(img: &mut RgbImage, q: &[(f32, f32); 4], col: [f32; 3], alpha: f32) {
    let (minx, maxx) = q.iter().fold((f32::MAX, f32::MIN), |a, p| (a.0.min(p.0), a.1.max(p.0)));
    let (miny, maxy) = q.iter().fold((f32::MAX, f32::MIN), |a, p| (a.0.min(p.1), a.1.max(p.1)));
    for y in (miny.max(0.0) as u32)..(maxy.min(img.height() as f32 - 1.0) as u32) {
        for x in (minx.max(0.0) as u32)..(maxx.min(img.width() as f32 - 1.0) as u32) {
            if inside(q, (x as f32 + 0.5, y as f32 + 0.5)) {
                blend(img.get_pixel_mut(x, y), col, alpha);
            }
        }
    }
}

fn inside(q: &[(f32, f32); 4], p: (f32, f32)) -> bool {
    let mut s = 0f32;
    for i in 0..4 {
        let a = q[i];
        let b = q[(i + 1) % 4];
        let c = (b.0 - a.0) * (p.1 - a.1) - (b.1 - a.1) * (p.0 - a.0);
        if s == 0.0 {
            s = c.signum();
        } else if c.signum() != s {
            return false;
        }
    }
    true
}

fn stroke_quad(img: &mut RgbImage, q: &[(f32, f32); 4], col: [f32; 3], width: f32, alpha: f32) {
    for i in 0..4 {
        capsule(img, q[i], q[(i + 1) % 4], width / 2.0, col, alpha);
    }
}

fn capsule(img: &mut RgbImage, a: (f32, f32), b: (f32, f32), r: f32, col: [f32; 3], alpha: f32) {
    let minx = (a.0.min(b.0) - r - 2.0).max(0.0) as u32;
    let maxx = (a.0.max(b.0) + r + 2.0).min(img.width() as f32 - 1.0) as u32;
    let miny = (a.1.min(b.1) - r - 2.0).max(0.0) as u32;
    let maxy = (a.1.max(b.1) + r + 2.0).min(img.height() as f32 - 1.0) as u32;
    let (dx, dy) = (b.0 - a.0, b.1 - a.1);
    let l2 = (dx * dx + dy * dy).max(1e-3);
    for y in miny..=maxy {
        for x in minx..=maxx {
            let (px, py) = (x as f32 + 0.5, y as f32 + 0.5);
            let t = (((px - a.0) * dx + (py - a.1) * dy) / l2).clamp(0.0, 1.0);
            let d = ((px - a.0 - dx * t).powi(2) + (py - a.1 - dy * t).powi(2)).sqrt();
            let cov = (r - d + 0.75).clamp(0.0, 1.0);
            if cov > 0.0 {
                // Léger modelé pour que le doigt ne soit pas un aplat.
                let shade = 1.0 - 0.18 * (d / r).clamp(0.0, 1.0);
                blend(img.get_pixel_mut(x, y), col.map(|c| c * shade), alpha * cov);
            }
        }
    }
}

fn ellipse(img: &mut RgbImage, c: (f32, f32), rx: f32, ry: f32, col: [f32; 3]) {
    let minx = (c.0 - rx).max(0.0) as u32;
    let maxx = (c.0 + rx).min(img.width() as f32 - 1.0) as u32;
    let miny = (c.1 - ry).max(0.0) as u32;
    let maxy = (c.1 + ry).min(img.height() as f32 - 1.0) as u32;
    for y in miny..=maxy {
        for x in minx..=maxx {
            let d = ((x as f32 - c.0) / rx).powi(2) + ((y as f32 - c.1) / ry).powi(2);
            if d <= 1.0 {
                let shade = 1.0 - 0.15 * d;
                blend(img.get_pixel_mut(x, y), col.map(|v| v * shade), 1.0);
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Scène

pub fn synthesize(card: &RgbaImage, distractor: Option<&RgbaImage>, seed: u64, w: u32, h: u32) -> Scene {
    let mut rng = Rng::new(seed);
    let mut img = background(w, h, &mut rng);

    // Une autre carte qui dépasse d'un bord : piège classique pour un détecteur.
    let mut has_distractor = false;
    if let Some(d) = distractor {
        if rng.chance(0.25) {
            has_distractor = true;
            let dw = rng.range(0.35, 0.55) * w as f32;
            let dh = dw * CARD_H_MM / CARD_W_MM;
            let side = rng.next_u64() % 4;
            let (cx, cy) = match side {
                0 => (rng.range(0.1, 0.9) * w as f32, -dh * 0.25),
                1 => (w as f32 + dw * 0.2, rng.range(0.1, 0.9) * h as f32),
                2 => (rng.range(0.1, 0.9) * w as f32, h as f32 + dh * 0.25),
                _ => (-dw * 0.2, rng.range(0.1, 0.9) * h as f32),
            };
            let a = rng.range(-0.6, 0.6);
            let q = rect_quad(cx, cy, dw, dh, a, 0.0, 0.0);
            draw_card(&mut img, d, &q, 1.0);
        }
    }

    // Géométrie de la carte : le joueur vise le cadre (≈ 48 % de la largeur), avec du jeu.
    let card_frac = if rng.chance(0.8) { rng.range(0.38, 0.62) } else { rng.range(0.62, 0.78) };
    let cw = card_frac * w as f32;
    let ch = cw * CARD_H_MM / CARD_W_MM;
    let cx = w as f32 / 2.0 + rng.range(-0.08, 0.08) * w as f32;
    let cy = h as f32 / 2.0 + rng.range(-0.07, 0.07) * h as f32;
    let angle = if rng.chance(0.85) { rng.range(-0.21, 0.21) } else { rng.range(-0.45, 0.45) };
    let tilt_v = rng.range(-0.10, 0.10);
    let tilt_h = rng.range(-0.06, 0.06);
    let quad = rect_quad(cx, cy, cw, ch, angle, tilt_v, tilt_h);
    let card_mm = [(0.0, 0.0), (CARD_W_MM, 0.0), (CARD_W_MM, CARD_H_MM), (0.0, CARD_H_MM)];
    let mm_to_px = homography(&card_mm, &quad);
    let map = |x: f32, y: f32| apply(&mm_to_px, (x, y));

    let holder = match rng.next_u64() % 4 {
        0 | 1 => Holder::None,
        2 => Holder::Sleeve,
        _ => Holder::Toploader,
    };
    let hand = rng.chance(0.45);
    let skin = *rng.pick(&[[224f32, 172.0, 140.0], [198.0, 134.0, 103.0], [141.0, 85.0, 54.0], [240.0, 200.0, 170.0]]);
    let thumb_left = rng.chance(0.5);

    // Paume derrière la carte.
    if hand {
        let p = map(rng.range(10.0, 53.0), CARD_H_MM + rng.range(5.0, 25.0));
        ellipse(&mut img, p, cw * rng.range(0.55, 0.8), cw * rng.range(0.45, 0.6), skin);
    }

    let holder_quad = match holder {
        Holder::None => None,
        Holder::Sleeve => Some([map(-1.6, -5.0), map(CARD_W_MM + 1.6, -5.0), map(CARD_W_MM + 1.6, CARD_H_MM + 1.4), map(-1.6, CARD_H_MM + 1.4)]),
        Holder::Toploader => {
            let top_gap = rng.range(4.0, 11.0);
            Some([
                map(-6.5, -top_gap),
                map(CARD_W_MM + 6.5, -top_gap),
                map(CARD_W_MM + 6.5, CARD_H_MM + 6.5),
                map(-6.5, CARD_H_MM + 6.5),
            ])
        }
    };
    if let Some(hq) = holder_quad {
        // Plastique : voile légèrement clair sur tout le support.
        fill_quad(&mut img, &hq, [235.0, 238.0, 242.0], rng.range(0.04, 0.12));
    }

    draw_card(&mut img, card, &quad, 1.0);

    if let Some(hq) = holder_quad {
        fill_quad(&mut img, &hq, [240.0, 242.0, 246.0], rng.range(0.02, 0.07));
        let rim = if holder == Holder::Toploader { rng.range(3.0, 7.0) } else { rng.range(1.0, 2.0) };
        let rim_col = if rng.chance(0.5) { [225.0, 228.0, 232.0] } else { [90.0, 95.0, 100.0] };
        stroke_quad(&mut img, &hq, rim_col, rim * w as f32 / 1080.0, rng.range(0.25, 0.6));
        if rng.chance(0.6) {
            // Reflet en bande sur le plastique.
            let a = map(rng.range(-5.0, 30.0), rng.range(-5.0, 20.0));
            let b = map(rng.range(30.0, 68.0), rng.range(60.0, 95.0));
            capsule(&mut img, a, b, cw * rng.range(0.03, 0.08), [255.0, 255.0, 255.0], rng.range(0.15, 0.45));
        }
    }

    // Pouce posé sur la carte, qui masque une partie d'un bord.
    if hand {
        let y = rng.range(45.0, 80.0);
        let (outside, inside_pt) = if thumb_left {
            (map(-rng.range(14.0, 22.0), y + rng.range(4.0, 12.0)), map(rng.range(5.0, 12.0), y))
        } else {
            (map(CARD_W_MM + rng.range(14.0, 22.0), y + rng.range(4.0, 12.0)), map(CARD_W_MM - rng.range(5.0, 12.0), y))
        };
        capsule(&mut img, outside, inside_pt, cw * rng.range(0.07, 0.10), skin, 1.0);
    }

    // Lumière : reflet sur la carte, ombre, dominante, contraste.
    if rng.chance(0.55) {
        let c = map(rng.range(0.0, CARD_W_MM), rng.range(0.0, CARD_H_MM));
        let r = cw * rng.range(0.2, 0.55);
        let strength = rng.range(0.2, 0.65);
        for y in (c.1 - r).max(0.0) as u32..((c.1 + r) as u32).min(h) {
            for x in (c.0 - r).max(0.0) as u32..((c.0 + r) as u32).min(w) {
                let d = (((x as f32 - c.0).powi(2) + (y as f32 - c.1).powi(2)).sqrt() / r).min(1.0);
                let a = strength * (1.0 - d * d);
                if a > 0.0 {
                    blend(img.get_pixel_mut(x, y), [255.0, 255.0, 250.0], a);
                }
            }
        }
    }
    let shadow_dir = rng.range(0.0, std::f32::consts::TAU);
    let shadow = rng.range(0.0, 0.35);
    let cast = [rng.range(0.9, 1.1), 1.0, rng.range(0.88, 1.1)];
    let contrast = rng.range(0.82, 1.12);
    let brightness = rng.range(-22.0, 18.0);
    for y in 0..h {
        for x in 0..w {
            let u = ((x as f32 / w as f32 - 0.5) * shadow_dir.cos() + (y as f32 / h as f32 - 0.5) * shadow_dir.sin()) + 0.5;
            let s = 1.0 - shadow * u.clamp(0.0, 1.0);
            let p = img.get_pixel_mut(x, y);
            for k in 0..3 {
                let v = ((p.0[k] as f32 - 128.0) * contrast + 128.0 + brightness) * cast[k] * s;
                p.0[k] = v.clamp(0.0, 255.0) as u8;
            }
        }
    }

    // Optique et capteur.
    let sigma = if rng.chance(0.7) { rng.range(0.0, 1.2) } else { rng.range(1.2, 2.6) };
    if sigma > 0.3 {
        img = imageops::blur(&img, sigma);
    }
    let noise = rng.range(1.5, 7.0);
    for p in img.pixels_mut() {
        let n = (rng.f() + rng.f() + rng.f() - 1.5) * 2.0 * noise;
        for k in 0..3 {
            p.0[k] = (p.0[k] as f32 + n).clamp(0.0, 255.0) as u8;
        }
    }
    let quality = rng.range(78.0, 92.0) as u8;
    let mut buf = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut buf, quality)
        .encode_image(&DynamicImage::ImageRgb8(img))
        .expect("jpeg");
    let photo = image::load_from_memory(&buf).expect("jpeg decode").to_rgb8();

    Scene {
        photo,
        quad,
        info: SceneInfo { holder, hand, distractor: has_distractor, card_frac },
    }
}

/// Rectangle centré en `(cx, cy)`, tourné de `angle` rad, avec une perspective approchée
/// (`tilt_v` > 0 : le haut s'éloigne ; `tilt_h` > 0 : la droite s'éloigne).
fn rect_quad(cx: f32, cy: f32, w: f32, h: f32, angle: f32, tilt_v: f32, tilt_h: f32) -> [(f32, f32); 4] {
    let pts = [
        (-w / 2.0 * (1.0 - tilt_v), -h / 2.0 * (1.0 - tilt_h)),
        (w / 2.0 * (1.0 - tilt_v), -h / 2.0 * (1.0 + tilt_h)),
        (w / 2.0 * (1.0 + tilt_v), h / 2.0 * (1.0 + tilt_h)),
        (-w / 2.0 * (1.0 + tilt_v), h / 2.0 * (1.0 - tilt_h)),
    ];
    pts.map(|(x, y)| (cx + x * angle.cos() - y * angle.sin(), cy + x * angle.sin() + y * angle.cos()))
}
