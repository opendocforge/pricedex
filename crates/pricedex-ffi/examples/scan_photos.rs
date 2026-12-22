//! Mesure du scanner sur de vraies photos de cartes, avec le même moteur que l'app.
//!
//! ```text
//! cargo run --release -p pricedex-ffi --example scan_photos -- <dossier de photos> [catalogue.db]
//! ```
//!
//! 1. Ranger les photos (JPEG, PNG ou WebP) dans un sous-dossier par situation : `pochette/`,
//!    `classeur/`, `reflet/`, `nuit/`… Le nom des fichiers est libre.
//! 2. Lancer l'outil : il écrit `mesure-scanner.csv` dans le dossier, une ligne par photo avec la
//!    carte trouvée.
//! 3. Ouvrir ce fichier dans un tableur et remplir la colonne `juste` (oui / non). Pour un « non »,
//!    `vraie_carte` peut recevoir l'identifiant de la carte, ou son nom suivi de son numéro.
//! 4. Relancer l'outil : il donne le taux de réussite par situation. Les réponses restent dans le
//!    fichier, donc une nouvelle version du scanner se compare sans rien refaire.
//!
//! L'app lit aussi le texte de la carte avec ML Kit (Android) ou Vision (iOS), absents ici. Si
//! `tesseract` est installé, il les remplace, en moins bon ; sinon seule l'image compte. Le résultat
//! est donc un minimum : l'app fait au moins aussi bien.
//!
//! Les photos ne vont pas dans le dépôt : elles montrent des illustrations protégées.

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use image::{imageops::FilterType, DynamicImage, ImageDecoder, ImageReader};
use pricedex_ffi::PriceDexEngine;

const CATALOG: &str = "android/app/src/main/assets/pricedex-catalog.db";
const CSV: &str = "mesure-scanner.csv";
const HEADER: &str = "photo;situation;carte_trouvee;nom;numero;confiance;juste;vraie_carte";
/// Côté long des photos analysées par l'app.
const PHOTO_SIDE: u32 = 1600;

#[derive(Default, Clone)]
struct Row {
    photo: String,
    situation: String,
    /// Propositions du scanner, la meilleure d'abord.
    found: Vec<String>,
    name: String,
    number: String,
    confidence: f32,
    outline: bool,
    error: Option<String>,
}

/// Ce que la personne a répondu dans le fichier.
#[derive(Default, Clone)]
struct Answer {
    found: String,
    right: Option<bool>,
    truth: String,
}

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let Some(dir) = args.first().map(PathBuf::from).filter(|d| d.is_dir()) else {
        eprintln!("usage : scan_photos <dossier de photos> [catalogue.db]");
        std::process::exit(2);
    };
    let catalog = args.get(1).map_or_else(|| PathBuf::from(CATALOG), PathBuf::from);
    // Le moteur met la base à niveau en l'ouvrant : on travaille sur une copie.
    let copy = std::env::temp_dir().join(format!("pepite-scan-{}.db", std::process::id()));
    std::fs::copy(&catalog, &copy).unwrap_or_else(|e| panic!("catalogue {} : {e}", catalog.display()));
    let status = run(&dir, &copy);
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(format!("{}{suffix}", copy.display()));
    }
    std::process::exit(status);
}

fn run(dir: &Path, db: &Path) -> i32 {
    let engine = PriceDexEngine::new(db.display().to_string()).expect("ouverture du catalogue");
    let photos = list_photos(dir);
    if photos.is_empty() {
        eprintln!("aucune photo JPEG, PNG ou WebP dans {}", dir.display());
        return 2;
    }
    let ocr = Command::new("tesseract").arg("--version").output().is_ok_and(|o| o.status.success());
    println!("{} photos, lecture du texte : {}", photos.len(), if ocr { "tesseract" } else { "non (tesseract absent)" });

    let started = Instant::now();
    let rows = scan_all(&engine, dir, &photos, ocr);
    let answers = read_answers(&dir.join(CSV), &engine);
    let marks: Vec<(Option<bool>, String)> = rows.iter().map(|r| mark(r, answers.get(&r.photo))).collect();
    write_csv(&dir.join(CSV), &rows, &marks);
    report(&rows, &marks, started.elapsed().as_secs_f32());
    0
}

