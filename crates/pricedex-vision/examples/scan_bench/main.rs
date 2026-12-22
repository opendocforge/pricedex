//! Banc d'essai du scanner de cartes.
//!
//! Fabrique des photos réalistes à partir d'images officielles (perspective, main, pochette,
//! toploader, reflets, flou, autre carte au bord) et mesure, par situation, la précision du
//! cadrage et la reconnaissance sur l'image seule, parmi toutes les cartes de l'index visuel.
//!
//! ```text
//! cargo run --release -p pricedex-vision --example scan_bench -- \
//!     <dossier d'images {card_id}.webp> [variantes=4] [dossier de sortie]
//! ```
//!
//! Avec un dossier de sortie, les premières photos y sont écrites avec le contour trouvé (vert) et
//! le vrai (rouge), et la carte redressée à côté. Les images de cartes ne sont pas dans le dépôt
//! (droits) : les télécharger depuis les URL `image_url` du catalogue.

// Boucles indexées assumées pour la lisibilité des calculs.
#[allow(clippy::needless_range_loop)]
mod synth;

use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::Instant;

use image::{imageops, DynamicImage, Rgb, RgbImage, RgbaImage};
use pricedex_vision::{locate_guided, rectify_card_perspective, CardQuad, VisualIndex};
use synth::{synthesize, Holder, SceneInfo};

const PHOTO_W: u32 = 1080;
const PHOTO_H: u32 = 1440;

struct Sample {
    info: SceneInfo,
    /// Plus grand écart d'un coin, en largeurs de carte.
    corner_error: f32,
    ms: f32,
    /// Rang de la bonne carte (1 = première), à illustration égale.
    rank: usize,
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let Some(cards_dir) = args.first() else {
        eprintln!("usage : scan_bench <dossier d'images> [variantes] [dossier de sortie]");
        std::process::exit(2);
    };
    let variants: u64 = args.get(1).and_then(|v| v.parse().ok()).unwrap_or(4);
    let out_dir = args.get(2).map(PathBuf::from);
    if let Some(d) = &out_dir {
        std::fs::create_dir_all(d).expect("dossier de sortie");
    }

    let index = VisualIndex::embedded();
    let mut entries: Vec<_> = std::fs::read_dir(cards_dir).expect("dossier d'images").flatten().map(|e| e.path()).collect();
    entries.sort();
    let cards: Vec<(String, usize, RgbaImage)> = entries
        .iter()
        .filter_map(|p| {
            let id = p.file_stem()?.to_str()?;
            Some((id.to_string(), index.position(id)?, image::open(p).ok()?.to_rgba8()))
        })
        .collect();
    println!("{} cartes, {variants} variantes chacune, {} cartes dans l'index", cards.len(), index.len());

    let jobs: Vec<(usize, u64)> = (0..cards.len()).flat_map(|i| (0..variants).map(move |v| (i, v))).collect();
    let samples = Mutex::new(Vec::new());
    let next = AtomicUsize::new(0);
    let threads = std::thread::available_parallelism().map_or(4, |n| n.get());
    std::thread::scope(|s| {
        for _ in 0..threads {
            s.spawn(|| loop {
                let k = next.fetch_add(1, Ordering::Relaxed);
                let Some(&(card, variant)) = jobs.get(k) else { break };
                let (id, position, face) = &cards[card];
                let other = &cards[(card + 1) % cards.len()].2;
                let scene = synthesize(face, Some(other), fnv(id) ^ variant.wrapping_mul(0x1000_0001), PHOTO_W, PHOTO_H);
                let out = out_dir.as_deref().filter(|_| k < 60).map(|d| d.join(format!("{k:03}_{id}")));
                samples.lock().unwrap().push(measure(index, *position, scene, out.as_deref()));
            });
        }
    });
    report(&samples.into_inner().unwrap());
}

