//! Localisation robuste d'une carte dans une photo.
//!
//! Le scanner découpait jusqu'ici un rectangle fixe au centre de l'image : dès que la carte
//! était plus petite, décalée, inclinée ou dans une pochette, l'empreinte visuelle et l'OCR
//! travaillaient en grande partie sur le fond. Ce module cherche les 4 vrais bords de la carte :
//!
//! 1. gradients de Sobel sur une image réduite (côté long 512 px) et lissée ;
//! 2. transformée de Hough orientée par le gradient (chaque pixel de bord ne vote que pour
//!    les droites perpendiculaires à son gradient), ce qui tolère un doigt posé sur un bord ;
//! 3. énumération des quadrilatères formés de deux paires de droites presque parallèles ;
//! 4. score = part des 4 côtés réellement soutenue par un bord, proportions 63:88,
//!    orientation portrait, surface ;
//! 5. affinage sous-pixel de chaque côté (ajustement de droite robuste sur les maxima de
//!    gradient), coins = intersections, donc coins « vifs » même si la carte est arrondie ;
//! 6. pochette ou toploader : quand un rectangle de proportions carte est emboîté dans un
//!    plus grand, on garde l'intérieur si la bande entre les deux ressemble au fond (plastique
//!    transparent) plutôt qu'à une bordure imprimée.

use image::{imageops, DynamicImage, GrayImage, Luma};

use crate::rectify::{CardQuad, Point2f};

/// Largeur / hauteur d'une carte Pokémon (63 × 88 mm).
pub const CARD_ASPECT: f32 = 63.0 / 88.0;

const WORK_LONG_SIDE: u32 = 512;
const MAX_LINES: usize = 40;

#[derive(Debug, Clone, Copy, PartialEq)]
pub struct CardDetection {
    /// Coins de la carte dans le repère de l'image d'entrée (haut-gauche, haut-droit,
    /// bas-droit, bas-gauche, la carte vue en portrait).
    pub quad: CardQuad,
    /// 0..1 : part des bords soutenue, proportions et netteté du contour combinées.
    pub confidence: f32,
    /// Vrai quand un contour plus grand (pochette, toploader) entourait la carte.
    pub in_holder: bool,
}

/// Détecte la carte sur une image couleur ou en niveaux de gris.
pub fn detect_card(img: &DynamicImage) -> Option<CardDetection> {
    detect_card_gray(&img.to_luma8())
}

/// Variante pour un plan de luminance brut (plan Y d'une image caméra YUV), sans conversion
/// côté appelant. `row_stride` ≥ `width`. `rotation_degrees` (0, 90, 180, 270) remet l'image
/// à l'endroit avant la détection : les coins renvoyés sont dans le repère redressé, de
/// dimensions `(height, width)` pour 90° et 270°.
pub fn detect_card_luma(
    width: u32,
    height: u32,
    row_stride: u32,
    luma: &[u8],
    rotation_degrees: u32,
) -> Option<CardDetection> {
    if width < 64 || height < 64 || row_stride < width {
        return None;
    }
    let needed = (row_stride as usize) * (height as usize - 1) + width as usize;
    if luma.len() < needed {
        return None;
    }
    let mut gray = GrayImage::new(width, height);
    for y in 0..height as usize {
        let src = &luma[y * row_stride as usize..y * row_stride as usize + width as usize];
        let dst_start = y * width as usize;
        gray.as_mut()[dst_start..dst_start + width as usize].copy_from_slice(src);
    }
    let upright = match rotation_degrees % 360 {
        90 => imageops::rotate90(&gray),
        180 => imageops::rotate180(&gray),
        270 => imageops::rotate270(&gray),
        _ => gray,
    };
    detect_card_gray(&upright)
}

pub fn detect_card_gray(gray: &GrayImage) -> Option<CardDetection> {
    detect_card_hypotheses_gray(gray, 1).into_iter().next()
}

/// Hypothèses ordonnées : la carte retenue d'abord, puis les autres contours emboîtés de la
/// même famille (bord de la carte, intérieur de la bordure imprimée, pochette, toploader).
/// L'identification peut les essayer toutes et garder celle qui ressemble le plus à une carte
/// du catalogue.
pub fn detect_card_hypotheses(img: &DynamicImage, max: usize) -> Vec<CardDetection> {
    detect_card_hypotheses_gray(&img.to_luma8(), max)
}