fn list_photos(dir: &Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    let mut todo = vec![dir.to_path_buf()];
    while let Some(d) = todo.pop() {
        for path in std::fs::read_dir(&d).into_iter().flatten().flatten().map(|e| e.path()) {
            let ext = path.extension().and_then(|e| e.to_str()).unwrap_or("").to_lowercase();
            if path.is_dir() {
                todo.push(path);
            } else if ["jpg", "jpeg", "png", "webp"].contains(&ext.as_str()) {
                out.push(path);
            } else if ext == "heic" {
                eprintln!("{} : format HEIC non lu, exporter la photo en JPEG", path.display());
            }
        }
    }
    out.sort();
    out
}

fn scan_all(engine: &Arc<PriceDexEngine>, dir: &Path, photos: &[PathBuf], ocr: bool) -> Vec<Row> {
    let next = AtomicUsize::new(0);
    let rows = Mutex::new(vec![Row::default(); photos.len()]);
    let threads = std::thread::available_parallelism().map_or(2, |n| n.get());
    std::thread::scope(|s| {
        for _ in 0..threads {
            s.spawn(|| loop {
                let i = next.fetch_add(1, Ordering::Relaxed);
                let Some(path) = photos.get(i) else { break };
                let row = scan(engine, dir, path, ocr);
                rows.lock().unwrap()[i] = row;
            });
        }
    });
    rows.into_inner().unwrap()
}

fn scan(engine: &PriceDexEngine, dir: &Path, path: &Path, ocr: bool) -> Row {
    let relative = path.strip_prefix(dir).unwrap_or(path);
    let situation = relative.parent().filter(|p| !p.as_os_str().is_empty());
    let mut row = Row {
        photo: relative.display().to_string().replace(';', ","),
        situation: situation.map_or_else(|| "(sans dossier)".into(), |p| p.display().to_string().replace(';', ",")),
        ..Default::default()
    };
    let result = photo_jpeg(path).and_then(|jpeg| engine.locate_card_in_photo(jpeg, false).map_err(|e| e.to_string())).and_then(|card| {
        row.outline = card.detected;
        let text = if ocr { read_text(&card.card_jpeg) } else { None };
        engine.identify_card(card.visual_signature, text, 5).map_err(|e| e.to_string())
    });
    match result {
        Ok(candidates) => {
            if let Some(best) = candidates.first() {
                row.name = best.name.replace(';', ",");
                row.number = best.number.clone();
                row.confidence = best.confidence;
            }
            row.found = candidates.into_iter().map(|c| c.card_id).collect();
        }
        Err(e) => row.error = Some(e),
    }
    row
}

/// Photo telle que l'app l'analyse : à l'endroit (orientation EXIF), 1600 px au plus.
fn photo_jpeg(path: &Path) -> Result<Vec<u8>, String> {
    let mut decoder = ImageReader::open(path)
        .and_then(|r| r.with_guessed_format())
        .map_err(|e| e.to_string())?
        .into_decoder()
        .map_err(|e| e.to_string())?;
    let orientation = decoder.orientation().map_err(|e| e.to_string())?;
    let mut img = DynamicImage::from_decoder(decoder).map_err(|e| e.to_string())?;
    img.apply_orientation(orientation);
    if img.width().max(img.height()) > PHOTO_SIDE {
        img = img.resize(PHOTO_SIDE, PHOTO_SIDE, FilterType::Triangle);
    }
    encode(&img)
}

fn encode(img: &DynamicImage) -> Result<Vec<u8>, String> {
    let mut jpeg = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 92)
        .encode_image(&img.to_rgb8())
        .map_err(|e| e.to_string())?;
    Ok(jpeg)
}

