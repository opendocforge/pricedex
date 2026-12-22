//! Empreinte visuelle apprise et repérage de la carte guidé par le catalogue.
//!
//! Chaque carte du catalogue est résumée en 64 octets : une miniature 16 × 22 (luminance et
//! couleur, sans le niveau moyen) projetée sur les 64 directions qui séparent le mieux les cartes
//! entre elles tout en bougeant le moins quand la photo est mal cadrée, à l'ombre ou barrée d'un
//! reflet (analyse discriminante, `scripts/visual-index/`). Aucune image n'est reconstituable.
//!
//! Le fichier `data/visual-index.bin` est compilé dans la bibliothèque : le scanner marche hors
//! ligne, sans rien à installer sur le téléphone.

use std::sync::OnceLock;

use image::{imageops, DynamicImage, GenericImageView, GrayImage, Luma, RgbImage};

use crate::rectify::{homography_from_unit, CardQuad, Point2f};
use crate::{detect_card_hypotheses, detect_card_hypotheses_gray, guide_frame_quad};

const MAGIC: &[u8; 4] = b"PVI1";
/// Échelle des coordonnées stockées en 8 bits.
const VEC_SCALE: f32 = 127.0 / 0.6;
/// Vue intermédiaire de la carte ; chaque case de la miniature moyenne 4 × 4 points.
const VIEW_W: usize = 64;
const VIEW_H: usize = 88;
/// Largeur de la carte, en pixels, dans l'image réduite où l'on prélève les vues.
const SAMPLE_CARD_W: f32 = 112.0;

/// Empreinte d'une vue de carte (norme 1).
pub type Signature = Vec<f32>;

pub struct VisualIndex {
    grid_w: usize,
    grid_h: usize,
    dim: usize,
    mean: Vec<f32>,
    /// Une ligne par caractéristique, `dim` colonnes.
    projection: Vec<f32>,
    /// Empreintes FNV-1a des identifiants, triées.
    ids: Vec<u64>,
    vectors: Vec<i8>,
    norms: Vec<f32>,
}

/// Une carte du catalogue et sa ressemblance avec la photo (1 = identique).
#[derive(Debug, Clone, Copy, PartialEq)]
pub struct VisualMatch {
    pub position: usize,
    pub similarity: f32,
}