pub fn detect_card_hypotheses_gray(gray: &GrayImage, max: usize) -> Vec<CardDetection> {
    let (w0, h0) = gray.dimensions();
    if w0 < 64 || h0 < 64 || max == 0 {
        return Vec::new();
    }
    let scale = (w0.max(h0) as f32 / WORK_LONG_SIDE as f32).max(1.0);
    let ww = ((w0 as f32 / scale).round() as u32).max(32);
    let wh = ((h0 as f32 / scale).round() as u32).max(32);
    let small = if scale > 1.0 {
        imageops::resize(gray, ww, wh, imageops::FilterType::Triangle)
    } else {
        gray.clone()
    };
    let blurred = imageops::blur(&small, 1.1);
    let field = GradientField::new(&blurred);

    let tau = field.edge_threshold();
    let edges = field.thin_edges(tau);
    let lines = hough_lines(&field, &edges);
    if lines.len() < 4 {
        return Vec::new();
    }

    let mut candidates = enumerate_quads(&field, &lines, tau);
    if candidates.is_empty() {
        return Vec::new();
    }
    candidates.sort_by(|a, b| b.score.total_cmp(&a.score));
    candidates.truncate(40);
    for c in candidates.iter_mut().take(16) {
        if let Some(refined) = refine_quad(&field, &c.corners) {
            if let Some(s) = score_quad(&field, &refined, tau) {
                if s.score >= c.score * 0.92 {
                    *c = s;
                }
            }
        }
    }
    candidates.sort_by(|a, b| b.score.total_cmp(&a.score));

    let (family, chosen, outermost) = choose_in_family(&blurred, &candidates);

    let to_src = |p: (f32, f32)| Point2f {
        x: ((p.0 + 0.5) * scale - 0.5).clamp(0.0, w0 as f32 - 1.0),
        y: ((p.1 + 0.5) * scale - 0.5).clamp(0.0, h0 as f32 - 1.0),
    };
    let make = |c: &QuadCandidate, in_holder: bool| CardDetection {
        quad: CardQuad {
            top_left: to_src(c.corners[0]),
            top_right: to_src(c.corners[1]),
            bottom_right: to_src(c.corners[2]),
            bottom_left: to_src(c.corners[3]),
        },
        confidence: c.score.clamp(0.0, 1.0),
        in_holder,
    };
    let chosen_c = family[chosen].clone();
    let primary = chosen_c.clone();
    let mut extra: Vec<QuadCandidate> = Vec::new();

    // Variantes côte par côte : bord parallèle juste à l'extérieur (on était sur l'intérieur
    // de la bordure imprimée) ou à l'intérieur (carte dans un toploader).
    if let Some(q) = shift_sides(&field, &primary.corners, tau, Shift::OutwardAny) {
        if let Some(c) = refine_quad(&field, &q).and_then(|r| score_quad(&field, &r, tau)).or_else(|| score_quad(&field, &q, tau)) {
            extra.push(c);
        }
    }
    // Vers l'intérieur : la carte dans un toploader quand on a gardé le contour du plastique.
    if let Some(q) = shift_sides(&field, &primary.corners, tau, Shift::Inward) {
        if let Some(c) = refine_quad(&field, &q).and_then(|r| score_quad(&field, &r, tau)).or_else(|| score_quad(&field, &q, tau)) {
            extra.push(c);
        }
    }
    let mut others: Vec<QuadCandidate> = family.iter().enumerate().filter(|(i, _)| *i != chosen).map(|(_, c)| c.clone()).collect();
    others.sort_by(|a, b| (a.area / chosen_c.area).ln().abs().total_cmp(&(b.area / chosen_c.area).ln().abs()));
    extra.extend(others);

    let width = side_len(&primary.corners, 0);
    let outer_area = family[outermost].area.max(primary.area);
    let mut out = vec![make(&primary, chosen != outermost)];
    let mut kept = vec![primary.clone()];
    for o in extra {
        if out.len() >= max {
            break;
        }
        if kept.iter().any(|k| same_quad(k, &o, width)) {
            continue;
        }
        out.push(make(&o, o.area < outer_area * 0.98));
        kept.push(o);
    }
    out
}

#[derive(Clone, Copy, PartialEq)]
enum Shift {
    /// Vers l'extérieur (hypothèse : bord de la carte autour de la bordure imprimée).
    OutwardAny,
    /// Vers l'intérieur (carte dans un plastique).
    Inward,
}

fn side_len(q: &[(f32, f32); 4], i: usize) -> f32 {
    let a = q[i];
    let b = q[(i + 1) % 4];
    ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt()
}

/// Cherche pour chaque côté une droite parallèle bien soutenue à une distance plausible et
/// renvoie le quadrilatère formé des côtés déplacés (`None` si aucun côté ne bouge).
fn shift_sides(field: &GradientField, q: &[(f32, f32); 4], tau: f32, mode: Shift) -> Option<[(f32, f32); 4]> {
    let w_ref = (side_len(q, 0) + side_len(q, 2)) / 2.0;
    let (lo, hi) = match mode {
        Shift::OutwardAny => (0.025 * w_ref, 0.075 * w_ref),
        Shift::Inward => (0.04 * w_ref, 0.17 * w_ref),
    };
    let cx = q.iter().map(|p| p.0).sum::<f32>() / 4.0;
    let cy = q.iter().map(|p| p.1).sum::<f32>() / 4.0;
    let mut lines = [Line { nx: 0.0, ny: 0.0, rho: 0.0, votes: 0 }; 4];
    let mut moved = 0usize;
    for (i, line) in lines.iter_mut().enumerate() {
        let p0 = q[i];
        let p1 = q[(i + 1) % 4];
        let len = side_len(q, i).max(1e-3);
        let (mut nx, mut ny) = (-(p1.1 - p0.1) / len, (p1.0 - p0.0) / len);
        let mid = ((p0.0 + p1.0) / 2.0, (p0.1 + p1.1) / 2.0);
        let away = (mid.0 - cx) * nx + (mid.1 - cy) * ny > 0.0;
        let want_away = mode != Shift::Inward;
        if away != want_away {
            nx = -nx;
            ny = -ny;
        }
        let rho0 = nx * p0.0 + ny * p0.1;
        *line = Line { nx, ny, rho: rho0, votes: 0 };

        // Profil de soutien le long de la normale ; on ne retient qu'un pic séparé du bord
        // de départ par un creux (sinon on retrouverait le même bord).
        let mut dipped = false;
        let mut best: Option<(f32, f32)> = None;
        let mut o = 1.0f32;
        while o <= hi {
            let s = side_support(field, (p0.0 + nx * o, p0.1 + ny * o), (p1.0 + nx * o, p1.1 + ny * o), tau * 0.7);
            if s < 0.3 {
                dipped = true;
            }
            if dipped && o >= lo && s >= 0.6 && best.is_none_or(|b| s > b.1 + 0.02) {
                best = Some((o, s));
            }
            o += 0.5;
        }
        let Some((off, _)) = best else { continue };
        line.rho = rho0 + off;
        moved += 1;
    }
    if moved == 0 {
        return None;
    }
    let corners = [
        lines[3].intersect(&lines[0])?,
        lines[0].intersect(&lines[1])?,
        lines[1].intersect(&lines[2])?,
        lines[2].intersect(&lines[3])?,
    ];
    if !is_convex(&corners) {
        return None;
    }
    Some(corners)
}

