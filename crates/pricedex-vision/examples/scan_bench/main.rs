//! Banc d'essai du scanner de cartes.
//!
//! Fabrique des photos réalistes à partir d'images officielles et compare, sur les
//! empreintes visuelles de tout le catalogue :
//! - « actuel » : le recadrage fixe du scanner Android (88 % au centre) + dHash direct/redressé ;
//! - « nouveau » : détection du contour de la carte, redressement, dHash ;
//! - « oracle » : redressement avec la position exacte (plafond atteignable par la détection).
//!
//! Usage :
//!   cargo run --release -p pricedex-vision --example scan_bench -- \
//!       <pricedex-catalog.db> <dossier d'images {card_id}.webp> [variantes=4] [dossier de sortie]
//!
//! Les images de cartes ne sont pas dans le dépôt (droits) : les télécharger depuis les URL
//! `image_url` du catalogue.

// Outil de mesure : boucles indexées assumées pour la lisibilité des calculs.
#![allow(clippy::needless_range_loop, clippy::type_complexity)]

mod synth;

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::time::Instant;

use image::{imageops, DynamicImage, Rgb, RgbImage, RgbaImage};
use pricedex_vision::{
    compute_dhash, compute_dual_dhash_from_bytes, detect_card_hypotheses, hamming_distance, locate_card, rectify_card_perspective, CardQuad,
    Point2f,
};
use synth::{synthesize, Holder, SceneInfo};

const PHOTO_W: u32 = 1080;
const PHOTO_H: u32 = 1440;

struct Sample {
    info: SceneInfo,
    /// Surface détectée / surface vraie (quand la détection est imprécise).
    area_ratio: f32,
    detected: bool,
    det_ok: bool,
    det_err: f32,
    located_err: f32,
    det_ms: f32,
    ranks: [usize; 3],
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 3 {
        eprintln!("usage: scan_bench <catalog.db> <cards_dir> [variants] [out_dir]");
        std::process::exit(2);
    }
    let db = Path::new(&args[1]);
    let cards_dir = Path::new(&args[2]);
    let variants: u64 = args.get(3).and_then(|v| v.parse().ok()).unwrap_or(4);
    let out_dir = args.get(4).map(PathBuf::from);
    if let Some(d) = &out_dir {
        std::fs::create_dir_all(d).expect("out dir");
    }

    let refs = load_reference_hashes(db);
    eprintln!("{} empreintes de référence", refs.len());
    let by_id: HashMap<&str, u64> = refs.iter().map(|(id, h)| (id.as_str(), *h)).collect();
    let ref_hashes: Vec<u64> = refs.iter().map(|(_, h)| *h).collect();

    let mut cards: Vec<(String, RgbaImage)> = Vec::new();
    let mut entries: Vec<_> = std::fs::read_dir(cards_dir).expect("cards dir").flatten().map(|e| e.path()).collect();
    entries.sort();
    for p in entries {
        let Some(id) = p.file_stem().and_then(|s| s.to_str()) else { continue };
        if !by_id.contains_key(id) {
            continue;
        }
        match image::open(&p) {
            Ok(img) => cards.push((id.to_string(), img.to_rgba8())),
            Err(e) => eprintln!("{id}: {e}"),
        }
    }
    eprintln!("{} cartes, {} variantes chacune", cards.len(), variants);

    let jobs: Vec<(usize, u64)> = (0..cards.len()).flat_map(|i| (0..variants).map(move |v| (i, v))).collect();
    let results = Mutex::new(Vec::<Sample>::new());
    let next = std::sync::atomic::AtomicUsize::new(0);
    let threads = std::env::var("BENCH_THREADS")
        .ok()
        .and_then(|v| v.parse().ok())
        .unwrap_or_else(|| std::thread::available_parallelism().map(|n| n.get()).unwrap_or(4));
    std::thread::scope(|s| {
        for _ in 0..threads {
            s.spawn(|| loop {
                let k = next.fetch_add(1, std::sync::atomic::Ordering::Relaxed);
                if k >= jobs.len() {
                    break;
                }
                let (ci, v) = jobs[k];
                let (id, card) = &cards[ci];
                let distractor = &cards[(ci + 1) % cards.len()].1;
                let seed = fnv(id) ^ (v.wrapping_mul(0x1000_0001));
                let truth = by_id[id.as_str()];
                let sample = run_one(card, distractor, seed, truth, &ref_hashes, out_dir.as_deref().filter(|_| k < 60), &format!("{k:03}_{id}"));
                results.lock().unwrap().push(sample);
            });
        }
    });
    let results = results.into_inner().unwrap();
    report(&results);
}