impl VisualIndex {
    /// Index livré avec l'app.
    pub fn embedded() -> &'static VisualIndex {
        static INDEX: OnceLock<VisualIndex> = OnceLock::new();
        INDEX.get_or_init(|| {
            Self::parse(include_bytes!("../data/visual-index.bin")).expect("index visuel embarqué illisible")
        })
    }

    /// Index des produits scellés livré avec l'app.
    pub fn embedded_sealed() -> &'static VisualIndex {
        static INDEX: OnceLock<VisualIndex> = OnceLock::new();
        INDEX.get_or_init(|| {
            Self::parse(include_bytes!("../data/sealed-index.bin")).expect("index des scellés embarqué illisible")
        })
    }

    pub fn parse(bytes: &[u8]) -> Option<Self> {
        let mut r = Reader { bytes, at: 0 };
        if r.take(4)? != MAGIC {
            return None;
        }
        let grid_w = r.u16()? as usize;
        let grid_h = r.u16()? as usize;
        let dim = r.u16()? as usize;
        r.u16()?;
        let count = r.u32()? as usize;
        if grid_w == 0 || grid_h == 0 || dim == 0 || !VIEW_W.is_multiple_of(grid_w) || !VIEW_H.is_multiple_of(grid_h) {
            return None;
        }
        let features = grid_w * grid_h * 3;
        let mean = r.f32s(features)?;
        let scales = r.f32s(dim)?;
        let raw = r.take(features.checked_mul(dim)?.checked_mul(2)?)?;
        let projection = raw
            .as_chunks::<2>().0.iter()
            .enumerate()
            .map(|(i, b)| f32::from(i16::from_le_bytes([b[0], b[1]])) * scales[i % dim])
            .collect();
        let ids: Vec<u64> = r
            .take(count.checked_mul(8)?)?
            .as_chunks::<8>().0.iter()
            .map(|b| u64::from_le_bytes(*b))
            .collect();
        let vectors: Vec<i8> = r.take(count.checked_mul(dim)?)?.iter().map(|&b| b as i8).collect();
        let norms = norms_of(&vectors, dim);
        Some(Self { grid_w, grid_h, dim, mean, projection, ids, vectors, norms })
    }

    /// Fichier relisible par [`Self::parse`], sans l'empreinte de `stale` (images corrigées) et avec
    /// ces vecteurs en plus (cartes nouvelles).
    pub fn with_added(source: &[u8], stale: &[String], added: &[(String, Signature)]) -> Option<Vec<u8>> {
        let index = Self::parse(source)?;
        let stale: Vec<u64> = stale.iter().map(|id| id_key(id)).collect();
        let mut rows: Vec<(u64, Vec<i8>)> =
            index.ids.iter().copied().zip(index.vectors.chunks_exact(index.dim).map(<[i8]>::to_vec)).collect();
        rows.retain(|(key, _)| !stale.contains(key));
        for (id, signature) in added {
            if signature.len() == index.dim && (index.position(id).is_none() || stale.contains(&id_key(id))) {
                rows.push((id_key(id), quantize(signature)));
            }
        }
        rows.sort_by_key(|r| r.0);
        rows.dedup_by_key(|r| r.0);
        let features = index.grid_w * index.grid_h * 3;
        let head = 16 + features * 4 + index.dim * 4 + features * index.dim * 2;
        let mut out = source[..head].to_vec();
        out[12..16].copy_from_slice(&(rows.len() as u32).to_le_bytes());
        for (id, _) in &rows {
            out.extend_from_slice(&id.to_le_bytes());
        }
        for (_, v) in &rows {
            out.extend(v.iter().map(|&x| x as u8));
        }
        Some(out)
    }

    /// Cet index avec les cartes arrivées depuis la version de l'app. Un vecteur d'une autre taille
    /// (index d'une autre génération) est ignoré.
    pub fn extended(&self, added: impl IntoIterator<Item = (String, Vec<u8>)>) -> Self {
        let known: Vec<(u64, &[i8])> = self.ids.iter().copied().zip(self.vectors.chunks_exact(self.dim)).collect();
        let fresh: Vec<(u64, Vec<i8>)> = added
            .into_iter()
            .filter(|(id, v)| v.len() == self.dim && self.position(id).is_none())
            .map(|(id, v)| (id_key(&id), v.into_iter().map(|b| b as i8).collect()))
            .collect();
        let mut rows = known;
        rows.extend(fresh.iter().map(|(id, v)| (*id, v.as_slice())));
        rows.sort_by_key(|r| r.0);
        rows.dedup_by_key(|r| r.0);
        let vectors: Vec<i8> = rows.iter().flat_map(|(_, v)| v.iter().copied()).collect();
        Self {
            grid_w: self.grid_w,
            grid_h: self.grid_h,
            dim: self.dim,
            mean: self.mean.clone(),
            projection: self.projection.clone(),
            ids: rows.iter().map(|r| r.0).collect(),
            norms: norms_of(&vectors, self.dim),
            vectors,
        }
    }

    pub fn len(&self) -> usize {
        self.ids.len()
    }

    pub fn is_empty(&self) -> bool {
        self.ids.is_empty()
    }

    pub fn position(&self, card_id: &str) -> Option<usize> {
        self.ids.binary_search(&id_key(card_id)).ok()
    }

    /// Empreinte enregistrée d'une carte.
    pub fn vector(&self, position: usize) -> Signature {
        let n = self.norms[position];
        self.vectors[position * self.dim..(position + 1) * self.dim].iter().map(|&v| f32::from(v) / n).collect()
    }

    /// Empreinte d'une image de carte déjà recadrée (image officielle, carte redressée).
    pub fn signature_of(&self, card: &DynamicImage) -> Signature {
        let view = card.resize_exact(VIEW_W as u32, VIEW_H as u32, imageops::FilterType::Triangle).to_rgb8();
        self.signature(view.as_raw())
    }

    /// Empreinte d'une vue 64 × 88 en RGB.
    fn signature(&self, view: &[u8]) -> Signature {
        let (bw, bh) = (VIEW_W / self.grid_w, VIEW_H / self.grid_h);
        let cells = self.grid_w * self.grid_h;
        let mut sums = vec![0u32; cells * 3];
        for y in 0..VIEW_H {
            let row = &view[y * VIEW_W * 3..(y + 1) * VIEW_W * 3];
            for (x, px) in row.as_chunks::<3>().0.iter().enumerate() {
                let c = (y / bh * self.grid_w + x / bw) * 3;
                sums[c] += u32::from(px[0]);
                sums[c + 1] += u32::from(px[1]);
                sums[c + 2] += u32::from(px[2]);
            }
        }
        let area = (bw * bh) as f32;
        let mut features = vec![0f32; cells * 3];
        for (i, s) in sums.as_chunks::<3>().0.iter().enumerate() {
            let (r, g, b) = (s[0] as f32 / area, s[1] as f32 / area, s[2] as f32 / area);
            let y = 0.299 * r + 0.587 * g + 0.114 * b;
            features[i] = y;
            features[cells + i] = b - y;
            features[2 * cells + i] = r - y;
        }
        for (plane, weight) in features.chunks_exact_mut(cells).zip([1.0f32, 0.7, 0.7]) {
            let mean = plane.iter().sum::<f32>() / cells as f32;
            for v in plane.iter_mut() {
                *v = (*v - mean) * weight;
            }
        }
        normalize(&mut features);
        let mut out = vec![0f32; self.dim];
        for ((f, m), row) in features.iter().zip(&self.mean).zip(self.projection.chunks_exact(self.dim)) {
            let d = f - m;
            for (o, w) in out.iter_mut().zip(row) {
                *o += d * w;
            }
        }
        normalize(&mut out);
        out
    }

    pub fn similarity(&self, position: usize, signature: &Signature) -> f32 {
        let v = &self.vectors[position * self.dim..(position + 1) * self.dim];
        v.iter().zip(signature).map(|(&a, &b)| f32::from(a) * b).sum::<f32>() / self.norms[position]
    }

    /// Ressemblance de chaque carte de l'index avec la photo.
    pub fn similarities(&self, signature: &Signature) -> Vec<f32> {
        let q = quantize(signature);
        let q_norm = (q.iter().map(|&x| i32::from(x) * i32::from(x)).sum::<i32>() as f32).sqrt().max(1.0);
        self.vectors
            .chunks_exact(self.dim)
            .zip(&self.norms)
            .map(|(v, n)| v.iter().zip(&q).map(|(&a, &b)| i32::from(i16::from(a) * i16::from(b))).sum::<i32>() as f32 / (n * q_norm))
            .collect()
    }

    /// Les `k` cartes les plus ressemblantes, la meilleure d'abord.
    pub fn nearest(&self, signature: &Signature, k: usize) -> Vec<VisualMatch> {
        let mut top: Vec<VisualMatch> = Vec::with_capacity(k + 1);
        for (position, similarity) in self.similarities(signature).into_iter().enumerate() {
            if top.len() < k || top.last().is_some_and(|l| similarity > l.similarity) {
                let at = top.partition_point(|m| m.similarity >= similarity);
                top.insert(at, VisualMatch { position, similarity });
                top.truncate(k);
            }
        }
        top
    }
}