/// Famille de contours emboîtés autour du meilleur candidat, triée du plus grand au plus
/// petit ; renvoie (famille, indice retenu, indice du plus grand).
///
/// On part du contour le plus extérieur et on rentre tant que la bande entre lui et le
/// suivant ressemble au fond (plastique transparent). Une bande différente du fond est la
/// bordure imprimée : le contour extérieur est alors le bord de la carte.
fn choose_in_family(img: &GrayImage, cands: &[QuadCandidate]) -> (Vec<QuadCandidate>, usize, usize) {
    let best = &cands[0];
    let width = ((best.corners[0].0 - best.corners[1].0).powi(2) + (best.corners[0].1 - best.corners[1].1).powi(2)).sqrt();
    let mut family: Vec<QuadCandidate> = Vec::new();
    for c in cands {
        if c.score < best.score * 0.4 {
            continue;
        }
        let ratio = c.area / best.area;
        if !(0.5..=2.0).contains(&ratio) {
            continue;
        }
        let concentric = (0..4).all(|k| {
            let d = ((c.corners[k].0 - best.corners[k].0).powi(2) + (c.corners[k].1 - best.corners[k].1).powi(2)).sqrt();
            d <= 0.22 * width
        });
        if !concentric {
            continue;
        }
        let nested_with_all = family.iter().all(|f| contains(&f.corners, &c.corners) || contains(&c.corners, &f.corners) || same_quad(f, c, width));
        if !nested_with_all {
            continue;
        }
        if family.iter().any(|f| same_quad(f, c, width)) {
            continue;
        }
        family.push(c.clone());
    }
    family.sort_by(|a, b| b.area.total_cmp(&a.area));

    let mut chosen = family
        .iter()
        .enumerate()
        .max_by(|x, y| x.1.score.total_cmp(&y.1.score))
        .map(|(i, _)| i)
        .unwrap_or(0);
    // Vers l'extérieur : le meilleur contour est parfois l'intérieur de la bordure imprimée.
    while chosen > 0 {
        let outer = &family[chosen - 1];
        let cur = &family[chosen];
        let ratio = cur.area / outer.area;
        // Intérieur de bordure / bord de carte : 0,80 à 0,92 de surface selon l'époque.
        let ok = (0.78..=0.95).contains(&ratio)
            && outer.score >= cur.score * 0.55
            && even_margins(&outer.corners, &cur.corners)
            && looks_like_printed_border(img, &outer.corners, &cur.corners);
        if !ok {
            break;
        }
        chosen -= 1;
    }
    // Vers l'intérieur : un plastique transparent autour de la carte.
    while chosen + 1 < family.len() {
        let cur = &family[chosen];
        let inner = &family[chosen + 1];
        let ratio = inner.area / cur.area;
        // Carte / toploader : 0,65 à 0,75 de surface. Au-delà de 0,80 on ne distingue pas une
        // pochette d'une bordure imprimée : on garde le contour courant (la marge d'une
        // pochette est assez fine pour ne pas gêner l'identification).
        let ok = (0.55..=0.80).contains(&ratio)
            && inner.score >= cur.score * 0.5
            && looks_like_clear_plastic(img, &cur.corners, &inner.corners);
        if !ok {
            break;
        }
        chosen += 1;
    }
    (family, chosen, 0)
}

/// Marges à peu près régulières sur les 4 côtés (une bordure imprimée fait 3 à 4 mm partout).
fn even_margins(outer: &[(f32, f32); 4], inner: &[(f32, f32); 4]) -> bool {
    let width = ((outer[0].0 - outer[1].0).powi(2) + (outer[0].1 - outer[1].1).powi(2)).sqrt();
    let mut d = [0f32; 4];
    for (i, m) in d.iter_mut().enumerate() {
        let mo = lerp(outer[i], outer[(i + 1) % 4], 0.5);
        let mi = lerp(inner[i], inner[(i + 1) % 4], 0.5);
        *m = ((mo.0 - mi.0).powi(2) + (mo.1 - mi.1).powi(2)).sqrt();
    }
    let min = d.iter().cloned().fold(f32::MAX, f32::min);
    let max = d.iter().cloned().fold(0.0, f32::max);
    min >= 0.012 * width && max <= 0.14 * width && min / max >= 0.3
}

/// Bande de couleur homogène, identique sur les 4 côtés et différente du fond extérieur.
fn looks_like_printed_border(img: &GrayImage, outer: &[(f32, f32); 4], inner: &[(f32, f32); 4]) -> bool {
    let mut medians = Vec::with_capacity(4);
    for i in 0..4 {
        let mut v = Vec::new();
        for k in 2..22 {
            let t = k as f32 / 24.0;
            let po = lerp(outer[i], outer[(i + 1) % 4], t);
            let pi = lerp(inner[i], inner[(i + 1) % 4], t);
            if let Some(px) = sample_px(img, lerp(po, pi, 0.5)) {
                v.push(px);
            }
        }
        match median_spread(v) {
            Some((m, spread)) if spread <= 40.0 => medians.push(m),
            _ => return false,
        }
    }
    let lo = medians.iter().cloned().fold(f32::MAX, f32::min);
    let hi = medians.iter().cloned().fold(0.0, f32::max);
    if hi - lo > 45.0 {
        return false;
    }
    !looks_like_clear_plastic(img, outer, inner)
}

fn same_quad(a: &QuadCandidate, b: &QuadCandidate, width: f32) -> bool {
    (0..4).all(|k| {
        ((a.corners[k].0 - b.corners[k].0).powi(2) + (a.corners[k].1 - b.corners[k].1).powi(2)).sqrt() <= 0.02 * width
    })
}