fn run_one(
    card: &RgbaImage,
    distractor: &RgbaImage,
    seed: u64,
    truth: u64,
    refs: &[u64],
    out: Option<&Path>,
    name: &str,
) -> Sample {
    let scene = synthesize(card, Some(distractor), seed, PHOTO_W, PHOTO_H);
    let photo = DynamicImage::ImageRgb8(scene.photo.clone());

    // 1. Pipeline actuel (Android) : recadrage fixe → 220×308 JPEG → dHash direct + redressé.
    let crop = crop_card_rect_generous(&scene.photo);
    let small = imageops::resize(&crop, 220, 308, imageops::FilterType::Triangle);
    let mut jpeg = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 82)
        .encode_image(&DynamicImage::ImageRgb8(small))
        .unwrap();
    let (direct, rect) = compute_dual_dhash_from_bytes(&jpeg).unwrap();
    let rank_current = rank(&[direct, rect], truth, refs);

    // 2. Nouveau : contour détecté → carte redressée → dHash (repli : recadrage fixe).
    let t0 = Instant::now();
    let hyps = detect_card_hypotheses(&photo, 4);
    let det_ms = t0.elapsed().as_secs_f32() * 1000.0;
    let det = hyps.first().copied();
    let area_ratio = det.as_ref().map(|d| quad_area(&[d.quad.top_left, d.quad.top_right, d.quad.bottom_right, d.quad.bottom_left].map(|p| (p.x, p.y))) / quad_area(&scene.quad)).unwrap_or(0.0);
    let det_ok = det.as_ref().is_some_and(|d| corner_error(&d.quad, &scene.quad) < 0.05);

    // Identification : l'hypothèse (et l'orientation) la plus proche d'une carte du catalogue.
    let nearest = |h: u64| refs.iter().map(|r| hamming_distance(*r, h)).min().unwrap_or(64);
    let located = locate_card(&photo, 630, 880, nearest);
    let rank_new = rank(&located.match_hashes, truth, refs);
    let located_err = corner_error(&located.quad, &scene.quad);
    let rectified = Some(located.image.clone());

    // 3. Oracle : position exacte.
    let gt = to_quad(&scene.quad);
    let oracle = rectify_card_perspective(&photo, &gt, 252, 352);
    let rank_oracle = rank(&[compute_dhash(&oracle)], truth, refs);

    if let Some(dir) = out {
        let mut vis = scene.photo.clone();
        draw_quad(&mut vis, &scene.quad, Rgb([255, 0, 0]));
        if let Some(d) = &det {
            let q = [d.quad.top_left, d.quad.top_right, d.quad.bottom_right, d.quad.bottom_left].map(|p| (p.x, p.y));
            draw_quad(&mut vis, &q, Rgb([0, 230, 0]));
        }
        let vis = imageops::resize(&vis, 540, 720, imageops::FilterType::Triangle);
        let _ = vis.save(dir.join(format!("{name}_photo.jpg")));
        if let Some(r) = rectified {
            let _ = r.save(dir.join(format!("{name}_carte.jpg")));
        }
    }

    let det_err = det.as_ref().map(|d| corner_error(&d.quad, &scene.quad)).unwrap_or(9.9);
    Sample { info: scene.info, located_err, det_err, area_ratio, detected: det.is_some(), det_ok, det_ms, ranks: [rank_current, rank_new, rank_oracle] }
}

