//! Étiquette d'une carte gradée : société, note et numéro de certificat, d'après le texte lu.

use image::{DynamicImage, GenericImageView};
use pricedex_domain::GradingCompany;

use crate::rectify::{homography_from_unit, rectify_card_perspective, CardQuad, Point2f};

#[derive(Debug, Clone, PartialEq)]
pub struct SlabLabel {
    pub company: GradingCompany,
    /// Absente quand elle n'est pas lisible : l'utilisateur la choisit.
    pub grade: Option<f32>,
    pub cert_number: Option<String>,
}

/// Mentions imprimées à côté de la note, les plus longues d'abord. La seconde valeur est la note
/// chez Beckett, dont l'échelle est décalée d'un demi-point.
const MENTIONS: [(&str, f32, f32); 17] = [
    ("PRISTINE", 10.0, 10.0),
    ("GEM MINT", 10.0, 9.5),
    ("GEM MT", 10.0, 9.5),
    ("NEAR MINT-MINT", 8.0, 8.0),
    ("NEAR MINT/MINT", 8.0, 8.0),
    ("NM/MINT", 8.0, 8.0),
    ("NM-MT", 8.0, 8.0),
    ("NM MT", 8.0, 8.0),
    ("NEAR MINT", 7.0, 7.0),
    ("EX-MT", 6.0, 6.0),
    ("EX MT", 6.0, 6.0),
    ("EX/NM", 6.0, 6.0),
    ("VG-EX", 4.0, 4.0),
    ("VG EX", 4.0, 4.0),
    ("MINT", 9.0, 9.0),
    ("NM", 7.0, 7.0),
    ("VG", 3.0, 3.0),
];

/// Sous-notes de Beckett et de CGC : leurs chiffres ne sont pas la note de la carte.
const SUBGRADES: [&str; 8] = ["CENTERING", "CORNERS", "EDGES", "SURFACE", "CENTRAGE", "COINS", "BORDS", "TRANCHES"];

/// Zone de l'étiquette autour d'une carte en boîtier, en largeurs et hauteurs de carte : au-dessus,
/// un peu plus large que la carte.
const LABEL_SIDE: f32 = 0.16;
const LABEL_TOP: f32 = -0.46;
const LABEL_BOTTOM: f32 = -0.01;

/// Vue de face de la zone au-dessus de la carte, où se trouve l'étiquette d'un boîtier. `None`
/// quand elle sort de la photo.
pub fn slab_label_view(photo: &DynamicImage, card: &CardQuad) -> Option<DynamicImage> {
    let m = homography_from_unit(card)?;
    let (pw, ph) = photo.dimensions();
    let at = |u: f32, v: f32| {
        let d = m[6] * u + m[7] * v + 1.0;
        Point2f { x: (m[0] * u + m[1] * v + m[2]) / d, y: (m[3] * u + m[4] * v + m[5]) / d }
    };
    let inside = |p: Point2f| p.x > 0.0 && p.y > 0.0 && p.x < pw as f32 && p.y < ph as f32;
    // La moitié basse de l'étiquette doit être visible.
    if !inside(at(0.1, -0.2)) || !inside(at(0.9, -0.2)) {
        return None;
    }
    let quad = CardQuad {
        top_left: at(-LABEL_SIDE, LABEL_TOP),
        top_right: at(1.0 + LABEL_SIDE, LABEL_TOP),
        bottom_right: at(1.0 + LABEL_SIDE, LABEL_BOTTOM),
        bottom_left: at(-LABEL_SIDE, LABEL_BOTTOM),
    };
    let width = ((quad.top_left.x - quad.top_right.x).hypot(quad.top_left.y - quad.top_right.y) as u32).clamp(640, 1600);
    let shape = (LABEL_BOTTOM - LABEL_TOP) * 88.0 / ((1.0 + 2.0 * LABEL_SIDE) * 63.0);
    Some(rectify_card_perspective(photo, &quad, width, (width as f32 * shape) as u32))
}

/// Lit une étiquette. `None` quand le texte n'en est pas une : une société doit être nommée, avec
/// une note ou un certificat.
pub fn read_slab_label(text: &str) -> Option<SlabLabel> {
    let upper = text.to_uppercase();
    let company = company_in(&upper)?;
    let cert_number = certificate(&upper);
    let grade = grade_in(&upper, company);
    (grade.is_some() || cert_number.is_some()).then_some(SlabLabel { company, grade, cert_number })
}

fn company_in(text: &str) -> Option<GradingCompany> {
    let words = || text.split(|c: char| !c.is_alphanumeric());
    let named = |name: &str| words().any(|w| w == name);
    if named("PSA") || named("PSA10") || named("PSA9") {
        Some(GradingCompany::Psa)
    } else if named("CGC") {
        Some(GradingCompany::Cgc)
    } else if named("BGS") || named("BECKETT") {
        Some(GradingCompany::Bgs)
    } else if named("PCA") || text.contains("PCAGRADE") {
        Some(GradingCompany::Pca)
    } else if text.replace(' ', "").contains("COLLECTAURA") {
        Some(GradingCompany::CollectAura)
    } else if named("ACE") && named("GRADING") {
        // « ACE » seul est aussi une mention de carte (« ACE SPEC »).
        Some(GradingCompany::Ace)
    } else {
        None
    }
}