fn measure(index: &VisualIndex, truth: usize, scene: synth::Scene, out: Option<&Path>) -> Sample {
    let photo = DynamicImage::ImageRgb8(scene.photo);
    let started = Instant::now();
    let located = locate_guided(&photo, index);
    let similarities = index.similarities(&located.signature);
    let ms = started.elapsed().as_secs_f32() * 1000.0;

    if let Some(path) = out {
        let mut view = photo.to_rgb8();
        draw_quad(&mut view, &scene.quad, Rgb([255, 0, 0]));
        draw_quad(&mut view, &points(&located.quad), Rgb([0, 230, 0]));
        let _ = imageops::resize(&view, 540, 720, imageops::FilterType::Triangle).save(path.with_extension("photo.jpg"));
        let _ = rectify_card_perspective(&photo, &located.quad, 630, 880).to_rgb8().save(path.with_extension("carte.jpg"));
    }
    // Les réimpressions de la même illustration ne comptent pas contre nous.
    let twins = index.similarities(&index.vector(truth));
    let rank = 1 + similarities.iter().zip(&twins).filter(|(s, twin)| **s > similarities[truth] && **twin < 0.96).count();
    Sample { info: scene.info, corner_error: corner_error(&located.quad, &scene.quad), ms, rank }
}

fn points(q: &CardQuad) -> [(f32, f32); 4] {
    [q.top_left, q.top_right, q.bottom_right, q.bottom_left].map(|p| (p.x, p.y))
}

fn corner_error(q: &CardQuad, truth: &[(f32, f32); 4]) -> f32 {
    let width = (truth[0].0 - truth[1].0).hypot(truth[0].1 - truth[1].1);
    points(q).iter().zip(truth).map(|(a, b)| (a.0 - b.0).hypot(a.1 - b.1)).fold(0.0, f32::max) / width
}

fn draw_quad(img: &mut RgbImage, q: &[(f32, f32); 4], colour: Rgb<u8>) {
    for (i, a) in q.iter().enumerate() {
        let b = q[(i + 1) % 4];
        let n = ((b.0 - a.0).abs().max((b.1 - a.1).abs()) as usize).max(1);
        for k in 0..=n {
            let t = k as f32 / n as f32;
            let (x, y) = ((a.0 + (b.0 - a.0) * t) as i32, (a.1 + (b.1 - a.1) * t) as i32);
            for (dx, dy) in (-2..=2).flat_map(|dx| (-2..=2).map(move |dy| (dx, dy))) {
                let (xx, yy) = (x + dx, y + dy);
                if xx >= 0 && yy >= 0 && (xx as u32) < img.width() && (yy as u32) < img.height() {
                    img.put_pixel(xx as u32, yy as u32, colour);
                }
            }
        }
    }
}

fn fnv(s: &str) -> u64 {
    s.bytes().fold(0xcbf2_9ce4_8422_2325, |h, b| (h ^ u64::from(b)).wrapping_mul(0x100_0000_01b3))
}

fn report(samples: &[Sample]) {
    type Filter = fn(&Sample) -> bool;
    let groups: [(&str, Filter); 8] = [
        ("toutes", |_| true),
        ("carte seule", |s| s.info.holder == Holder::None && !s.info.hand),
        ("en main", |s| s.info.hand),
        ("pochette", |s| s.info.holder == Holder::Sleeve),
        ("toploader", |s| s.info.holder == Holder::Toploader),
        ("autre carte au bord", |s| s.info.distractor),
        ("petite (< 45 %)", |s| s.info.card_frac < 0.45),
        ("grande (> 60 %)", |s| s.info.card_frac > 0.60),
    ];
    println!("\n{:20} {:>6} {:>12} {:>12} {:>9} {:>9} {:>8}", "situation", "photos", "coins < 3 %", "coins < 8 %", "1re", "5 prem.", "ms");
    for (name, keep) in groups {
        let group: Vec<&Sample> = samples.iter().filter(|s| keep(s)).collect();
        if group.is_empty() {
            continue;
        }
        let share = |f: &dyn Fn(&Sample) -> bool| 100.0 * group.iter().filter(|s| f(s)).count() as f32 / group.len() as f32;
        let mut ms: Vec<f32> = group.iter().map(|s| s.ms).collect();
        ms.sort_by(f32::total_cmp);
        println!(
            "{name:20} {:>6} {:>10.1} % {:>10.1} % {:>7.1} % {:>7.1} % {:>8.0}",
            group.len(),
            share(&|s| s.corner_error < 0.03),
            share(&|s| s.corner_error < 0.08),
            share(&|s| s.rank == 1),
            share(&|s| s.rank <= 5),
            ms[ms.len() / 2],
        );
    }
}