// ---------------------------------------------------------------------------------------------
// Gradients

struct GradientField {
    w: usize,
    h: usize,
    gx: Vec<f32>,
    gy: Vec<f32>,
    mag: Vec<f32>,
}

impl GradientField {
    fn new(img: &GrayImage) -> Self {
        let (w, h) = (img.width() as usize, img.height() as usize);
        let px = img.as_raw();
        let mut gx = vec![0f32; w * h];
        let mut gy = vec![0f32; w * h];
        let mut mag = vec![0f32; w * h];
        for y in 1..h - 1 {
            for x in 1..w - 1 {
                let p = |xx: usize, yy: usize| px[yy * w + xx] as f32;
                let sx = (p(x + 1, y - 1) + 2.0 * p(x + 1, y) + p(x + 1, y + 1))
                    - (p(x - 1, y - 1) + 2.0 * p(x - 1, y) + p(x - 1, y + 1));
                let sy = (p(x - 1, y + 1) + 2.0 * p(x, y + 1) + p(x + 1, y + 1))
                    - (p(x - 1, y - 1) + 2.0 * p(x, y - 1) + p(x + 1, y - 1));
                let i = y * w + x;
                gx[i] = sx;
                gy[i] = sy;
                mag[i] = (sx * sx + sy * sy).sqrt();
            }
        }
        Self { w, h, gx, gy, mag }
    }

    /// Seuil adaptatif : 85e centile des gradients, borné pour rester sensible aux bords
    /// argentés peu contrastés comme aux scènes très texturées.
    fn edge_threshold(&self) -> f32 {
        let mut hist = [0u32; 512];
        for &m in &self.mag {
            hist[((m / 4.0) as usize).min(511)] += 1;
        }
        let total: u32 = hist.iter().sum();
        let target = (total as f32 * 0.85) as u32;
        let mut acc = 0u32;
        let mut p85 = 0f32;
        for (i, &c) in hist.iter().enumerate() {
            acc += c;
            if acc >= target {
                p85 = i as f32 * 4.0;
                break;
            }
        }
        (p85 * 0.75).clamp(28.0, 120.0)
    }

    /// Bords amincis (maximum local dans la direction du gradient).
    fn thin_edges(&self, tau: f32) -> Vec<(u16, u16)> {
        let (w, h) = (self.w, self.h);
        let mut out = Vec::with_capacity(w * h / 12);
        for y in 2..h - 2 {
            for x in 2..w - 2 {
                let i = y * w + x;
                let m = self.mag[i];
                if m < tau {
                    continue;
                }
                let (gx, gy) = (self.gx[i], self.gy[i]);
                let (ax, ay) = (gx.abs(), gy.abs());
                let (dx, dy): (isize, isize) = if ax > 2.414 * ay {
                    (1, 0)
                } else if ay > 2.414 * ax {
                    (0, 1)
                } else if (gx > 0.0) == (gy > 0.0) {
                    (1, 1)
                } else {
                    (1, -1)
                };
                let a = self.mag[(y as isize + dy) as usize * w + (x as isize + dx) as usize];
                let b = self.mag[(y as isize - dy) as usize * w + (x as isize - dx) as usize];
                if m >= a && m > b {
                    out.push((x as u16, y as u16));
                }
            }
        }
        out
    }

    #[inline]
    fn at(&self, x: f32, y: f32) -> Option<(f32, f32, f32)> {
        let xi = x.round() as isize;
        let yi = y.round() as isize;
        if xi < 1 || yi < 1 || xi >= self.w as isize - 1 || yi >= self.h as isize - 1 {
            return None;
        }
        let i = yi as usize * self.w + xi as usize;
        Some((self.gx[i], self.gy[i], self.mag[i]))
    }
}

// ---------------------------------------------------------------------------------------------
// Droites

#[derive(Debug, Clone, Copy)]
struct Line {
    nx: f32,
    ny: f32,
    rho: f32,
    votes: u32,
}

impl Line {
    fn from_theta(theta_deg: f32, rho: f32, votes: u32) -> Self {
        let t = theta_deg.to_radians();
        Self { nx: t.cos(), ny: t.sin(), rho, votes }
    }
    /// Même droite, normale de même sens que `other`.
    fn aligned_to(&self, other: &Line) -> Line {
        if self.nx * other.nx + self.ny * other.ny < 0.0 {
            Line { nx: -self.nx, ny: -self.ny, rho: -self.rho, votes: self.votes }
        } else {
            *self
        }
    }
    fn intersect(&self, o: &Line) -> Option<(f32, f32)> {
        let det = self.nx * o.ny - self.ny * o.nx;
        if det.abs() < 1e-4 {
            return None;
        }
        Some((
            (self.rho * o.ny - self.ny * o.rho) / det,
            (self.nx * o.rho - self.rho * o.nx) / det,
        ))
    }
}

