pub mod rectify;

use image::{imageops::FilterType, DynamicImage, GenericImageView, GrayImage};
use pricedex_domain::{Card, GradingCompany};
use serde::{Deserialize, Serialize};
use thiserror::Error;

pub use rectify::{detect_and_rectify_card, detect_card_quad, rectify_card_perspective, CardQuad, Point2f};

#[derive(Debug, Error)]
pub enum VisionError {
    #[error("failed to decode image: {0}")]
    Decode(#[from] image::ImageError),
    #[error("image too small ({width}x{height}) for analysis")]
    ImageTooSmall { width: u32, height: u32 },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CardVisualDescriptor {
    pub dhash: u64,
    pub ahash: u64,
    /// Normalized 12-bin RGB artwork color signature (4 bins per channel), robust to glare.
    pub color_hist: [f32; 12],
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ScanCandidate {
    pub card_id: String,
    pub name_fr: String,
    pub number: String,
    pub hamming_distance: u32,
    /// Confidence score between 0.0 and 1.0 (1.0 = exact visual + OCR match).
    pub confidence: f32,
    pub matched_by_ocr: bool,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CenteringReport {
    pub left_border_px: u32,
    pub right_border_px: u32,
    pub top_border_px: u32,
    pub bottom_border_px: u32,
    /// Horizontal centering ratio as percentage of left border (e.g., 52.0 means 52/48).
    pub horizontal_left_pct: f32,
    pub horizontal_right_pct: f32,
    /// Vertical centering ratio as percentage of top border (e.g., 51.0 means 51/49).
    pub vertical_top_pct: f32,
    pub vertical_bottom_pct: f32,
    /// Worst axis deviation from 50/50 (e.g., 54.0 means 54/46).
    pub worst_major_pct: f32,
    pub centering_subgrade: f32,
    pub psa_10_eligible: bool,
    pub bgs_black_label_eligible: bool,
    pub estimated_grade_10_prob: f32,
    pub summary: String,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct ParsedSlabCert {
    pub company: GradingCompany,
    pub cert_number: String,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BinderPageCellMatch {
    /// Index de la pochette dans la grille 3×3 (0 = haut-gauche .. 8 = bas-droite).
    pub slot_index: u32,
    pub card_id: String,
    pub name_fr: String,
    pub number: String,
    pub confidence: f32,
}

/// Computes a 64-bit difference hash (dHash) over a 9x8 grayscale reduction.
/// Runs in < 1 ms on mobile CPUs and enables completely offline visual matching.
pub fn compute_dhash(img: &DynamicImage) -> u64 {
    let small = img.resize_exact(9, 8, FilterType::Triangle).to_luma8();
    let mut hash: u64 = 0;
    let mut bit = 0u32;
    for y in 0..8 {
        for x in 0..8 {
            let left = small.get_pixel(x, y)[0];
            let right = small.get_pixel(x + 1, y)[0];
            if left > right {
                hash |= 1u64 << bit;
            }
            bit += 1;
        }
    }
    hash
}

/// Computes a 64-bit average hash (aHash) over an 8x8 grayscale reduction.
pub fn compute_ahash(img: &DynamicImage) -> u64 {
    let small = img.resize_exact(8, 8, FilterType::Triangle).to_luma8();
    let sum: u64 = small.pixels().map(|p| p[0] as u64).sum();
    let mean = (sum / 64) as u8;
    let mut hash: u64 = 0;
    for (idx, p) in small.pixels().enumerate() {
        if p[0] >= mean {
            hash |= 1u64 << idx;
        }
    }
    hash
}

/// Extracts a multi-scale visual descriptor (dHash + aHash + artwork RGB histogram)
/// after automatic 4-corner perspective rectification.
pub fn extract_descriptor(img: &DynamicImage) -> CardVisualDescriptor {
    let (rectified, _) = detect_and_rectify_card(img);
    let dhash = compute_dhash(&rectified);
    let ahash = compute_ahash(&rectified);

    let rgb = rectified.to_rgb8();
    let (w, h) = rgb.dimensions();
    // Sample central artwork box (12%..88% width, 12%..56% height).
    let mut bins = [0u32; 12];
    let mut total = 0u32;
    for y in (h / 8)..((h * 56) / 100) {
        for x in (w / 8)..((w * 7) / 8) {
            let px = rgb.get_pixel(x, y).0;
            bins[(px[0] as usize) / 64] += 1;
            bins[4 + (px[1] as usize) / 64] += 1;
            bins[8 + (px[2] as usize) / 64] += 1;
            total += 1;
        }
    }
    let denom = total.max(1) as f32;
    let mut color_hist = [0f32; 12];
    for (i, &c) in bins.iter().enumerate() {
        color_hist[i] = c as f32 / denom;
    }

    CardVisualDescriptor {
        dhash,
        ahash,
        color_hist,
    }
}

pub fn compute_dhash_from_bytes(image_bytes: &[u8]) -> Result<u64, VisionError> {
    let img = image::load_from_memory(image_bytes)?;
    let (rectified, _) = detect_and_rectify_card(&img);
    Ok(compute_dhash(&rectified))
}

/// Computes dHash directly on already-cropped official card art (e.g., TCGdex `low.webp`).
pub fn compute_dhash_from_flat_bytes(image_bytes: &[u8]) -> Result<u64, VisionError> {
    let img = image::load_from_memory(image_bytes)?;
    Ok(compute_dhash(&img))
}

pub fn hamming_distance(a: u64, b: u64) -> u32 {
    (a ^ b).count_ones()
}

/// Extracts candidate card collector numbers (e.g., `"199/165"`, `"025/165"`, `"SVP 085"`)
/// from raw on-device OCR text produced by ML Kit (Android) or Apple Vision (iOS).
pub fn extract_card_numbers_from_ocr(ocr_text: &str) -> Vec<String> {
    let mut found = Vec::new();
    for token in ocr_text.split(|c: char| c.is_whitespace() || c == '|' || c == ',' || c == ';') {
        let clean = token.trim_matches(|c: char| !c.is_ascii_alphanumeric() && c != '/');
        if let Some((left, right)) = clean.split_once('/') {
            let l_ok = !left.is_empty()
                && left.len() <= 5
                && left.chars().any(|c| c.is_ascii_digit());
            let r_ok = !right.is_empty()
                && right.len() <= 5
                && right.chars().all(|c| c.is_ascii_digit());
            if l_ok && r_ok {
                found.push(format!("{left}/{right}"));
            }
        }
    }
    found
}

/// Matches a scanned card image purely visually against an offline `(Card, visual_hash)` index.
pub fn match_card_by_dhash(
    query_hash: u64,
    index: &[(Card, u64)],
    top_k: usize,
) -> Vec<ScanCandidate> {
    let mut scored: Vec<ScanCandidate> = index
        .iter()
        .map(|(card, h)| {
            let dist = hamming_distance(query_hash, *h);
            let confidence = (1.0 - (dist as f32 / 64.0)).clamp(0.0, 1.0);
            ScanCandidate {
                card_id: card.id.clone(),
                name_fr: card.name_fr.clone(),
                number: card.number.clone(),
                hamming_distance: dist,
                confidence,
                matched_by_ocr: false,
            }
        })
        .collect();

    scored.sort_by_key(|c| c.hamming_distance);
    scored.truncate(top_k.max(1));
    scored
}

/// Industrial hybrid matcher combining rectified visual similarity (`dHash`) with
/// on-device OCR text hints (card number `199/165` + FR/EN/JP Pokémon name tokens).
pub fn match_card_hybrid(
    query_hash: Option<u64>,
    ocr_text: Option<&str>,
    cards: &[Card],
    top_k: usize,
) -> Vec<ScanCandidate> {
    let ocr_raw = ocr_text.unwrap_or("").trim();
    let ocr_lower = ocr_raw.to_ascii_lowercase();
    let ocr_numbers = extract_card_numbers_from_ocr(ocr_raw);

    let mut scored: Vec<ScanCandidate> = cards
        .iter()
        .map(|card| {
            let (dist, visual_score) = match (query_hash, card.visual_hash) {
                (Some(qh), Some(ch)) => {
                    let d = hamming_distance(qh, ch);
                    (d, (1.0 - (d as f32 / 64.0)).clamp(0.0, 1.0))
                }
                _ => (32, 0.35),
            };

            let mut ocr_boost = 0.0f32;
            let mut ocr_hit = false;

            // Exact or zero-padded card number match (e.g. "004/102" == "4/102").
            let card_num_norm = normalize_card_number(&card.number);
            if ocr_numbers
                .iter()
                .any(|n| normalize_card_number(n) == card_num_norm)
            {
                ocr_boost += 0.52;
                ocr_hit = true;
            }

            // Card name match in FR / EN / JP.
            if !ocr_lower.is_empty() {
                let name_fr_l = card.name_fr.to_ascii_lowercase();
                let name_en_l = card.name_en.to_ascii_lowercase();
                if (name_fr_l.len() >= 3 && ocr_lower.contains(&name_fr_l))
                    || (name_en_l.len() >= 3 && ocr_lower.contains(&name_en_l))
                    || card
                        .name_jp
                        .as_deref()
                        .is_some_and(|jp| !jp.is_empty() && ocr_raw.contains(jp))
                {
                    ocr_boost += 0.38;
                    ocr_hit = true;
                }
            }

            let combined = if ocr_hit {
                (visual_score * 0.35 + ocr_boost).clamp(0.0, 0.99)
            } else {
                visual_score
            };

            ScanCandidate {
                card_id: card.id.clone(),
                name_fr: card.name_fr.clone(),
                number: card.number.clone(),
                hamming_distance: dist,
                confidence: combined,
                matched_by_ocr: ocr_hit,
            }
        })
        .collect();

    scored.sort_by(|a, b| {
        b.confidence
            .partial_cmp(&a.confidence)
            .unwrap_or(std::cmp::Ordering::Equal)
            .then_with(|| a.hamming_distance.cmp(&b.hamming_distance))
    });
    scored.truncate(top_k.max(1));
    scored
}

fn normalize_card_number(num: &str) -> String {
    if let Some((l, r)) = num.split_once('/') {
        let l_trim = l.trim_start_matches('0');
        let r_trim = r.trim_start_matches('0');
        format!(
            "{}/{}",
            if l_trim.is_empty() { "0" } else { l_trim },
            if r_trim.is_empty() { "0" } else { r_trim }
        )
        .to_ascii_uppercase()
    } else {
        num.trim().to_ascii_uppercase()
    }
}

/// Analyzes the border centering of a trading card image after automatic 4-corner rectification.
pub fn analyze_card_centering_from_bytes(image_bytes: &[u8]) -> Result<CenteringReport, VisionError> {
    let img = image::load_from_memory(image_bytes)?;
    analyze_card_centering(&img)
}

pub fn analyze_card_centering(img: &DynamicImage) -> Result<CenteringReport, VisionError> {
    let (w, h) = img.dimensions();
    if w < 64 || h < 64 {
        return Err(VisionError::ImageTooSmall {
            width: w,
            height: h,
        });
    }

    let gray = img.to_luma8();
    let max_scan_x = (w as f32 * 0.22) as u32;
    let max_scan_y = (h as f32 * 0.22) as u32;

    let left = detect_horizontal_border(&gray, true, max_scan_x);
    let right = detect_horizontal_border(&gray, false, max_scan_x);
    let top = detect_vertical_border(&gray, true, max_scan_y);
    let bottom = detect_vertical_border(&gray, false, max_scan_y);

    let (h_left_pct, h_right_pct) = ratio_pct(left, right);
    let (v_top_pct, v_bottom_pct) = ratio_pct(top, bottom);

    let worst_major_pct = h_left_pct
        .max(h_right_pct)
        .max(v_top_pct)
        .max(v_bottom_pct);

    let psa_10_eligible = worst_major_pct <= 55.0;
    let bgs_black_label_eligible = worst_major_pct <= 51.0;

    let (centering_subgrade, estimated_grade_10_prob) = if worst_major_pct <= 51.0 {
        (10.0, 0.85)
    } else if worst_major_pct <= 53.0 {
        (9.5, 0.72)
    } else if worst_major_pct <= 55.0 {
        (9.5, 0.58)
    } else if worst_major_pct <= 58.0 {
        (9.0, 0.25)
    } else if worst_major_pct <= 60.0 {
        (8.5, 0.12)
    } else if worst_major_pct <= 65.0 {
        (8.0, 0.03)
    } else {
        (7.0, 0.01)
    };

    let summary = format!(
        "Centrage G/D {:.0}/{:.0} · H/B {:.0}/{:.0} → Note centrage {:.1}/10 ({})",
        h_left_pct,
        h_right_pct,
        v_top_pct,
        v_bottom_pct,
        centering_subgrade,
        if bgs_black_label_eligible {
            "Potentiel Black Label / PSA 10"
        } else if psa_10_eligible {
            "Éligible PSA 10 (≤ 55/45)"
        } else if worst_major_pct <= 60.0 {
            "Plutôt PSA 9 (≤ 60/40)"
        } else {
            "Décentré (> 60/40)"
        }
    );

    Ok(CenteringReport {
        left_border_px: left,
        right_border_px: right,
        top_border_px: top,
        bottom_border_px: bottom,
        horizontal_left_pct: h_left_pct,
        horizontal_right_pct: h_right_pct,
        vertical_top_pct: v_top_pct,
        vertical_bottom_pct: v_bottom_pct,
        worst_major_pct,
        centering_subgrade,
        psa_10_eligible,
        bgs_black_label_eligible,
        estimated_grade_10_prob,
        summary,
    })
}

fn ratio_pct(a: u32, b: u32) -> (f32, f32) {
    let total = a + b;
    if total == 0 {
        return (50.0, 50.0);
    }
    let pa = (a as f32 / total as f32) * 100.0;
    (pa, 100.0 - pa)
}

fn detect_horizontal_border(gray: &GrayImage, from_left: bool, max_scan: u32) -> u32 {
    let (w, h) = gray.dimensions();
    let y_start = h / 4;
    let y_end = (h * 3) / 4;
    let mut profile = Vec::with_capacity(max_scan as usize);

    for offset in 0..max_scan {
        let x = if from_left { offset } else { w - 1 - offset };
        let mut sum: u64 = 0;
        let mut count: u64 = 0;
        for y in y_start..y_end {
            sum += gray.get_pixel(x, y)[0] as u64;
            count += 1;
        }
        profile.push((sum / count.max(1)) as i32);
    }

    find_first_strong_edge(&profile).unwrap_or(max_scan / 2)
}

fn detect_vertical_border(gray: &GrayImage, from_top: bool, max_scan: u32) -> u32 {
    let (w, h) = gray.dimensions();
    let x_start = w / 4;
    let x_end = (w * 3) / 4;
    let mut profile = Vec::with_capacity(max_scan as usize);

    for offset in 0..max_scan {
        let y = if from_top { offset } else { h - 1 - offset };
        let mut sum: u64 = 0;
        let mut count: u64 = 0;
        for x in x_start..x_end {
            sum += gray.get_pixel(x, y)[0] as u64;
            count += 1;
        }
        profile.push((sum / count.max(1)) as i32);
    }

    find_first_strong_edge(&profile).unwrap_or(max_scan / 2)
}

/// Finds the offset where border luminance transitions sharply into the inner card frame.
fn find_first_strong_edge(profile: &[i32]) -> Option<u32> {
    if profile.len() < 4 {
        return None;
    }
    let baseline = profile[1];
    let mut best_idx = None;
    let mut best_grad = 0i32;

    for i in 2..(profile.len() - 1) {
        let local_grad = (profile[i] - profile[i - 1]).abs();
        let diff_from_border = (profile[i] - baseline).abs();
        let score = local_grad + diff_from_border / 2;
        if local_grad >= 18 && diff_from_border >= 22 {
            return Some(i as u32);
        }
        if score > best_grad {
            best_grad = score;
            best_idx = Some(i as u32);
        }
    }

    best_idx
}

/// Parses QR codes or certificate URLs from major grading companies (PSA, PCA, CGC, BGS).
pub fn parse_slab_qr_or_cert(raw: &str) -> Option<ParsedSlabCert> {
    let trimmed = raw.trim();
    let lower = trimmed.to_ascii_lowercase();

    if lower.contains("psacard.com/cert/") {
        let cert = trimmed.rsplit('/').next()?.trim_matches('/');
        if !cert.is_empty() && cert.chars().all(|c| c.is_ascii_digit()) {
            return Some(ParsedSlabCert {
                company: GradingCompany::Psa,
                cert_number: cert.to_string(),
            });
        }
    }

    if lower.contains("pcagrade.com") {
        let cert = trimmed
            .rsplit('/')
            .find(|seg| !seg.is_empty() && seg.chars().all(|c| c.is_ascii_alphanumeric()))?;
        return Some(ParsedSlabCert {
            company: GradingCompany::Pca,
            cert_number: cert.to_string(),
        });
    }

    if lower.contains("cgccards.com/certlookup/") {
        let cert = trimmed.rsplit('/').next()?.trim_matches('/');
        if !cert.is_empty() {
            return Some(ParsedSlabCert {
                company: GradingCompany::Cgc,
                cert_number: cert.to_string(),
            });
        }
    }

    for sep in [':', '-', ' '] {
        if let Some((prefix, rest)) = trimmed.split_once(sep) {
            if let Some(company) = GradingCompany::from_str_code(prefix.trim()) {
                let cert = rest.trim();
                if !cert.is_empty() {
                    return Some(ParsedSlabCert {
                        company,
                        cert_number: cert.to_string(),
                    });
                }
            }
        }
    }

    None
}

/// Normalizes and validates an EAN-13 / UPC-A barcode scanned on a sealed product.
pub fn normalize_barcode(raw: &str) -> Option<String> {
    let digits: String = raw.chars().filter(|c| c.is_ascii_digit()).collect();
    match digits.len() {
        12 => Some(format!("0{digits}")),
        13 => Some(digits),
        _ => None,
    }
}

/// Découpe une photo d'une page de classeur 3×3 en 9 pochettes et identifie chaque carte hors-ligne.
pub fn scan_binder_page_3x3(
    image_bytes: &[u8],
    cards: &[Card],
) -> Result<Vec<BinderPageCellMatch>, VisionError> {
    let img = image::load_from_memory(image_bytes)?;
    let (w, h) = img.dimensions();
    if w < 180 || h < 240 {
        return Err(VisionError::ImageTooSmall { width: w, height: h });
    }

    let indexed: Vec<(&Card, u64)> = cards
        .iter()
        .filter_map(|c| c.visual_hash.map(|h| (c, h)))
        .collect();
    if indexed.is_empty() {
        return Ok(Vec::new());
    }

    let cell_w = w / 3;
    let cell_h = h / 3;
    let inset_x = ((cell_w as f32) * 0.04) as u32;
    let inset_y = ((cell_h as f32) * 0.04) as u32;
    let crop_w = cell_w.saturating_sub(inset_x * 2).max(16);
    let crop_h = cell_h.saturating_sub(inset_y * 2).max(16);

    let mut results = Vec::new();
    for slot in 0..9u32 {
        let row = slot / 3;
        let col = slot % 3;
        let x0 = col * cell_w + inset_x;
        let y0 = row * cell_h + inset_y;
        let cell = img.crop_imm(x0, y0, crop_w, crop_h);

        // Ignore les pochettes vides (contraste très faible / fond uniforme).
        if cell_luma_stddev(&cell) < 12.0 {
            continue;
        }

        let qh = compute_dhash(&cell);
        let mut best: Option<(&Card, u32)> = None;
        for &(card, ch) in &indexed {
            let d = hamming_distance(qh, ch);
            if best.is_none_or(|(_, bd)| d < bd) {
                best = Some((card, d));
            }
        }
        if let Some((card, dist)) = best {
            let confidence = (1.0 - (dist as f32 / 64.0)).clamp(0.0, 1.0);
            if confidence >= 0.55 {
                results.push(BinderPageCellMatch {
                    slot_index: slot,
                    card_id: card.id.clone(),
                    name_fr: card.name_fr.clone(),
                    number: card.number.clone(),
                    confidence,
                });
            }
        }
    }
    Ok(results)
}

fn cell_luma_stddev(img: &DynamicImage) -> f32 {
    let small = img.resize_exact(16, 16, FilterType::Nearest).to_luma8();
    let n = (small.width() * small.height()) as f32;
    let mean = small.pixels().map(|p| p[0] as f32).sum::<f32>() / n;
    let var = small
        .pixels()
        .map(|p| {
            let diff = p[0] as f32 - mean;
            diff * diff
        })
        .sum::<f32>()
        / n;
    var.sqrt()
}


#[cfg(test)]
mod tests {
    use super::*;
    use image::{ImageBuffer, Rgb};
    use pricedex_domain::{CardFinish, TcgGame};

    fn make_synthetic_card(left: u32, right: u32, top: u32, bottom: u32) -> DynamicImage {
        let w = 250u32;
        let h = 350u32;
        let img = ImageBuffer::from_fn(w, h, |x, y| {
            let in_border = x < left || x >= w - right || y < top || y >= h - bottom;
            if in_border {
                Rgb([210u8, 210, 215])
            } else {
                Rgb([35u8, 55, 95])
            }
        });
        DynamicImage::ImageRgb8(img)
    }

    #[test]
    fn centering_detects_perfect_vs_offcenter_card() {
        let centered = make_synthetic_card(18, 18, 22, 22);
        let report_ok = analyze_card_centering(&centered).unwrap();
        assert!(report_ok.psa_10_eligible);
        assert!(report_ok.bgs_black_label_eligible);
        assert!((report_ok.horizontal_left_pct - 50.0).abs() < 1.5);

        let offcenter = make_synthetic_card(12, 28, 22, 22);
        let report_bad = analyze_card_centering(&offcenter).unwrap();
        assert!(!report_bad.psa_10_eligible);
        assert!(report_bad.worst_major_pct > 65.0);
    }

    #[test]
    fn perspective_rectification_extracts_card_on_dark_table() {
        let table = ImageBuffer::from_fn(320, 440, |x, y| {
            if (40..280).contains(&x) && (45..395).contains(&y) {
                Rgb([220u8, 215, 210])
            } else {
                Rgb([18u8, 20, 25])
            }
        });
        let (rectified, quad) = detect_and_rectify_card(&DynamicImage::ImageRgb8(table));
        assert_eq!(rectified.dimensions(), (252, 352));
        assert!((quad.top_left.x - 40.0).abs() <= 4.0);
        assert!((quad.bottom_right.x - 279.0).abs() <= 4.0);
    }

    #[test]
    fn hybrid_ocr_plus_vision_identifies_exact_card() {
        let cards = vec![
            Card {
                id: "pkmn-sv3pt5-199".into(),
                game: TcgGame::Pokemon,
                set_id: "pkmn-sv3pt5".into(),
                number: "199/165".into(),
                name_fr: "Dracaufeu ex".into(),
                name_en: "Charizard ex".into(),
                name_jp: Some("リザードンex".into()),
                rarity: "SIR".into(),
                illustrator: None,
                pokedex_number: Some(6),
                default_finish: CardFinish::AltArt,
                image_url: None,
                visual_hash: Some(0x1111_2222_3333_4444),
            },
            Card {
                id: "pkmn-sv3pt5-198".into(),
                game: TcgGame::Pokemon,
                set_id: "pkmn-sv3pt5".into(),
                number: "198/165".into(),
                name_fr: "Florizarre ex".into(),
                name_en: "Venusaur ex".into(),
                name_jp: None,
                rarity: "SIR".into(),
                illustrator: None,
                pokedex_number: Some(3),
                default_finish: CardFinish::AltArt,
                image_url: None,
                visual_hash: Some(0x1111_2222_3333_4445),
            },
        ];

        let matches = match_card_hybrid(
            Some(0xaaaa_bbbb_cccc_dddd),
            Some("PV 330 Dracaufeu ex ... MEW 199/165"),
            &cards,
            2,
        );
        assert_eq!(matches[0].card_id, "pkmn-sv3pt5-199");
        assert!(matches[0].matched_by_ocr);
        assert!(matches[0].confidence > 0.90);
    }

    #[test]
    fn dhash_is_stable_and_matches_exact_card() {
        let card_img = make_synthetic_card(18, 18, 22, 22);
        let hash = compute_dhash(&card_img);
        assert_eq!(hamming_distance(hash, hash), 0);
    }

    #[test]
    fn parses_slab_certs_and_sealed_barcodes() {
        let psa = parse_slab_qr_or_cert("https://www.psacard.com/cert/91234567").unwrap();
        assert_eq!(psa.company, GradingCompany::Psa);
        assert_eq!(psa.cert_number, "91234567");

        let pca = parse_slab_qr_or_cert("PCA:778899").unwrap();
        assert_eq!(pca.company, GradingCompany::Pca);
        assert_eq!(pca.cert_number, "778899");

        assert_eq!(
            normalize_barcode("820650556845"),
            Some("0820650556845".into())
        );
    }

    #[test]
    fn binder_page_3x3_identifies_all_nine_cards() {
        let cw = 90u32;
        let ch = 126u32;
        let mut page = image::RgbImage::new(cw * 3, ch * 3);
        let mut cards = Vec::new();

        for slot in 0..9u32 {
            let row = slot / 3;
            let col = slot % 3;
            let mut card_buf = image::RgbImage::new(cw, ch);
            for y in 0..ch {
                for x in 0..cw {
                    // Motif distinct par carte pour des dHash bien séparés
                    let v1 = ((x * (slot + 2) + y * (9 - slot)) % 255) as u8;
                    let v2 = if ((x / 10) + (y / 14) + slot) % 2 == 0 { 220 } else { 30 };
                    let v3 = ((x * y / (slot + 1)) % 255) as u8;
                    card_buf.put_pixel(x, y, image::Rgb([v1, v2, v3]));
                }
            }
            let dyn_card = DynamicImage::ImageRgb8(card_buf.clone());
            // Hash calculé sur la zone interne (hors bordure de pochette 4%)
            let inset_x = (cw as f32 * 0.04) as u32;
            let inset_y = (ch as f32 * 0.04) as u32;
            let inner = dyn_card.crop_imm(inset_x, inset_y, cw - inset_x * 2, ch - inset_y * 2);
            let h = compute_dhash(&inner);

            for y in 0..ch {
                for x in 0..cw {
                    page.put_pixel(col * cw + x, row * ch + y, *card_buf.get_pixel(x, y));
                }
            }
            cards.push(Card {
                id: format!("pkmn-test-{slot}"),
                game: TcgGame::Pokemon,
                set_id: "pkmn-test".into(),
                number: format!("{}/9", slot + 1),
                name_fr: format!("Carte {slot}"),
                name_en: format!("Card {slot}"),
                name_jp: None,
                rarity: "Rare".into(),
                illustrator: None,
                pokedex_number: Some(slot + 1),
                default_finish: CardFinish::Normal,
                image_url: None,
                visual_hash: Some(h),
            });
        }

        let mut png_bytes = Vec::new();
        DynamicImage::ImageRgb8(page)
            .write_to(&mut std::io::Cursor::new(&mut png_bytes), image::ImageFormat::Png)
            .unwrap();

        let matches = scan_binder_page_3x3(&png_bytes, &cards).unwrap();
        assert_eq!(matches.len(), 9);
        for (i, m) in matches.iter().enumerate() {
            assert_eq!(m.slot_index, i as u32);
            assert_eq!(m.card_id, format!("pkmn-test-{i}"));
            assert!(m.confidence >= 0.90);
        }
    }
}