struct Reader<'a> {
    bytes: &'a [u8],
    at: usize,
}

impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> Option<&'a [u8]> {
        let out = self.bytes.get(self.at..self.at.checked_add(n)?)?;
        self.at += n;
        Some(out)
    }
    fn u16(&mut self) -> Option<u16> {
        self.take(2).map(|b| u16::from_le_bytes([b[0], b[1]]))
    }
    fn u32(&mut self) -> Option<u32> {
        self.take(4).map(|b| u32::from_le_bytes([b[0], b[1], b[2], b[3]]))
    }
    fn f32s(&mut self, n: usize) -> Option<Vec<f32>> {
        Some(self.take(n.checked_mul(4)?)?.as_chunks::<4>().0.iter().map(|b| f32::from_le_bytes([b[0], b[1], b[2], b[3]])).collect())
    }
}

/// FNV-1a 64 bits de l'identifiant de la carte.
fn id_key(card_id: &str) -> u64 {
    card_id.bytes().fold(0xcbf2_9ce4_8422_2325, |h, b| (h ^ u64::from(b)).wrapping_mul(0x100_0000_01b3))
}

/// Empreinte telle qu'elle est stockée et publiée : un octet signé par direction.
pub fn stored_signature(signature: &Signature) -> Vec<u8> {
    quantize(signature).into_iter().map(|v| v as u8).collect()
}

fn norms_of(vectors: &[i8], dim: usize) -> Vec<f32> {
    vectors
        .chunks_exact(dim)
        .map(|v| (v.iter().map(|&x| i32::from(x) * i32::from(x)).sum::<i32>() as f32).sqrt().max(1.0))
        .collect()
}

fn quantize(v: &Signature) -> Vec<i8> {
    v.iter().map(|x| (x * VEC_SCALE).round().clamp(-127.0, 127.0) as i8).collect()
}

fn normalize(v: &mut [f32]) {
    let n = v.iter().map(|x| x * x).sum::<f32>().sqrt().max(1e-6);
    v.iter_mut().for_each(|x| *x /= n);
}

// ---------------------------------------------------------------------------------------------
// Repérage guidé par le catalogue

/// Position de la carte dans la photo, confirmée par le catalogue.
#[derive(Debug, Clone)]
pub struct GuidedLocation {
    /// Coins de la carte telle qu'elle se lit (le haut-gauche de la carte d'abord).
    pub quad: CardQuad,
    /// Bord physique d'une carte nue posée devant l'appareil, pour mesurer son centrage. Pour une
    /// carte en pochette ou en étui, `quad` est plus sûr.
    pub edge: CardQuad,
    pub signature: Signature,
    pub best: Option<VisualMatch>,
    /// Faux si aucun contour n'a été trouvé (repli sur le cadre central).
    pub detected: bool,
    pub confidence: f32,
}

type Corners = [(f32, f32); 4];

/// Photo réduite, pour prélever vite des vues de la carte.
struct Sampler {
    img: RgbImage,
    scale: f32,
}

impl Sampler {
    fn new(photo: &DynamicImage, card_width: f32) -> Self {
        let scale = (SAMPLE_CARD_W / card_width.max(1.0)).min(1.0);
        let (w, h) = photo.dimensions();
        let (sw, sh) = (((w as f32 * scale).round() as u32).max(8), ((h as f32 * scale).round() as u32).max(8));
        let img = if scale < 1.0 {
            imageops::thumbnail(&photo.to_rgb8(), sw, sh)
        } else {
            photo.to_rgb8()
        };
        Self { scale: sw as f32 / w as f32, img }
    }

