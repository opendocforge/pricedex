pub mod card_detect;
pub mod ocr_index;
mod printed_language;
pub mod rectify;
pub mod sealed_index;
pub mod slab_label;
pub mod cutout;
pub mod tone;
pub mod visual_index;

use image::{imageops::FilterType, DynamicImage, GenericImageView, GrayImage};
use pricedex_domain::{CardLanguage, GradingCompany};
use serde::{Deserialize, Serialize};
use thiserror::Error;

pub use card_detect::{
    detect_card, detect_card_gray, detect_card_hypotheses, detect_card_hypotheses_gray, detect_card_luma, CardDetection,
    CARD_ASPECT,
};
pub use ocr_index::{FusionWeights, ScanIndex, SetScanMeta};
pub use visual_index::{locate_guided, locate_guided_in, locate_product, stored_signature, GuidedLocation, ProductView, Signature, VisualIndex, VisualMatch};
pub use rectify::{rectify_card_perspective, CardQuad, Point2f};
pub use sealed_index::{SealedIndex, SealedMatch, SealedName};
pub use slab_label::{read_slab_label, slab_label_view, SlabLabel};
pub use cutout::{cut_out_product, CutOut};
pub use tone::{card_tone, CardTone};

#[derive(Debug, Error)]
pub enum VisionError {
    #[error("failed to decode image: {0}")]
    Decode(#[from] image::ImageError),
    #[error("image too small ({width}x{height}) for analysis")]
    ImageTooSmall { width: u32, height: u32 },
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct ScanCandidate {
    pub card_id: String,
    pub name_fr: String,
    pub number: String,
    /// Probabilité que ce soit la bonne carte, entre 0 et 1.
    pub confidence: f32,
    pub matched_by_ocr: bool,
    /// Langue imprimée, si le texte lu le dit.
    pub language: Option<CardLanguage>,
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

/// Cadre de visée par défaut : rectangle 63:88 centré, 62 % de la largeur de la photo.
pub fn guide_frame_quad(w: u32, h: u32) -> CardQuad {
    centered_quad(w, h, 0.62)
}

/// Rectangle 63:88 centré, de `share` de la largeur de l'image (90 % de sa hauteur au plus).
fn centered_quad(w: u32, h: u32, share: f32) -> CardQuad {
    let (wf, hf) = (w as f32, h as f32);
    let mut cw = wf * share;
    let mut ch = cw / CARD_ASPECT;
    if ch > hf * 0.9 {
        ch = hf * 0.9;
        cw = ch * CARD_ASPECT;
    }
    let (x0, y0) = ((wf - cw) / 2.0, (hf - ch) / 2.0);
    CardQuad {
        top_left: Point2f { x: x0, y: y0 },
        top_right: Point2f { x: x0 + cw, y: y0 },
        bottom_right: Point2f { x: x0 + cw, y: y0 + ch },
        bottom_left: Point2f { x: x0, y: y0 + ch },
    }
}

/// Computes dHash directly on already-cropped official card art (e.g., TCGdex `low.webp`).
pub fn compute_dhash_from_flat_bytes(image_bytes: &[u8]) -> Result<u64, VisionError> {
    let img = image::load_from_memory(image_bytes)?;
    Ok(compute_dhash(&img))
}

/// Folds accents and punctuation into clean space-separated lowercase ASCII tokens.
pub(crate) fn fold_ascii_lower(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_space = true;
    for ch in input.chars() {
        let mapped: Option<&str> = match ch {
            'é' | 'è' | 'ê' | 'ë' | 'É' | 'È' | 'Ê' | 'Ë' => Some("e"),
            'à' | 'á' | 'â' | 'ä' | 'ã' | 'À' | 'Á' | 'Â' | 'Ä' | 'Ã' => Some("a"),
            'ì' | 'í' | 'î' | 'ï' | 'Ì' | 'Í' | 'Î' | 'Ï' => Some("i"),
            'ò' | 'ó' | 'ô' | 'ö' | 'õ' | 'Ò' | 'Ó' | 'Ô' | 'Ö' | 'Õ' => Some("o"),
            'ù' | 'ú' | 'û' | 'ü' | 'Ù' | 'Ú' | 'Û' | 'Ü' => Some("u"),
            'ß' => Some("ss"),
            'ç' | 'Ç' => Some("c"),
            'œ' | 'Œ' => Some("oe"),
            'æ' | 'Æ' => Some("ae"),
            'ÿ' | 'Ÿ' => Some("y"),
            'ñ' | 'Ñ' => Some("n"),
            '×' => Some("x"),
            c if c.is_ascii_alphanumeric() => {
                out.push(c.to_ascii_lowercase());
                prev_space = false;
                continue;
            }
            _ => None,
        };
        if let Some(s) = mapped {
            out.push_str(s);
            prev_space = false;
        } else if !prev_space {
            out.push(' ');
            prev_space = true;
        }
    }
    out.trim().to_string()
}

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

    find_border_edge(&profile, w).unwrap_or(max_scan / 2)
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

    find_border_edge(&profile, h).unwrap_or(max_scan / 2)
}

/// Finds the offset where border luminance transitions sharply into the inner card frame.
/// Largeur de la bordure imprimée à partir d'un profil pris depuis le bord de l'image.
///
/// Une carte redressée d'après un contour un peu trop large garde un liseré de table de
/// quelques pixels : si un saut franc apparaît dans les premiers 1,5 % de la dimension, c'est
/// le vrai bord de la carte, et la bordure se mesure à partir de lui.
fn find_border_edge(profile: &[i32], dimension: u32) -> Option<u32> {
    let outer_limit = ((dimension as f32 * 0.015) as usize).min(profile.len().saturating_sub(5));
    let mut outer = 0usize;
    let mut strongest = 0i32;
    for i in 1..=outer_limit {
        let grad = (profile[i] - profile[i - 1]).abs();
        if grad >= 30 && grad > strongest {
            strongest = grad;
            outer = i;
        }
    }
    find_first_strong_edge(&profile[outer..])
}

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

/// Confiance minimale pour nommer une carte du classeur sans que l'utilisateur la confirme.
const BINDER_CONFIDENCE: f32 = 0.35;

/// Découpe une photo d'une page de classeur 3×3 en 9 pochettes et identifie chaque carte hors
/// ligne. Une pochette vide ou une carte qui ne ressemble à aucune connue est laissée de côté.
pub fn scan_binder_page_3x3(
    page: &DynamicImage,
    visual: &VisualIndex,
    scan: &ScanIndex,
) -> Result<Vec<BinderPageCellMatch>, VisionError> {
    let (w, h) = page.dimensions();
    if w < 180 || h < 240 {
        return Err(VisionError::ImageTooSmall { width: w, height: h });
    }
    let identify = |slot: u32| {
        let (cell_w, cell_h) = (w / 3, h / 3);
        let (x, y) = (slot % 3 * cell_w, slot / 3 * cell_h);
        let (inset_x, inset_y) = (cell_w / 25, cell_h / 25);
        let inner = page.crop_imm(x + inset_x, y + inset_y, cell_w - 2 * inset_x, cell_h - 2 * inset_y);
        if cell_luma_stddev(&inner) < 12.0 {
            return None; // pochette vide
        }
        // Un peu de marge autour : la page n'est jamais cadrée au millimètre.
        let (mx, my) = (cell_w / 12, cell_h / 12);
        let (x0, y0) = (x.saturating_sub(mx), y.saturating_sub(my));
        let cell = page.crop_imm(x0, y0, (x + cell_w + mx).min(w) - x0, (y + cell_h + my).min(h) - y0);
        let guide = centered_quad(cell.width(), cell.height(), 0.80);
        let located = locate_guided_in(&cell, visual, &guide);
        let best = scan.match_photo(&visual.similarities(&located.signature), None, 1).into_iter().next()?;
        (best.confidence >= BINDER_CONFIDENCE).then_some(BinderPageCellMatch {
            slot_index: slot,
            card_id: best.card_id,
            name_fr: best.name_fr,
            number: best.number,
            confidence: best.confidence,
        })
    };
    let threads = std::thread::available_parallelism().map_or(2, |n| n.get()).min(4) as u32;
    let mut found: Vec<BinderPageCellMatch> = std::thread::scope(|s| {
        let workers: Vec<_> = (0..threads)
            .map(|t| s.spawn(move || (t..9).step_by(threads as usize).filter_map(identify).collect::<Vec<_>>()))
            .collect();
        workers.into_iter().flat_map(|w| w.join().unwrap_or_default()).collect()
    });
    found.sort_by_key(|m| m.slot_index);
    Ok(found)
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

    /// Pré-gradation : la carte est d'abord détourée dans la photo puis redressée ; le centrage
    /// se mesure sur cette carte redressée, pas sur un cadre de visée qui inclut la table.
    #[test]
    fn centering_is_measured_on_the_card_located_in_a_photo() {
        let place_on_table = |card: &DynamicImage| {
            let card = card.to_rgb8();
            let (cw, ch) = card.dimensions();
            let (ox, oy) = (70u32, 95u32);
            DynamicImage::ImageRgb8(ImageBuffer::from_fn(420, 560, |x, y| {
                if x >= ox && y >= oy && x < ox + cw && y < oy + ch {
                    *card.get_pixel(x - ox, y - oy)
                } else {
                    Rgb([28u8, 24, 22])
                }
            }))
        };
        let straightened = |photo: &DynamicImage| {
            let located = locate_guided(photo, VisualIndex::embedded());
            assert!(located.detected);
            rectify_card_perspective(photo, &located.edge, 630, 880)
        };

        let centered = place_on_table(&make_synthetic_card(18, 18, 22, 22));
        let report = analyze_card_centering(&straightened(&centered)).unwrap();
        assert!(report.psa_10_eligible, "{}", report.summary);

        let offcenter = place_on_table(&make_synthetic_card(12, 28, 22, 22));
        let report = analyze_card_centering(&straightened(&offcenter)).unwrap();
        assert!(!report.psa_10_eligible, "{}", report.summary);
        assert!(report.horizontal_left_pct < 40.0, "{}", report.summary);
    }

    #[test]
    fn dhash_is_stable_and_matches_exact_card() {
        let card_img = make_synthetic_card(18, 18, 22, 22);
        let hash = compute_dhash(&card_img);
        assert_eq!(hash, compute_dhash(&card_img.resize_exact(500, 700, FilterType::Triangle)));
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
}