fn hough_lines(field: &GradientField, edges: &[(u16, u16)]) -> Vec<Line> {
    const TBINS: usize = 180;
    let diag = ((field.w * field.w + field.h * field.h) as f32).sqrt().ceil() as i32;
    let rbins = (2 * diag + 1) as usize;
    let mut acc = vec![0u16; TBINS * rbins];
    let mut cos_t = [0f32; TBINS];
    let mut sin_t = [0f32; TBINS];
    for t in 0..TBINS {
        let a = (t as f32).to_radians();
        cos_t[t] = a.cos();
        sin_t[t] = a.sin();
    }
    for &(x, y) in edges {
        let i = y as usize * field.w + x as usize;
        let phi = field.gy[i].atan2(field.gx[i]).to_degrees();
        let base = phi.rem_euclid(180.0).round() as i32;
        for d in -2..=2 {
            let raw = base + d;
            let t = raw.rem_euclid(TBINS as i32) as usize;
            // ρ est calculé avec l'angle ramené dans [0, 180) : la représentation reste cohérente.
            let rho = x as f32 * cos_t[t] + y as f32 * sin_t[t];
            let r = (rho.round() as i32 + diag) as usize;
            let cell = &mut acc[t * rbins + r];
            *cell = cell.saturating_add(1);
        }
    }

    let min_votes = ((field.w.min(field.h) as f32) * 0.07).max(14.0) as u16;
    let mut peaks: Vec<(u16, usize, usize)> = Vec::new();
    for t in 0..TBINS {
        for r in 3..rbins - 3 {
            let v = acc[t * rbins + r];
            if v < min_votes {
                continue;
            }
            let mut is_max = true;
            'win: for dt in -2i32..=2 {
                let tt = (t as i32 + dt).rem_euclid(TBINS as i32) as usize;
                for dr in -3i32..=3 {
                    if dt == 0 && dr == 0 {
                        continue;
                    }
                    let o = acc[tt * rbins + (r as i32 + dr) as usize];
                    if o > v || (o == v && (dt, dr) < (0, 0)) {
                        is_max = false;
                        break 'win;
                    }
                }
            }
            if is_max {
                peaks.push((v, t, r));
            }
        }
    }
    peaks.sort_by_key(|p| std::cmp::Reverse(p.0));

    let cx = field.w as f32 / 2.0;
    let cy = field.h as f32 / 2.0;
    let mut lines: Vec<Line> = Vec::new();
    for (v, t, r) in peaks {
        let cand = Line::from_theta(t as f32, r as f32 - diag as f32, v as u32);
        let dup = lines.iter().any(|l| {
            let a = cand.aligned_to(l);
            let cos = (a.nx * l.nx + a.ny * l.ny).clamp(-1.0, 1.0);
            let d_a = a.nx * cx + a.ny * cy - a.rho;
            let d_l = l.nx * cx + l.ny * cy - l.rho;
            cos > 3f32.to_radians().cos() && (d_a - d_l).abs() <= 5.0
        });
        if !dup {
            lines.push(cand);
            if lines.len() >= MAX_LINES {
                break;
            }
        }
    }
    lines
}

// ---------------------------------------------------------------------------------------------
// Quadrilatères

#[derive(Debug, Clone)]
struct QuadCandidate {
    /// Haut-gauche, haut-droit, bas-droit, bas-gauche (carte en portrait), repère réduit.
    corners: [(f32, f32); 4],
    score: f32,
    area: f32,
}

fn enumerate_quads(field: &GradientField, lines: &[Line], tau: f32) -> Vec<QuadCandidate> {
    let parallel_cos = 16f32.to_radians().cos();
    let perpendicular_cos = 62f32.to_radians().cos();
    let min_sep = field.w.min(field.h) as f32 * 0.10;
    let cx = field.w as f32 / 2.0;
    let cy = field.h as f32 / 2.0;

    let mut pairs: Vec<(usize, usize)> = Vec::new();
    for i in 0..lines.len() {
        for j in i + 1..lines.len() {
            let a = lines[i];
            let b = lines[j].aligned_to(&a);
            if a.nx * b.nx + a.ny * b.ny < parallel_cos {
                continue;
            }
            let da = a.nx * cx + a.ny * cy - a.rho;
            let db = b.nx * cx + b.ny * cy - b.rho;
            if (da - db).abs() < min_sep {
                continue;
            }
            pairs.push((i, j));
        }
    }

    let mut out = Vec::new();
    for p in 0..pairs.len() {
        for q in p + 1..pairs.len() {
            let (a, b) = pairs[p];
            let (c, d) = pairs[q];
            if a == c || a == d || b == c || b == d {
                continue;
            }
            let la = lines[a];
            let lc = lines[c];
            if (la.nx * lc.nx + la.ny * lc.ny).abs() > perpendicular_cos {
                continue;
            }
            let pts = [
                lines[a].intersect(&lines[c]),
                lines[a].intersect(&lines[d]),
                lines[b].intersect(&lines[c]),
                lines[b].intersect(&lines[d]),
            ];
            let Some(pts) = collect4(pts) else { continue };
            let Some(corners) = order_portrait(pts) else { continue };
            if let Some(cand) = score_quad(field, &corners, tau) {
                out.push(cand);
            }
        }
    }
    out
}

fn collect4(p: [Option<(f32, f32)>; 4]) -> Option<[(f32, f32); 4]> {
    Some([p[0]?, p[1]?, p[2]?, p[3]?])
}

/// Range les 4 coins dans le sens horaire et fait commencer le quadrilatère par le coin
/// haut-gauche d'une carte vue en portrait (le premier côté est un petit côté).
fn order_portrait(mut pts: [(f32, f32); 4]) -> Option<[(f32, f32); 4]> {
    let cx = pts.iter().map(|p| p.0).sum::<f32>() / 4.0;
    let cy = pts.iter().map(|p| p.1).sum::<f32>() / 4.0;
    pts.sort_by(|a, b| {
        let ta = (a.1 - cy).atan2(a.0 - cx);
        let tb = (b.1 - cy).atan2(b.0 - cx);
        ta.total_cmp(&tb)
    });
    let len = |a: (f32, f32), b: (f32, f32)| ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt();
    let s01 = len(pts[0], pts[1]) + len(pts[2], pts[3]);
    let s12 = len(pts[1], pts[2]) + len(pts[3], pts[0]);
    // Petit côté en premier.
    let start = if s01 <= s12 { 0 } else { 1 };
    let mut q = [pts[start], pts[(start + 1) % 4], pts[(start + 2) % 4], pts[(start + 3) % 4]];
    // Des deux petits côtés, celui du haut de l'image devient le haut de la carte.
    let mid_a = (q[0].1 + q[1].1) / 2.0;
    let mid_b = (q[2].1 + q[3].1) / 2.0;
    if mid_b < mid_a {
        q = [q[2], q[3], q[0], q[1]];
    }
    if !is_convex(&q) {
        return None;
    }
    Some(q)
}