    fn view(&self, q: &Corners, out: &mut [u8]) -> bool {
        let p = |i: usize| Point2f { x: (q[i].0 + 0.5) * self.scale - 0.5, y: (q[i].1 + 0.5) * self.scale - 0.5 };
        let quad = CardQuad { top_left: p(0), top_right: p(1), bottom_right: p(2), bottom_left: p(3) };
        let Some(m) = homography_from_unit(&quad) else { return false };
        let (w, h) = (self.img.width() as i32, self.img.height() as i32);
        let raw = self.img.as_raw();
        for y in 0..VIEW_H {
            let v = (y as f32 + 0.5) / VIEW_H as f32;
            for x in 0..VIEW_W {
                let u = (x as f32 + 0.5) / VIEW_W as f32;
                let d = m[6] * u + m[7] * v + 1.0;
                let sx = ((m[0] * u + m[1] * v + m[2]) / d).clamp(0.0, (w - 1) as f32);
                let sy = ((m[3] * u + m[4] * v + m[5]) / d).clamp(0.0, (h - 1) as f32);
                let (x0, y0) = (sx as i32, sy as i32);
                let (fx, fy) = (sx - x0 as f32, sy - y0 as f32);
                let (x1, y1) = ((x0 + 1).min(w - 1), (y0 + 1).min(h - 1));
                let at = |xx: i32, yy: i32, c: usize| f32::from(raw[((yy * w + xx) * 3) as usize + c]);
                let o = (y * VIEW_W + x) * 3;
                for c in 0..3 {
                    let top = at(x0, y0, c) * (1.0 - fx) + at(x1, y0, c) * fx;
                    let bottom = at(x0, y1, c) * (1.0 - fx) + at(x1, y1, c) * fx;
                    out[o + c] = (top * (1.0 - fy) + bottom * fy) as u8;
                }
            }
        }
        true
    }
}

fn corners(q: &CardQuad) -> Corners {
    [q.top_left, q.top_right, q.bottom_right, q.bottom_left].map(|p| (p.x, p.y))
}

fn to_quad(q: &Corners) -> CardQuad {
    let p = |i: usize| Point2f { x: q[i].0, y: q[i].1 };
    CardQuad { top_left: p(0), top_right: p(1), bottom_right: p(2), bottom_left: p(3) }
}

fn width_of(q: &Corners) -> f32 {
    let side = |a: (f32, f32), b: (f32, f32)| ((a.0 - b.0).powi(2) + (a.1 - b.1).powi(2)).sqrt();
    (side(q[0], q[1]) + side(q[2], q[3])) / 2.0
}

/// La même zone lue tête en bas.
fn turned(q: &Corners) -> Corners {
    [q[2], q[3], q[0], q[1]]
}

/// Écart aux proportions d'une carte (63 × 88, diagonales égales) : 0 pour une carte vue de face.
/// L'ajustement d'une carte absente du catalogue vers une autre l'étire ; celui de la bonne, non.
fn deformation(q: &Corners) -> f32 {
    let side = |a: usize, b: usize| (q[a].0 - q[b].0).hypot(q[a].1 - q[b].1).max(1e-3);
    let stretch = (side(1, 2) + side(3, 0)) / (side(0, 1) + side(2, 3)) * (63.0 / 88.0);
    stretch.ln().abs() + (side(0, 2) / side(1, 3)).ln().abs()
}

/// Ce qu'une déformation retire à la ressemblance. Un téléphone un peu penché ne coûte rien.
fn stretch_cost(q: &Corners) -> f32 {
    0.5 * (deformation(q) - 0.04).max(0.0)
}

/// Déplace les coins `moves` de (dx, dy), en fractions de la largeur, dans le repère de la carte.
fn shifted(q: &Corners, moves: &[usize], dx: f32, dy: f32) -> Corners {
    let w = width_of(q);
    let (ax, ay) = (q[1].0 - q[0].0 + q[2].0 - q[3].0, q[1].1 - q[0].1 + q[2].1 - q[3].1);
    let n = (ax * ax + ay * ay).sqrt().max(1e-3);
    let (ux, uy) = (ax / n, ay / n);
    let mut out = *q;
    for &i in moves {
        out[i].0 += (dx * ux - dy * uy) * w;
        out[i].1 += (dx * uy + dy * ux) * w;
    }
    out
}

fn rotated(q: &Corners, angle: f32) -> Corners {
    let c = q.iter().fold((0.0, 0.0), |a, p| (a.0 + p.0 / 4.0, a.1 + p.1 / 4.0));
    let (sin, cos) = angle.sin_cos();
    q.map(|p| (c.0 + (p.0 - c.0) * cos - (p.1 - c.1) * sin, c.1 + (p.0 - c.0) * sin + (p.1 - c.1) * cos))
}

fn scaled(q: &Corners, f: f32) -> Corners {
    let c = q.iter().fold((0.0, 0.0), |a, p| (a.0 + p.0 / 4.0, a.1 + p.1 / 4.0));
    q.map(|p| (c.0 + (p.0 - c.0) * f, c.1 + (p.1 - c.1) * f))
}

/// En dessous, la meilleure piste n'est probablement pas la bonne carte.
const PLAUSIBLE_SIMILARITY: f32 = 0.78;
/// Ressemblance au-delà de laquelle une piste est sûre : sur les photos d'essai, une vraie carte
/// bien cadrée dépasse 0,88 et la meilleure fausse piste plafonne à 0,77.
const SURE_SIMILARITY: f32 = 0.86;
/// Ressemblance à partir de laquelle l'ajustement est assez précis pour mesurer le centrage. En
/// dessous, il a pu déformer une carte absente du catalogue vers une autre.
const ALIGNED_SIMILARITY: f32 = 0.93;