/// Numéro de certificat : la plus longue suite de 6 à 10 chiffres, parfois coupée par des espaces.
fn certificate(text: &str) -> Option<String> {
    let mut best = String::new();
    for line in text.lines() {
        let mut run = String::new();
        for c in line.chars().chain(std::iter::once('.')) {
            match c {
                '0'..='9' => run.push(c),
                // Coupure de lecture au milieu du numéro.
                ' ' if run.len() >= 4 => {}
                _ => {
                    if (6..=10).contains(&run.len()) && run.len() > best.len() {
                        best.clone_from(&run);
                    }
                    run.clear();
                }
            }
        }
    }
    (!best.is_empty()).then_some(best)
}

fn grade_in(text: &str, company: GradingCompany) -> Option<f32> {
    let mut shown: Vec<f32> = Vec::new();
    let mut after_subgrade = false;
    let mut mention: Option<f32> = None;
    for line in text.lines() {
        let line = line.trim();
        let subgrade = SUBGRADES.iter().any(|s| line.contains(s));
        if !subgrade {
            if mention.is_none() {
                mention = MENTIONS.iter().find(|(m, ..)| has_phrase(line, m)).map(|&(_, usual, beckett)| {
                    if company == GradingCompany::Bgs { beckett } else { usual }
                });
            }
            let numbers: Vec<f32> = line.split_whitespace().filter_map(grade_number).collect();
            // Une note est seule sur sa ligne, ou à côté de sa mention ou de la société.
            let beside = MENTIONS.iter().any(|(m, ..)| has_phrase(line, m)) || company_in(line).is_some();
            let lonely = line.split_whitespace().count() == 1;
            if !after_subgrade && (beside || lonely) {
                shown.extend(numbers);
            }
        }
        // Une sous-note peut être lue à la ligne suivante.
        after_subgrade = subgrade && !line.chars().any(|c| c.is_ascii_digit());
    }
    match mention {
        // Le chiffre le plus proche de la mention, sinon la mention seule.
        Some(m) => shown.into_iter().filter(|g| (g - m).abs() <= 1.0).min_by(|a, b| (a - m).abs().total_cmp(&(b - m).abs())).or(Some(m)),
        None => {
            shown.dedup();
            (shown.len() == 1).then(|| shown[0])
        }
    }
}

/// `10`, `9.5`, `9,5` ou `10+` ; ni « #9 » ni « 4/102 », qui sont des numéros de carte.
fn grade_number(word: &str) -> Option<f32> {
    let value: f32 = word.trim_end_matches('+').replace(',', ".").parse().ok()?;
    let half = (value * 2.0).fract() == 0.0;
    (half && (1.0..=10.0).contains(&value) && word.starts_with(|c: char| c.is_ascii_digit() && c != '0')).then_some(value)
}

fn has_phrase(line: &str, phrase: &str) -> bool {
    line.match_indices(phrase).any(|(at, _)| {
        let edge = |c: Option<char>| c.is_none_or(|c| !c.is_alphabetic());
        edge(line[..at].chars().next_back()) && edge(line[at + phrase.len()..].chars().next())
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn read(text: &str) -> (GradingCompany, Option<f32>, Option<String>) {
        let l = read_slab_label(text).expect(text);
        (l.company, l.grade, l.cert_number)
    }

    #[test]
    fn labels_of_each_company_are_read() {
        use GradingCompany::*;
        let cert = |s: &str| Some(s.to_string());
        assert_eq!(read("2023 POKEMON MEW EN\nCHARIZARD ex\nSPECIAL ILLUSTRATION RARE\n#199\nGEM MT\n10\nPSA\n91234567"), (Psa, Some(10.0), cert("91234567")));
        assert_eq!(read("1999 POKEMON GAME #4\nCHARIZARD-HOLO\nNM-MT 8\nPSA 1234 5678"), (Psa, Some(8.0), cert("12345678")));
        assert_eq!(read("CGC\nCharizard ex\n151 - 199/165\nGEM MINT\n10\n4123456789"), (Cgc, Some(10.0), cert("4123456789")));
        assert_eq!(
            read("BECKETT\n2021 POKEMON\nCENTERING 9.5\nCORNERS\n10\nEDGES 9.5\nSURFACE 9\nGEM MINT\n9.5\n0012345678"),
            (Bgs, Some(9.5), cert("0012345678"))
        );
        assert_eq!(read("PCA\nDRACAUFEU EX\n151 199/165\n9,5\n778899"), (Pca, Some(9.5), cert("778899")));
        assert_eq!(read("ACE GRADING\nPIKACHU\nGEM MINT 10"), (Ace, Some(10.0), None));
    }

    #[test]
    fn a_grade_is_never_guessed() {
        // Deux chiffres possibles, aucune mention : l'utilisateur choisira.
        assert_eq!(read("PCA\n9\n10\n778899").1, None);
        assert_eq!(read("PSA\n#9\n4/102\n12345678").1, None);
    }

    #[test]
    fn other_texts_are_not_labels() {
        assert_eq!(read_slab_label("ACE SPEC\nMaster Ball\n153/162"), None);
        assert_eq!(read_slab_label("©2023 Pokémon / Nintendo\n12345678"), None);
        assert_eq!(read_slab_label("PSA"), None);
        assert_eq!(read_slab_label(""), None);
    }
}