/// Copie de `cropCardRectGenerous` (Android) : rectangle 63:88 centré, 90 % × 88 % au plus.
fn crop_card_rect_generous(img: &RgbImage) -> RgbImage {
    let aspect = 63f32 / 88f32;
    let max_w = img.width() as f32 * 0.90;
    let max_h = img.height() as f32 * 0.88;
    let frame_h = (max_w / aspect).min(max_h);
    let frame_w = frame_h * aspect;
    let cw = (frame_w as u32).clamp(64, img.width());
    let ch = (frame_h as u32).clamp(64, img.height());
    let x = (img.width() - cw) / 2;
    let y = (img.height() - ch) / 2;
    imageops::crop_imm(img, x, y, cw, ch).to_image()
}

/// Rang de la bonne carte parmi tout le catalogue (1 = première). Les égalités avec une autre
/// illustration comptent contre nous ; les réimpressions à l'empreinte identique sont ignorées.
fn rank(query: &[u64], truth: u64, refs: &[u64]) -> usize {
    let dist = |h: u64| query.iter().map(|q| hamming_distance(*q, h)).min().unwrap();
    let d_true = dist(truth);
    1 + refs.iter().filter(|&&h| h != truth && dist(h) <= d_true).count()
}

fn corner_error(q: &CardQuad, gt: &[(f32, f32); 4]) -> f32 {
    let p = [q.top_left, q.top_right, q.bottom_right, q.bottom_left];
    let width = ((gt[0].0 - gt[1].0).powi(2) + (gt[0].1 - gt[1].1).powi(2)).sqrt();
    p.iter()
        .zip(gt)
        .map(|(a, b)| ((a.x - b.0).powi(2) + (a.y - b.1).powi(2)).sqrt())
        .fold(0.0, f32::max)
        / width
}

fn quad_area(q: &[(f32, f32); 4]) -> f32 {
    let mut s = 0f32;
    for i in 0..4 {
        let (a, b) = (q[i], q[(i + 1) % 4]);
        s += a.0 * b.1 - b.0 * a.1;
    }
    s.abs() / 2.0
}

fn to_quad(q: &[(f32, f32); 4]) -> CardQuad {
    let p = |i: usize| Point2f { x: q[i].0, y: q[i].1 };
    CardQuad { top_left: p(0), top_right: p(1), bottom_right: p(2), bottom_left: p(3) }
}

fn draw_quad(img: &mut RgbImage, q: &[(f32, f32); 4], col: Rgb<u8>) {
    for i in 0..4 {
        let (a, b) = (q[i], q[(i + 1) % 4]);
        let n = ((b.0 - a.0).abs().max((b.1 - a.1).abs()) as usize).max(1);
        for k in 0..=n {
            let t = k as f32 / n as f32;
            let (x, y) = (a.0 + (b.0 - a.0) * t, a.1 + (b.1 - a.1) * t);
            for dx in -2..=2 {
                for dy in -2..=2 {
                    let (xx, yy) = (x as i32 + dx, y as i32 + dy);
                    if xx >= 0 && yy >= 0 && (xx as u32) < img.width() && (yy as u32) < img.height() {
                        img.put_pixel(xx as u32, yy as u32, col);
                    }
                }
            }
        }
    }
}

fn load_reference_hashes(db: &Path) -> Vec<(String, u64)> {
    let conn = rusqlite::Connection::open_with_flags(db, rusqlite::OpenFlags::SQLITE_OPEN_READ_ONLY).expect("db");
    let mut stmt = conn.prepare("SELECT id, visual_hash FROM cards WHERE visual_hash IS NOT NULL").unwrap();
    stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))
        .unwrap()
        .flatten()
        .filter_map(|(id, h)| u64::from_str_radix(&h, 16).ok().map(|h| (id, h)))
        .collect()
}

fn fnv(s: &str) -> u64 {
    s.bytes().fold(0xcbf2_9ce4_8422_2325, |h, b| (h ^ b as u64).wrapping_mul(0x100_0000_01b3))
}