/// Cherche la carte dans la photo : chaque contour possible (bord, bordure imprimée, pochette,
/// toploader), à l'endroit et tête en bas, est comparé au catalogue, puis les coins des meilleures
/// pistes sont ajustés tant que l'image ressemble davantage à la carte supposée. Une vraie carte
/// finit par coller ; une fausse piste plafonne, et l'on cherche alors les contours autrement :
/// écart au fond, couleurs, puis tout le cadre de visée.
pub fn locate_guided(photo: &DynamicImage, index: &VisualIndex) -> GuidedLocation {
    locate_guided_in(photo, index, &guide_frame_quad(photo.width(), photo.height()))
}

/// Comme [`locate_guided`], avec l'endroit et la taille où la carte est attendue.
pub fn locate_guided_in(photo: &DynamicImage, index: &VisualIndex, guide: &CardQuad) -> GuidedLocation {
    let (pw, ph) = photo.dimensions();
    let guide = corners(guide);
    let hypotheses = detect_card_hypotheses(photo, 6);
    let confidence = hypotheses.first().map_or(0.0, |h| h.confidence);
    let mut outlines: Vec<Corners> = hypotheses.iter().map(|h| corners(&h.quad)).collect();

    let mut best = follow(photo, index, &outlines, &[1.0, 1.06, 0.94, 1.12, 0.88, 0.82]);
    let mut detected = best.is_some();
    let sure = |t: &Option<Track>| t.as_ref().is_some_and(|t| t.similarity >= SURE_SIMILARITY);
    if !sure(&best) {
        let mut colour: Vec<Corners> = Vec::new();
        for plane in colour_planes(photo) {
            colour.extend(detect_card_hypotheses_gray(&plane, 3).iter().map(|h| corners(&h.quad)));
        }
        let scale = pw.max(ph) as f32 / PLANE_SIDE as f32;
        if scale > 1.0 {
            colour.iter_mut().flatten().for_each(|p| *p = (p.0 * scale, p.1 * scale));
        }
        let found = follow(photo, index, &colour, &[1.0, 1.06, 0.94, 0.85]);
        outlines.extend(colour);
        detected |= found.is_some();
        best = better(best, found);
    }
    if !sure(&best) {
        // Sans contour net : la carte est dans le cadre que vise l'utilisateur, à peu près droite.
        let mut grid = Vec::new();
        for f in [0.62f32, 0.74, 0.88, 1.05, 1.26] {
            for (dx, dy) in GRID {
                for turn in [-0.15f32, 0.0, 0.15] {
                    // Pas proportionnel à la taille de la carte.
                    grid.push(rotated(&shifted(&scaled(&guide, f), &[0, 1, 2, 3], dx, dy), turn));
                }
            }
        }
        let found = follow(photo, index, &grid, &[1.0]);
        if sure(&found) {
            detected = true;
        }
        best = better(best, found);
    }

    // Trop peu ressemblante pour être une carte du catalogue : on s'en tient au contour.
    let outline = outlines.first().copied();
    let (fitted, similarity) = match (best, outline) {
        (Some(t), _) if t.similarity >= PLAUSIBLE_SIMILARITY => (t.quad, t.similarity),
        (_, Some(q)) => (q, 0.0),
        (Some(t), None) => (t.quad, t.similarity),
        (None, None) => (guide, 0.0),
    };
    let sampler = Sampler::new(photo, width_of(&fitted));
    let mut view = vec![0u8; VIEW_W * VIEW_H * 3];
    sampler.view(&fitted, &mut view);
    let signature = index.signature(&view);
    let best = index.nearest(&signature, 1).into_iter().next();
    let snapped = nearest_outline(&fitted, &outlines);
    let edge = snapped
        .or(outline.filter(|_| similarity < ALIGNED_SIMILARITY).map(|q| same_way_up(&fitted, q)))
        .unwrap_or(fitted);
    GuidedLocation {
        quad: to_quad(&snapped.unwrap_or(fitted)),
        edge: to_quad(&edge),
        signature,
        best,
        detected,
        confidence,
    }
}

/// Le contour, retourné si besoin pour que son haut soit celui de la carte ajustée.
fn same_way_up(fitted: &Corners, outline: Corners) -> Corners {
    let up = |q: &Corners| (q[0].0 + q[1].0 - q[2].0 - q[3].0, q[0].1 + q[1].1 - q[2].1 - q[3].1);
    let (a, b) = (up(fitted), up(&outline));
    if a.0 * b.0 + a.1 * b.1 < 0.0 {
        turned(&outline)
    } else {
        outline
    }
}

/// Contour relevé dans la photo le plus proche du cadrage retenu : le bord réel de la carte, dont
/// dépend la mesure du centrage. L'ajustement au catalogue, lui, dit lequel des contours est la
/// carte (et non la pochette ou la bordure imprimée) et dans quel sens elle est.
fn nearest_outline(fitted: &Corners, outlines: &[Corners]) -> Option<Corners> {
    let gap = |q: &Corners| {
        q.iter().zip(fitted).map(|(a, b)| (a.0 - b.0).hypot(a.1 - b.1)).fold(0.0, f32::max) / width_of(fitted)
    };
    outlines
        .iter()
        .flat_map(|q| [*q, turned(q)])
        .map(|q| (gap(&q), q))
        .filter(|(g, _)| *g < 0.05)
        .min_by(|a, b| a.0.total_cmp(&b.0))
        .map(|(_, q)| q)
}