/// Mêmes zones que `CardTextReader` : bandes du haut et du bas agrandies, puis carte entière.
fn read_text(card_jpeg: &[u8]) -> Option<String> {
    let card = image::load_from_memory(card_jpeg).ok()?;
    let (w, h) = (card.width(), card.height());
    let band = (f64::from(h) * 0.17) as u32;
    let zones = [
        ("HEADER", card.crop_imm(0, 0, w, band).resize(1260, 1260, FilterType::CatmullRom)),
        ("FOOTER", card.crop_imm(0, h - band, w, band).resize(1600, 1600, FilterType::CatmullRom)),
        ("BODY", card.clone()),
    ];
    let mut tagged = String::new();
    for (tag, zone) in zones {
        let text = tesseract(&zone).unwrap_or_default();
        if !text.trim().is_empty() {
            tagged += &format!("[{tag}]\n{}\n", text.trim());
        }
    }
    (!tagged.is_empty()).then_some(tagged)
}

fn tesseract(zone: &DynamicImage) -> Option<String> {
    static COUNTER: AtomicUsize = AtomicUsize::new(0);
    let file = std::env::temp_dir().join(format!("pepite-ocr-{}-{}.png", std::process::id(), COUNTER.fetch_add(1, Ordering::Relaxed)));
    zone.to_luma8().save(&file).ok()?;
    let out = Command::new("tesseract").arg(&file).args(["stdout", "--psm", "11"]).env("OMP_THREAD_LIMIT", "1").output().ok();
    let _ = std::fs::remove_file(&file);
    Some(String::from_utf8_lossy(&out?.stdout).into_owned())
}

/// Réponses déjà données, par photo. Une carte écrite « nom numéro » est cherchée au catalogue.
fn read_answers(csv: &Path, engine: &PriceDexEngine) -> HashMap<String, Answer> {
    let Ok(text) = std::fs::read_to_string(csv) else { return HashMap::new() };
    let mut lines = text.trim_start_matches('\u{feff}').lines();
    let head = lines.next().unwrap_or("");
    // Un tableur peut réenregistrer le fichier avec des virgules ou des tabulations.
    let sep = [';', '\t', ','].into_iter().find(|s| head.contains(*s)).unwrap_or(';');
    let cols: Vec<&str> = head.split(sep).map(|c| c.trim_matches('"')).collect();
    let mut out = HashMap::new();
    for line in lines.filter(|l| !l.trim().is_empty()) {
        let cells: Vec<&str> = line.split(sep).map(|c| c.trim().trim_matches('"')).collect();
        let get = |name: &str| cols.iter().position(|c| *c == name).and_then(|i| cells.get(i)).copied().unwrap_or("");
        let right = match get("juste").to_lowercase().as_str() {
            "oui" | "o" | "yes" | "y" | "1" | "x" | "vrai" | "ok" => Some(true),
            "non" | "n" | "no" | "0" | "faux" | "ko" => Some(false),
            _ => None,
        };
        out.insert(
            get("photo").to_string(),
            Answer { found: get("carte_trouvee").into(), right, truth: resolve(get("vraie_carte"), get("photo"), engine) },
        );
    }
    out
}

fn resolve(text: &str, photo: &str, engine: &PriceDexEngine) -> String {
    if text.is_empty() || engine.get_card_detail(text.to_string()).is_ok() {
        return text.to_string();
    }
    let hits = engine.search_cards(text.to_string(), 6).unwrap_or_default();
    match hits.as_slice() {
        [only] => only.id.clone(),
        [] => {
            eprintln!("{photo} : « {text} » introuvable au catalogue");
            text.to_string()
        }
        many => {
            let ids: Vec<_> = many.iter().map(|c| c.id.as_str()).collect();
            eprintln!("{photo} : « {text} » désigne plusieurs cartes, écrire l'identifiant exact : {}", ids.join(", "));
            text.to_string()
        }
    }
}