fn is_convex(q: &[(f32, f32); 4]) -> bool {
    let mut sign = 0f32;
    for i in 0..4 {
        let a = q[i];
        let b = q[(i + 1) % 4];
        let c = q[(i + 2) % 4];
        let cross = (b.0 - a.0) * (c.1 - b.1) - (b.1 - a.1) * (c.0 - b.0);
        if cross.abs() < 1e-3 {
            return false;
        }
        if sign == 0.0 {
            sign = cross.signum();
        } else if cross.signum() != sign {
            return false;
        }
    }
    true
}

fn polygon_area(q: &[(f32, f32); 4]) -> f32 {
    let mut s = 0f32;
    for i in 0..4 {
        let a = q[i];
        let b = q[(i + 1) % 4];
        s += a.0 * b.1 - b.0 * a.1;
    }
    s.abs() / 2.0
}

fn score_quad(field: &GradientField, q: &[(f32, f32); 4], tau: f32) -> Option<QuadCandidate> {
    let (w, h) = (field.w as f32, field.h as f32);
    let margin = 0.02 * w.min(h);
    if q.iter().any(|p| p.0 < -margin || p.1 < -margin || p.0 > w - 1.0 + margin || p.1 > h - 1.0 + margin) {
        return None;
    }
    let area = polygon_area(q);
    let frac = area / (w * h);
    if !(0.05..=0.97).contains(&frac) {
        return None;
    }
    let len = |a: (f32, f32), b: (f32, f32)| ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt();
    let top = len(q[0], q[1]);
    let right = len(q[1], q[2]);
    let bottom = len(q[2], q[3]);
    let left = len(q[3], q[0]);
    let short = (top + bottom) / 2.0;
    let long = (left + right) / 2.0;
    if long < 1.0 {
        return None;
    }
    let ratio = short / long;
    if !(0.56..=0.90).contains(&ratio) {
        return None;
    }
    // Perspective raisonnable : côtés opposés de longueurs comparables.
    if top.min(bottom) / top.max(bottom) < 0.72 || left.min(right) / left.max(right) < 0.72 {
        return None;
    }
    for i in 0..4 {
        let a = q[(i + 3) % 4];
        let b = q[i];
        let c = q[(i + 1) % 4];
        let v1 = (a.0 - b.0, a.1 - b.1);
        let v2 = (c.0 - b.0, c.1 - b.1);
        let cos = (v1.0 * v2.0 + v1.1 * v2.1) / (len(a, b) * len(c, b)).max(1e-3);
        if cos.abs() > 0.50 {
            return None; // angle hors de [60°, 120°]
        }
    }

    let mut supports = [0f32; 4];
    for (i, s) in supports.iter_mut().enumerate() {
        *s = side_support(field, q[i], q[(i + 1) % 4], tau * 0.7);
    }
    let mean = supports.iter().sum::<f32>() / 4.0;
    let min = supports.iter().cloned().fold(1.0, f32::min);
    if min < 0.25 || mean < 0.45 {
        return None;
    }
    let aspect_term = (-((ratio - CARD_ASPECT) / 0.07).powi(2)).exp();
    // Le haut de la carte doit être un côté plutôt horizontal (cadre portrait).
    let top_dir = ((q[1].1 - q[0].1).atan2(q[1].0 - q[0].0)).abs().to_degrees();
    let orient_term = if top_dir <= 50.0 { 1.0 } else { 0.55 };
    let area_term = 0.85 + 0.15 * (frac / 0.35).min(1.0);
    let score = mean * (0.45 + 0.55 * min) * (0.55 + 0.45 * aspect_term) * orient_term * area_term;
    Some(QuadCandidate { corners: *q, score, area })
}

/// Part des points d'un côté (coins arrondis exclus) où un bord aligné est présent.
fn side_support(field: &GradientField, p0: (f32, f32), p1: (f32, f32), tau: f32) -> f32 {
    let dx = p1.0 - p0.0;
    let dy = p1.1 - p0.1;
    let len = (dx * dx + dy * dy).sqrt();
    if len < 8.0 {
        return 0.0;
    }
    let nx = -dy / len;
    let ny = dx / len;
    let n = ((len / 3.0) as usize).clamp(12, 64);
    let mut hit = 0usize;
    for i in 0..n {
        let t = 0.07 + 0.86 * (i as f32 + 0.5) / n as f32;
        let px = p0.0 + dx * t;
        let py = p0.1 + dy * t;
        for o in [0.0f32, -1.0, 1.0, -2.0, 2.0] {
            if let Some((gx, gy, m)) = field.at(px + nx * o, py + ny * o) {
                let proj = (gx * nx + gy * ny).abs();
                if proj >= tau && proj >= 0.88 * m {
                    hit += 1;
                    break;
                }
            }
        }
    }
    hit as f32 / n as f32
}