/// Centres essayés autour du viseur, en largeurs de carte.
const GRID: [(f32, f32); 13] = [
    (0.0, 0.0),
    (0.13, 0.0),
    (-0.13, 0.0),
    (0.0, 0.13),
    (0.0, -0.13),
    (0.13, 0.13),
    (-0.13, 0.13),
    (0.13, -0.13),
    (-0.13, -0.13),
    (0.0, 0.28),
    (0.0, -0.28),
    (0.28, 0.0),
    (-0.28, 0.0),
];

/// Une carte supposée, et les coins où la photo lui ressemble le plus.
struct Track {
    card: usize,
    quad: Corners,
    similarity: f32,
}

fn better(a: Option<Track>, b: Option<Track>) -> Option<Track> {
    match (a, b) {
        (Some(a), Some(b)) => Some(if b.similarity > a.similarity { b } else { a }),
        (a, b) => a.or(b),
    }
}

/// Ce que l'ajustement peut déplacer : la carte entière, ses côtés, ou ses côtés et ses coins.
#[derive(Clone, Copy, PartialEq)]
enum Moves {
    Whole,
    Sides,
    Corners,
}

const STEPS: [(f32, f32); 4] = [(1.0, 0.0), (-1.0, 0.0), (0.0, 1.0), (0.0, -1.0)];

/// Les quatre côtés, poussés vers l'extérieur ou l'intérieur.
const SIDES: [([usize; 2], f32, f32); 8] = [
    ([0, 1], 0.0, 1.0),
    ([0, 1], 0.0, -1.0),
    ([2, 3], 0.0, 1.0),
    ([2, 3], 0.0, -1.0),
    ([0, 3], 1.0, 0.0),
    ([0, 3], -1.0, 0.0),
    ([1, 2], 1.0, 0.0),
    ([1, 2], -1.0, 0.0),
];

/// Ce que l'on cherche : ce que coûte une déformation, et s'il faut aussi regarder tête en bas.
#[derive(Clone, Copy)]
struct Shape {
    cost: fn(&Corners) -> f32,
    flips: &'static [bool],
}

const CARD: Shape = Shape { cost: stretch_cost, flips: &[false, true] };
/// Une boîte se photographie à l'endroit, et ses proportions ne sont pas connues d'avance.
const PRODUCT: Shape = Shape { cost: skew_cost, flips: &[false] };

/// Compare chaque départ au catalogue et ajuste les coins des meilleures pistes.
fn follow(photo: &DynamicImage, index: &VisualIndex, starts: &[Corners], scales: &[f32]) -> Option<Track> {
    follow_all(photo, index, starts, scales, CARD).into_iter().next()
}

/// Les trois meilleures pistes, la plus ressemblante d'abord.
fn follow_all(photo: &DynamicImage, index: &VisualIndex, starts: &[Corners], scales: &[f32], shape: Shape) -> Vec<Track> {
    let Some(width) = starts.iter().map(width_of).reduce(f32::min) else { return Vec::new() };
    let sampler = Sampler::new(photo, width);
    let mut view = vec![0u8; VIEW_W * VIEW_H * 3];
    let mut look = |q: &Corners| sampler.view(q, &mut view).then(|| index.signature(&view));

    let mut tracks: Vec<Track> = Vec::new();
    for (rank, start) in starts.iter().enumerate() {
        // Les premiers contours sont les plus probables : on les essaie à toutes les tailles.
        let scales = if rank < 2 { scales } else { &scales[..scales.len().min(2)] };
        for &f in scales {
            for &flip in shape.flips {
                let q = if flip { turned(&scaled(start, f)) } else { scaled(start, f) };
                let Some(signature) = look(&q) else { continue };
                let cost = (shape.cost)(&q);
                for mut m in index.nearest(&signature, 3) {
                    m.similarity -= cost;
                    match tracks.iter_mut().find(|t| t.card == m.position) {
                        Some(t) if t.similarity >= m.similarity => {}
                        Some(t) => (t.quad, t.similarity) = (q, m.similarity),
                        None => tracks.push(Track { card: m.position, quad: q, similarity: m.similarity }),
                    }
                }
            }
        }
    }
    let best_first = |tracks: &mut Vec<Track>, keep: usize| {
        tracks.sort_by(|a, b| b.similarity.total_cmp(&a.similarity));
        tracks.truncate(keep);
    };
    best_first(&mut tracks, if starts.len() > 20 { 40 } else { 14 });

    let mut climb = |t: &mut Track, step: f32, moves: Moves| {
        for _ in 0..4 {
            let before = t.similarity;
            let mut attempt = |t: &mut Track, q: Corners| {
                if let Some(s) = look(&q).map(|s| index.similarity(t.card, &s) - (shape.cost)(&q)) {
                    if s > t.similarity {
                        (t.quad, t.similarity) = (q, s);
                    }
                }
            };
            if moves == Moves::Whole {
                for (dx, dy) in STEPS {
                    let q = shifted(&t.quad, &[0, 1, 2, 3], dx * step, dy * step);
                    attempt(t, q);
                }
                for f in [1.0 + step, 1.0 / (1.0 + step)] {
                    let q = scaled(&t.quad, f);
                    attempt(t, q);
                }
                for turn in [step, -step] {
                    let q = rotated(&t.quad, turn);
                    attempt(t, q);
                }
            } else {
                for (side, dx, dy) in SIDES {
                    let q = shifted(&t.quad, &side, dx * step, dy * step);
                    attempt(t, q);
                }
            }
            if moves == Moves::Corners {
                for corner in 0..4 {
                    for (dx, dy) in STEPS {
                        let q = shifted(&t.quad, &[corner], dx * step, dy * step);
                        attempt(t, q);
                    }
                }
            }
            if t.similarity - before < 0.002 {
                break;
            }
        }
    };
    for t in &mut tracks {
        climb(t, 0.05, Moves::Whole);
    }
    best_first(&mut tracks, 10);
    for t in &mut tracks {
        climb(t, 0.04, Moves::Sides);
        climb(t, 0.02, Moves::Sides);
    }
    best_first(&mut tracks, 3);
    for t in &mut tracks {
        climb(t, 0.02, Moves::Corners);
        climb(t, 0.008, Moves::Corners);
    }
    best_first(&mut tracks, 3);
    tracks
}