/// Verdict pour cette exécution et vraie carte, si on la connaît.
fn mark(row: &Row, answer: Option<&Answer>) -> (Option<bool>, String) {
    let Some(a) = answer else { return (None, String::new()) };
    let best = row.found.first().map_or("", String::as_str);
    let truth = if !a.truth.is_empty() {
        a.truth.clone()
    } else if a.right == Some(true) {
        a.found.clone()
    } else {
        String::new()
    };
    if !truth.is_empty() {
        return (Some(best == truth), truth);
    }
    // « non » sans la vraie carte : le verdict ne vaut que si la proposition n'a pas changé.
    let same = a.right == Some(false) && best == a.found;
    (same.then_some(false), String::new())
}

fn write_csv(path: &Path, rows: &[Row], marks: &[(Option<bool>, String)]) {
    // BOM : sans lui, Excel lit mal les accents.
    let mut out = format!("\u{feff}{HEADER}\n");
    for (r, (right, truth)) in rows.iter().zip(marks) {
        let verdict = right.map_or("", |ok| if ok { "oui" } else { "non" });
        let found = r.found.first().map_or("", String::as_str);
        out += &format!("{};{};{found};{};{};{:.2};{verdict};{truth}\n", r.photo, r.situation, r.name, r.number, r.confidence);
    }
    std::fs::write(path, out).unwrap_or_else(|e| panic!("écriture de {} : {e}", path.display()));
    println!("Résultats : {}", path.display());
}

fn report(rows: &[Row], marks: &[(Option<bool>, String)], seconds: f32) {
    #[derive(Default)]
    struct Stat {
        photos: usize,
        outline: usize,
        judged: usize,
        right: usize,
        known: usize,
        top5: usize,
    }
    let mut stats: BTreeMap<&str, Stat> = BTreeMap::new();
    for (r, (right, truth)) in rows.iter().zip(marks) {
        if let Some(e) = &r.error {
            eprintln!("{} : {e}", r.photo);
        }
        for key in [r.situation.as_str(), "~ TOTAL"] {
            let s = stats.entry(key).or_default();
            s.photos += 1;
            s.outline += usize::from(r.outline);
            s.judged += usize::from(right.is_some());
            s.right += usize::from(*right == Some(true));
            if !truth.is_empty() {
                s.known += 1;
                s.top5 += usize::from(r.found.contains(truth));
            }
        }
    }
    println!("\n{:<24}{:>8}{:>10}{:>10}{:>24}{:>10}", "situation", "photos", "contour", "vérifiées", "bonne carte (95 %)", "top 5");
    for (name, s) in &stats {
        let rate = if s.judged == 0 {
            "à vérifier".to_string()
        } else {
            let (low, high) = wilson(s.right, s.judged);
            format!("{:.0} % ({:.0}-{:.0})", 100.0 * s.right as f64 / s.judged as f64, low * 100.0, high * 100.0)
        };
        let top5 = if s.known == 0 { "—".into() } else { format!("{:.0} %", 100.0 * s.top5 as f64 / s.known as f64) };
        println!(
            "{:<24}{:>8}{:>9.0}%{:>10}{:>24}{:>10}",
            name.trim_start_matches("~ "), s.photos, 100.0 * s.outline as f64 / s.photos as f64, s.judged, rate, top5
        );
    }
    let total = &stats["~ TOTAL"];
    println!("\n{:.1} s, soit {:.0} ms par photo", seconds, 1000.0 * seconds / total.photos as f32);
    if total.judged < total.photos {
        println!("{} photo(s) à vérifier : remplir la colonne « juste » (oui / non), puis relancer.", total.photos - total.judged);
    }
}

/// Intervalle de confiance à 95 % d'une proportion (Wilson) : honnête même avec peu de photos.
fn wilson(right: usize, total: usize) -> (f64, f64) {
    let (n, p, z) = (total as f64, right as f64 / total as f64, 1.96);
    let center = p + z * z / (2.0 * n);
    let margin = z * (p * (1.0 - p) / n + z * z / (4.0 * n * n)).sqrt();
    let scale = 1.0 + z * z / n;
    (((center - margin) / scale).max(0.0), ((center + margin) / scale).min(1.0))
}