fn report(rs: &[Sample]) {
    println!("\n{} photos synthétiques\n", rs.len());
    let groups: Vec<(&str, Box<dyn Fn(&Sample) -> bool>)> = vec![
        ("toutes", Box::new(|_| true)),
        ("carte seule", Box::new(|s| s.info.holder == Holder::None && !s.info.hand)),
        ("en main", Box::new(|s| s.info.hand)),
        ("pochette", Box::new(|s| s.info.holder == Holder::Sleeve)),
        ("toploader", Box::new(|s| s.info.holder == Holder::Toploader)),
        ("autre carte au bord", Box::new(|s| s.info.distractor)),
        ("petite (< 45 %)", Box::new(|s| s.info.card_frac < 0.45)),
        ("grande (> 60 %)", Box::new(|s| s.info.card_frac > 0.60)),
    ];
    println!(
        "{:<22} {:>5} | {:>9} {:>9} | {:>18} | {:>18} | {:>18}",
        "groupe", "n", "détectée", "précise", "actuel top1/top5", "nouveau top1/top5", "oracle top1/top5"
    );
    for (name, f) in &groups {
        let sel: Vec<&Sample> = rs.iter().filter(|s| f(s)).collect();
        if sel.is_empty() {
            continue;
        }
        let n = sel.len() as f32;
        let pct = |c: usize| 100.0 * c as f32 / n;
        let det = sel.iter().filter(|s| s.detected).count();
        let ok = sel.iter().filter(|s| s.det_ok).count();
        let top = |i: usize, k: usize| pct(sel.iter().filter(|s| s.ranks[i] <= k).count());
        println!(
            "{:<22} {:>5} | {:>8.0}% {:>8.0}% | {:>8.0}% {:>7.0}% | {:>8.0}% {:>7.0}% | {:>8.0}% {:>7.0}%",
            name,
            sel.len(),
            pct(det),
            pct(ok),
            top(0, 1),
            top(0, 5),
            top(1, 1),
            top(1, 5),
            top(2, 1),
            top(2, 5)
        );
    }
    let bad: Vec<&Sample> = rs.iter().filter(|s| s.detected && !s.det_ok).collect();
    let bucket = |lo: f32, hi: f32| bad.iter().filter(|s| s.area_ratio >= lo && s.area_ratio < hi).count();
    println!(
        "\nDétections imprécises ({}) par surface détectée / vraie : <0,6 : {} | 0,6–0,95 : {} | 0,95–1,05 : {} | 1,05–1,5 : {} | >1,5 : {}",
        bad.len(),
        bucket(0.0, 0.6),
        bucket(0.6, 0.95),
        bucket(0.95, 1.05),
        bucket(1.05, 1.5),
        bucket(1.5, 99.0)
    );
    let within = |t: f32| 100.0 * rs.iter().filter(|s| s.det_err < t).count() as f32 / rs.len() as f32;
    println!(
        "Erreur max. d'un coin (en % de la largeur de carte) : < 3 % : {:.0} % | < 5 % : {:.0} % | < 8 % : {:.0} % | < 12 % : {:.0} %",
        within(0.03),
        within(0.05),
        within(0.08),
        within(0.12)
    );
    let within_loc = |t: f32| 100.0 * rs.iter().filter(|s| s.located_err < t).count() as f32 / rs.len() as f32;
    println!(
        "Après arbitrage par le catalogue :                   < 3 % : {:.0} % | < 5 % : {:.0} % | < 8 % : {:.0} % | < 12 % : {:.0} %",
        within_loc(0.03),
        within_loc(0.05),
        within_loc(0.08),
        within_loc(0.12)
    );
    let mut ms: Vec<f32> = rs.iter().map(|s| s.det_ms).collect();
    ms.sort_by(f32::total_cmp);
    println!(
        "\nDétection : médiane {:.1} ms, 95e centile {:.1} ms (photo {}×{}, ce processeur)",
        ms[ms.len() / 2],
        ms[ms.len() * 95 / 100],
        PHOTO_W,
        PHOTO_H
    );
}