/// Produit scellé trouvé dans une photo.
pub struct ProductView {
    pub quad: CardQuad,
    /// Ressemblance de chaque produit de l'index, dans l'ordre de ses positions.
    pub similarities: Vec<f32>,
}

/// Cherche dans la photo une boîte, un booster ou une tin de l'index des scellés : des cadres de
/// toutes formes, au centre de la photo, sont comparés au catalogue puis ajustés.
pub fn locate_product(photo: &DynamicImage, index: &VisualIndex) -> Option<ProductView> {
    let (pw, ph) = (photo.width() as f32, photo.height() as f32);
    let mut starts = Vec::new();
    for aspect in [0.5f32, 0.6, 0.72, 0.86, 1.05, 1.3, 1.7] {
        // La plus grande boîte de cette forme qui tient dans la photo.
        let (w, h) = if pw / ph > aspect { (ph * aspect, ph) } else { (pw, pw / aspect) };
        for size in [0.5f32, 0.64, 0.8, 0.96] {
            let (w, h) = (w * size, h * size);
            for (dx, dy) in GRID {
                let (cx, cy) = (pw / 2.0 + dx * w, ph / 2.0 + dy * w);
                let (x0, x1, y0, y1) = (cx - w / 2.0, cx + w / 2.0, cy - h / 2.0, cy + h / 2.0);
                starts.push([(x0, y0), (x1, y0), (x1, y1), (x0, y1)]);
            }
        }
    }
    let tracks = follow_all(photo, index, &starts, &[1.0], PRODUCT);
    let sampler = Sampler::new(photo, width_of(&tracks.first()?.quad));
    let mut view = vec![0u8; VIEW_W * VIEW_H * 3];
    let mut similarities = vec![0f32; index.len()];
    for t in &tracks {
        if sampler.view(&t.quad, &mut view) {
            for (best, s) in similarities.iter_mut().zip(index.similarities(&index.signature(&view))) {
                *best = best.max(s);
            }
        }
    }
    Some(ProductView { quad: to_quad(&tracks[0].quad), similarities })
}

/// Coût d'un cadre qui n'est plus un rectangle vu presque de face.
fn skew_cost(q: &Corners) -> f32 {
    let side = |a: usize, b: usize| (q[a].0 - q[b].0).hypot(q[a].1 - q[b].1).max(1e-3);
    let skew = (side(0, 2) / side(1, 3)).ln().abs() + (side(0, 1) / side(3, 2)).ln().abs() + (side(0, 3) / side(1, 2)).ln().abs();
    let aspect = ((side(0, 1) + side(3, 2)) / (side(0, 3) + side(1, 2)) / 0.95).ln().abs();
    0.4 * (skew - 0.2).max(0.0) + 0.5 * (aspect - 0.9).max(0.0)
}

const PLANE_SIDE: u32 = 512;

/// Images où une carte de même clarté que le fond se détache quand même : écart à la couleur du
/// pourtour de la photo, puis rouge et bleu moins la luminance.
fn colour_planes(photo: &DynamicImage) -> [GrayImage; 3] {
    let (w, h) = photo.dimensions();
    let f = (PLANE_SIDE as f32 / w.max(h) as f32).min(1.0);
    let (w, h) = (((w as f32 * f).round() as u32).max(64), ((h as f32 * f).round() as u32).max(64));
    let small = imageops::blur(&imageops::thumbnail(&photo.to_rgb8(), w, h), 0.8);
    let edge = (w.min(h) / 24).max(2);
    let mut border: [Vec<u8>; 3] = Default::default();
    for (x, y, p) in small.enumerate_pixels() {
        if x < edge || y < edge || x >= w - edge || y >= h - edge {
            for c in 0..3 {
                border[c].push(p[c]);
            }
        }
    }
    let background = border.map(|mut v| {
        v.sort_unstable();
        f32::from(v[v.len() / 2])
    });
    let plane = |value: &dyn Fn([f32; 3]) -> f32| {
        GrayImage::from_fn(w, h, |x, y| {
            Luma([value(small.get_pixel(x, y).0.map(f32::from)).clamp(0.0, 255.0) as u8])
        })
    };
    let luma = |p: [f32; 3]| 0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2];
    [
        plane(&|p| (0..3).map(|c| (p[c] - background[c]).abs()).sum::<f32>()),
        plane(&|p| 128.0 + 1.6 * (p[0] - luma(p))),
        plane(&|p| 128.0 + 1.6 * (p[2] - luma(p))),
    ]
}