/// Ajuste chaque côté sur les maxima de gradient voisins (moindres carrés robustes) et
/// recalcule les coins par intersection.
fn refine_quad(field: &GradientField, q: &[(f32, f32); 4]) -> Option<[(f32, f32); 4]> {
    let mut lines = [Line { nx: 0.0, ny: 0.0, rho: 0.0, votes: 0 }; 4];
    for i in 0..4 {
        let p0 = q[i];
        let p1 = q[(i + 1) % 4];
        let dx = p1.0 - p0.0;
        let dy = p1.1 - p0.1;
        let len = (dx * dx + dy * dy).sqrt();
        if len < 8.0 {
            return None;
        }
        let nx = -dy / len;
        let ny = dx / len;
        let n = ((len / 2.0) as usize).clamp(16, 96);
        let mut pts: Vec<(f32, f32)> = Vec::with_capacity(n);
        for k in 0..n {
            let t = 0.08 + 0.84 * (k as f32 + 0.5) / n as f32;
            let px = p0.0 + dx * t;
            let py = p0.1 + dy * t;
            let mut best: Option<(f32, f32)> = None;
            let mut o = -3.0f32;
            while o <= 3.0 {
                if let Some((gx, gy, m)) = field.at(px + nx * o, py + ny * o) {
                    let proj = (gx * nx + gy * ny).abs();
                    if proj >= 0.85 * m && best.is_none_or(|b| proj > b.1) {
                        best = Some((o, proj));
                    }
                }
                o += 0.5;
            }
            if let Some((o, proj)) = best {
                if proj > 20.0 {
                    pts.push((px + nx * o, py + ny * o));
                }
            }
        }
        if pts.len() < 8 {
            return None;
        }
        lines[i] = fit_line_robust(&pts)?;
    }
    let corners = [
        lines[3].intersect(&lines[0])?,
        lines[0].intersect(&lines[1])?,
        lines[1].intersect(&lines[2])?,
        lines[2].intersect(&lines[3])?,
    ];
    // L'affinage ne doit pas déplacer un coin de plus de 4 % de la diagonale.
    let diag = ((q[0].0 - q[2].0).powi(2) + (q[0].1 - q[2].1).powi(2)).sqrt();
    for k in 0..4 {
        let d = ((corners[k].0 - q[k].0).powi(2) + (corners[k].1 - q[k].1).powi(2)).sqrt();
        if d > 0.04 * diag {
            return None;
        }
    }
    if !is_convex(&corners) {
        return None;
    }
    Some(corners)
}

/// Droite des moindres carrés totaux, puis second passage sans les points à plus de 1,2 px.
fn fit_line_robust(pts: &[(f32, f32)]) -> Option<Line> {
    let fit = |p: &[(f32, f32)]| -> Option<Line> {
        if p.len() < 4 {
            return None;
        }
        let n = p.len() as f32;
        let mx = p.iter().map(|q| q.0).sum::<f32>() / n;
        let my = p.iter().map(|q| q.1).sum::<f32>() / n;
        let (mut sxx, mut syy, mut sxy) = (0f32, 0f32, 0f32);
        for q in p {
            let dx = q.0 - mx;
            let dy = q.1 - my;
            sxx += dx * dx;
            syy += dy * dy;
            sxy += dx * dy;
        }
        // Direction principale = vecteur propre de la plus grande valeur propre.
        let theta = 0.5 * (2.0 * sxy).atan2(sxx - syy);
        let (dx, dy) = (theta.cos(), theta.sin());
        let (nx, ny) = (-dy, dx);
        Some(Line { nx, ny, rho: nx * mx + ny * my, votes: p.len() as u32 })
    };
    let first = fit(pts)?;
    let inliers: Vec<(f32, f32)> = pts
        .iter()
        .copied()
        .filter(|q| (first.nx * q.0 + first.ny * q.1 - first.rho).abs() <= 1.2)
        .collect();
    if inliers.len() >= pts.len() / 2 {
        fit(&inliers)
    } else {
        Some(first)
    }
}

fn point_in_quad(q: &[(f32, f32); 4], p: (f32, f32)) -> bool {
    let mut sign = 0f32;
    for i in 0..4 {
        let a = q[i];
        let b = q[(i + 1) % 4];
        let cross = (b.0 - a.0) * (p.1 - a.1) - (b.1 - a.1) * (p.0 - a.0);
        if sign == 0.0 {
            sign = cross.signum();
        } else if cross.signum() != sign && cross.abs() > 1e-3 {
            return false;
        }
    }
    true
}

fn contains(outer: &[(f32, f32); 4], inner: &[(f32, f32); 4]) -> bool {
    inner.iter().all(|&p| point_in_quad(outer, p))
}

/// Vrai si la bande entre `outer` et `inner` a la luminosité du fond situé autour de `outer`,
/// signe d'un plastique transparent (pochette, toploader) plutôt que d'une bordure imprimée.
fn looks_like_clear_plastic(img: &GrayImage, outer: &[(f32, f32); 4], inner: &[(f32, f32); 4]) -> bool {
    let (Some((band_med, _)), Some((out_med, out_spread))) = (sample_band(img, outer, inner), sample_outside(img, outer)) else {
        return false;
    };
    (band_med - out_med).abs() <= 14.0 + out_spread * 0.5
}

fn lerp(a: (f32, f32), b: (f32, f32), t: f32) -> (f32, f32) {
    (a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t)
}

fn sample_px(img: &GrayImage, p: (f32, f32)) -> Option<f32> {
    let x = p.0.round();
    let y = p.1.round();
    if x < 0.0 || y < 0.0 || x >= img.width() as f32 || y >= img.height() as f32 {
        return None;
    }
    let Luma([v]) = *img.get_pixel(x as u32, y as u32);
    Some(v as f32)
}

fn median_spread(mut v: Vec<f32>) -> Option<(f32, f32)> {
    if v.len() < 10 {
        return None;
    }
    v.sort_by(f32::total_cmp);
    let n = v.len();
    Some((v[n / 2], v[(n * 3) / 4] - v[n / 4]))
}