#[cfg(test)]
mod tests {
    use super::*;
    use image::Rgb;

    /// Carte imaginaire : bordure jaune, illustration colorée, bandeau de texte.
    fn face() -> RgbImage {
        RgbImage::from_fn(252, 352, |x, y| {
            if x < 12 || y < 12 || x >= 240 || y >= 340 {
                Rgb([236, 206, 44])
            } else if y > 200 {
                Rgb([225, 222, if (y / 9) % 2 == 0 { 210 } else { 90 }])
            } else {
                let v = (((x as f32 * 0.07).sin() + (y as f32 * 0.045).cos()) * 60.0 + 120.0) as u8;
                Rgb([v, 255 - v, (x / 2) as u8])
            }
        })
    }

    /// La carte posée sur une table, tournée de `degrees`.
    fn photo(face: &RgbImage, degrees: f32) -> DynamicImage {
        let (sin, cos) = degrees.to_radians().sin_cos();
        DynamicImage::ImageRgb8(RgbImage::from_fn(900, 1200, |x, y| {
            let (dx, dy) = (x as f32 - 430.0, y as f32 - 620.0);
            let (u, v) = ((dx * cos + dy * sin) / 1.6 + 126.0, (dy * cos - dx * sin) / 1.6 + 176.0);
            if (0.0..252.0).contains(&u) && (0.0..352.0).contains(&v) {
                *face.get_pixel(u as u32, v as u32)
            } else {
                let grain = ((x + 3 * y) % 17) as u8;
                Rgb([70 + grain, 50 + grain, 36])
            }
        }))
    }

    #[test]
    fn a_card_added_to_the_index_is_found_tilted_and_upside_down() {
        let source = include_bytes!("../data/visual-index.bin");
        let base = VisualIndex::embedded();
        let face = face();
        let signature = base.signature_of(&DynamicImage::ImageRgb8(face.clone()));
        let bytes = VisualIndex::with_added(source, &[], &[("test-1".into(), signature)]).unwrap();
        let index = VisualIndex::parse(&bytes).unwrap();
        assert_eq!(index.len(), base.len() + 1);
        assert!(base.position("test-1").is_none());
        // Les autres cartes gardent leur empreinte.
        let known = "pkmn-base1-4";
        assert_eq!(index.vector(index.position(known).unwrap()), base.vector(base.position(known).unwrap()));

        for degrees in [0.0, 11.0, 184.0] {
            let located = locate_guided(&photo(&face, degrees), &index);
            let best = located.best.unwrap();
            assert_eq!(Some(best.position), index.position("test-1"), "{degrees}°");
            assert!(best.similarity > 0.9, "{degrees}° : {}", best.similarity);
            // `top_left` est le coin haut-gauche de la carte, même tête en bas.
            let (sin, cos) = degrees.to_radians().sin_cos();
            let corner = (430.0 + 1.6 * (176.0 * sin - 126.0 * cos), 620.0 - 1.6 * (126.0 * sin + 176.0 * cos));
            let gap = (located.quad.top_left.x - corner.0).hypot(located.quad.top_left.y - corner.1);
            assert!(gap < 0.05 * 252.0 * 1.6, "{degrees}° : {gap} px");
        }
    }

    #[test]
    fn a_damaged_index_is_refused() {
        let source = include_bytes!("../data/visual-index.bin");
        assert!(VisualIndex::parse(&source[..source.len() - 1]).is_none());
        assert!(VisualIndex::parse(b"PVI2").is_none());
        assert!(VisualIndex::parse(&[]).is_none());
    }

    #[test]
    fn a_box_is_found_whatever_its_shape() {
        // Boîte large imaginaire : le contenu de la carte d'essai, étiré.
        let product = DynamicImage::ImageRgb8(imageops::resize(&face(), 420, 300, imageops::FilterType::Triangle));
        let source = include_bytes!("../data/sealed-index.bin");
        let shipped = VisualIndex::embedded_sealed();
        let bytes = VisualIndex::with_added(source, &[], &[("boite-essai".into(), shipped.signature_of(&product))]).unwrap();
        let index = VisualIndex::parse(&bytes).unwrap();
        let mut table = RgbImage::from_fn(900, 1200, |x, y| Rgb([(90 + (x * 7 + y * 3) % 30) as u8, 70, 60]));
        imageops::overlay(&mut table, &imageops::resize(&product.to_rgb8(), 640, 457, imageops::FilterType::Triangle), 150, 350);
        let found = locate_product(&DynamicImage::ImageRgb8(table), &index).unwrap();
        let best = (0..index.len()).max_by(|a, b| found.similarities[*a].total_cmp(&found.similarities[*b])).unwrap();
        assert_eq!(Some(best), index.position("boite-essai"));
        assert!((found.quad.top_left.x - 150.0).abs() < 40.0 && (found.quad.bottom_right.y - 807.0).abs() < 40.0);
    }
}