/// Pixels à mi-chemin entre le contour extérieur et le contour intérieur, le long des 4 côtés.
fn sample_band(img: &GrayImage, outer: &[(f32, f32); 4], inner: &[(f32, f32); 4]) -> Option<(f32, f32)> {
    let mut v = Vec::new();
    for i in 0..4 {
        for k in 1..24 {
            let t = k as f32 / 24.0;
            let po = lerp(outer[i], outer[(i + 1) % 4], t);
            let pi = lerp(inner[i], inner[(i + 1) % 4], t);
            for s in [0.35f32, 0.5, 0.65] {
                if let Some(px) = sample_px(img, lerp(po, pi, s)) {
                    v.push(px);
                }
            }
        }
    }
    median_spread(v)
}

/// Pixels juste à l'extérieur du contour (4 % de la taille du quadrilatère).
fn sample_outside(img: &GrayImage, q: &[(f32, f32); 4]) -> Option<(f32, f32)> {
    let cx = q.iter().map(|p| p.0).sum::<f32>() / 4.0;
    let cy = q.iter().map(|p| p.1).sum::<f32>() / 4.0;
    let mut v = Vec::new();
    for i in 0..4 {
        for k in 1..24 {
            let p = lerp(q[i], q[(i + 1) % 4], k as f32 / 24.0);
            let out = (cx + (p.0 - cx) * 1.06, cy + (p.1 - cy) * 1.06);
            if let Some(px) = sample_px(img, out) {
                v.push(px);
            }
        }
    }
    median_spread(v)
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::{Rgb, RgbImage};

    /// Carte jaune à bord net, inclinée de 8°, sur un fond texturé.
    fn synthetic_scene(holder: bool) -> (DynamicImage, [(f32, f32); 4]) {
        let (w, h) = (600u32, 800u32);
        let mut img = RgbImage::from_fn(w, h, |x, y| {
            let n = ((x * 7 + y * 13) % 23) as u8 * 3;
            Rgb([70 + n, 60 + n, 50 + n])
        });
        let ang = 8f32.to_radians();
        let (cw, ch) = (300f32, 300f32 / CARD_ASPECT);
        let (cx, cy) = (310f32, 410f32);
        let rot = |u: f32, v: f32| (cx + u * ang.cos() - v * ang.sin(), cy + u * ang.sin() + v * ang.cos());
        let corners = [
            rot(-cw / 2.0, -ch / 2.0),
            rot(cw / 2.0, -ch / 2.0),
            rot(cw / 2.0, ch / 2.0),
            rot(-cw / 2.0, ch / 2.0),
        ];
        for y in 0..h {
            for x in 0..w {
                let dx = x as f32 - cx;
                let dy = y as f32 - cy;
                let u = dx * ang.cos() + dy * ang.sin();
                let v = -dx * ang.sin() + dy * ang.cos();
                if holder && u.abs() <= cw / 2.0 + 22.0 && v.abs() <= ch / 2.0 + 30.0 {
                    let p = img.get_pixel_mut(x, y);
                    if u.abs() > cw / 2.0 + 18.0 || v.abs() > ch / 2.0 + 26.0 {
                        *p = Rgb([215, 215, 220]);
                    }
                }
                if u.abs() <= cw / 2.0 && v.abs() <= ch / 2.0 {
                    let inner = u.abs() <= cw / 2.0 - 14.0 && v.abs() <= ch / 2.0 - 14.0;
                    let art = ((u * 0.05).sin() * 60.0 + 120.0) as u8;
                    img.put_pixel(x, y, if inner { Rgb([art, 90, 200 - art / 2]) } else { Rgb([235, 205, 40]) });
                }
            }
        }
        (DynamicImage::ImageRgb8(img), corners)
    }

    fn max_corner_error(d: &CardDetection, gt: &[(f32, f32); 4]) -> f32 {
        let q = [d.quad.top_left, d.quad.top_right, d.quad.bottom_right, d.quad.bottom_left];
        q.iter()
            .zip(gt.iter())
            .map(|(a, b)| ((a.x - b.0).powi(2) + (a.y - b.1).powi(2)).sqrt())
            .fold(0.0, f32::max)
    }

    #[test]
    fn finds_tilted_card_on_textured_background() {
        let (img, gt) = synthetic_scene(false);
        let d = detect_card(&img).expect("card detected");
        assert!(max_corner_error(&d, &gt) < 6.0, "{d:?} vs {gt:?}");
        assert!(d.confidence > 0.5);
    }

    #[test]
    fn prefers_card_over_clear_holder_rim() {
        let (img, gt) = synthetic_scene(true);
        let d = detect_card(&img).expect("card detected");
        assert!(max_corner_error(&d, &gt) < 6.0, "{d:?} vs {gt:?}");
    }

    #[test]
    fn luma_rotation_returns_upright_coordinates() {
        let (img, gt) = synthetic_scene(false);
        // Plan « capteur » : la scène tournée de 90° dans l'autre sens.
        let sensor = imageops::rotate270(&img.to_luma8());
        let (w, h) = sensor.dimensions();
        let d = detect_card_luma(w, h, w, sensor.as_raw(), 90).expect("card detected");
        assert!(max_corner_error(&d, &gt) < 6.0, "{d:?} vs {gt:?}");
    }

    #[test]
    fn rejects_empty_scene() {
        let img = DynamicImage::ImageRgb8(RgbImage::from_pixel(640, 480, Rgb([128, 128, 128])));
        assert!(detect_card(&img).is_none());
    }

    #[test]
    fn luma_plane_with_row_padding_matches_gray_path() {
        let (img, _) = synthetic_scene(false);
        let gray = img.to_luma8();
        let (w, h) = gray.dimensions();
        let stride = w + 16;
        let mut plane = vec![0u8; (stride * h) as usize];
        for y in 0..h {
            for x in 0..w {
                plane[(y * stride + x) as usize] = gray.get_pixel(x, y)[0];
            }
        }
        let a = detect_card_gray(&gray).unwrap();
        let b = detect_card_luma(w, h, stride, &plane, 0).unwrap();
        assert_eq!(a.quad, b.quad);
    }
}
