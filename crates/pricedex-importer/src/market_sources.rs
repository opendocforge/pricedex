//! Sources publiques du flux de prix, au-delà de TCGdex :
//!
//! - les fichiers publics de Cardmarket (guide des prix et liste des produits scellés), pour
//!   coter les scellés au prix affiché sur Cardmarket ;
//! - pokemontcg.io, dont la redirection `prices.pokemontcg.io/cardmarket/<id>` ouvre la fiche
//!   exacte d'une carte sur Cardmarket ;
//! - tcgcsv.com (copie quotidienne des prix TCGplayer), pour les scellés absents de Cardmarket.

use std::collections::{HashMap, HashSet};

use serde::Deserialize;

pub const CARDMARKET_PRICE_GUIDE_URL: &str =
    "https://downloads.s3.cardmarket.com/productCatalog/priceGuide/price_guide_6.json";
pub const CARDMARKET_NONSINGLES_URL: &str =
    "https://downloads.s3.cardmarket.com/productCatalog/productList/products_nonsingles_6.json";
pub const PTCG_API: &str = "https://api.pokemontcg.io/v2";
pub const TCGCSV_API: &str = "https://tcgcsv.com/tcgplayer";
/// Catégories TCGplayer : Pokémon, Pokémon Japon, One Piece, Lorcana.
pub const TCGCSV_CATEGORIES: [u32; 4] = [3, 85, 68, 71];

// ---------------------------------------------------------------------------------------------
// Cardmarket
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CmPriceGuide {
    #[serde(default)]
    pub created_at: Option<String>,
    pub price_guides: Vec<CmPriceEntry>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CmPriceEntry {
    pub id_product: i64,
    #[serde(default)]
    pub id_category: i64,
    #[serde(default)]
    pub avg: Option<f64>,
    #[serde(default)]
    pub low: Option<f64>,
    #[serde(default)]
    pub trend: Option<f64>,
    #[serde(default)]
    pub avg1: Option<f64>,
    #[serde(default)]
    pub avg7: Option<f64>,
    #[serde(default)]
    pub avg30: Option<f64>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct CmProductList {
    pub products: Vec<CmProduct>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CmProduct {
    pub id_product: i64,
    pub name: String,
    #[serde(default)]
    pub category_name: String,
    #[serde(default)]
    pub id_expansion: i64,
}

/// Un scellé du catalogue, tel que l'appariement en a besoin.
#[derive(Debug, Clone)]
pub struct SealedRef {
    pub id: String,
    pub name_en: String,
    /// Catégorie du catalogue (`booster_box`, `elite_trainer_box`, `tin`…).
    pub category: String,
}

/// Famille de produit, pour ne comparer qu'un display à un display, une ETB à une ETB…
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Family {
    Display,
    Etb,
    Tin,
    Booster,
    Blister,
    Deck,
    Box,
    Case,
}

fn has_word(name: &str, word: &str) -> bool {
    name.split(|c: char| !c.is_ascii_alphanumeric())
        .any(|w| w.eq_ignore_ascii_case(word))
}

fn family_of_catalog(category: &str, name: &str) -> Family {
    let lower = name.to_lowercase();
    if has_word(&lower, "case") {
        return Family::Case;
    }
    match category {
        "booster_box" => Family::Display,
        "elite_trainer_box" => Family::Etb,
        "tin" => Family::Tin,
        _ if lower.contains("deck") => Family::Deck,
        "blister" if lower.contains("blister") => Family::Blister,
        "blister" if lower.contains("booster") => Family::Booster,
        "blister" => Family::Blister,
        _ => Family::Box,
    }
}

fn family_of_cardmarket(p: &CmProduct) -> Option<Family> {
    if has_word(&p.name, "case") {
        return Some(Family::Case);
    }
    Some(match p.category_name.as_str() {
        "Pokémon Display" => Family::Display,
        "Pokémon Elite Trainer Boxes" => Family::Etb,
        "Pokémon Tins" => Family::Tin,
        "Pokémon Booster" => Family::Booster,
        "Pokémon Blisters" => Family::Blister,
        "Pokémon Theme Decks" | "Pokémon Trainer Kits" => Family::Deck,
        "Pokémon Box Set" => Family::Box,
        _ => return None,
    })
}

fn compatible(ours: Family, theirs: Family) -> bool {
    use Family::*;
    match ours {
        Display => theirs == Display,
        Etb => theirs == Etb,
        Case => theirs == Case,
        Booster => theirs == Booster,
        Tin => matches!(theirs, Tin | Box),
        Blister => matches!(theirs, Blister | Booster | Box),
        Deck => matches!(theirs, Deck | Box),
        Box => matches!(theirs, Box | Deck | Tin | Etb),
    }
}

/// Lettre accentuée → lettre simple (noms anglais : quelques « é » de « Pokémon »).
fn fold_char(c: char) -> char {
    match c {
        'à' | 'á' | 'â' | 'ä' | 'ã' | 'å' => 'a',
        'ç' => 'c',
        'è' | 'é' | 'ê' | 'ë' => 'e',
        'ì' | 'í' | 'î' | 'ï' => 'i',
        'ñ' => 'n',
        'ò' | 'ó' | 'ô' | 'ö' | 'õ' => 'o',
        'ù' | 'ú' | 'û' | 'ü' => 'u',
        'ř' => 'r',
        'š' => 's',
        'ž' => 'z',
        'ý' | 'ÿ' => 'y',
        c => c,
    }
}

const STOP_WORDS: [&str; 12] = [
    "pokemon",
    "tcg",
    "the",
    "of",
    "and",
    "a",
    "pack",
    "version",
    "international",
    "edition",
    "unlimited",
    "exclusive",
];

fn words(name: &str) -> Vec<String> {
    let folded: String = name
        .to_lowercase()
        .chars()
        .map(fold_char)
        .filter(|c| *c != '\'' && *c != '’')
        .collect::<String>()
        .replace('&', " and ");
    folded
        .split(|c: char| !c.is_ascii_alphanumeric())
        .filter(|w| !w.is_empty())
        .map(|w| {
            // Singulier : « Tins » = « Tin », « Collections » = « Collection ».
            if w.len() > 3 && w.ends_with('s') && !w.ends_with("ss") {
                w[..w.len() - 1].to_string()
            } else {
                w.to_string()
            }
        })
        .collect()
}

fn tokens(name: &str) -> HashSet<String> {
    words(name)
        .into_iter()
        .filter(|w| !STOP_WORDS.contains(&w.as_str()))
        .collect()
}

/// Préfixes de série que TCGplayer ajoute (« XY Phantom Forces ») et que Cardmarket omet.
const SERIES_PREFIXES: [&str; 8] = ["xy", "sm", "swsh", "sv", "bw", "dp", "hgss", "me"];

/// Jetons facultatifs :
/// - le préfixe de série en tête du nom, sauf pour un « Base Set » (« SM Base Set » n'est pas
///   le Set de Base de 1999) ;
/// - la mascotte entre crochets d'un deck à thème nommé (« "Ice Shock" [Black Kyurem] »),
///   absente du nom Cardmarket.
fn optional_tokens(name: &str) -> HashSet<String> {
    let mut out = HashSet::new();
    let all = words(name);
    if let Some(first) = all.first() {
        if SERIES_PREFIXES.contains(&first.as_str()) && !all.iter().any(|w| w == "base") {
            out.insert(first.clone());
        }
    }
    if !name.contains('"') {
        return out;
    }
    let mut rest = name;
    while let Some(start) = rest.find('[') {
        let Some(len) = rest[start..].find(']') else { break };
        out.extend(tokens(&rest[start + 1..start + len]));
        rest = &rest[start + len + 1..];
    }
    out
}

/// Produit Cardmarket correspondant à chaque scellé du catalogue (identifiant TCGplayer).
///
/// Appariement volontairement prudent : même famille de produit, tous les mots distinctifs du
/// nom du catalogue présents dans le nom Cardmarket, forte ressemblance, et un seul candidat
/// nettement en tête. Les produits « 1st Edition » sont écartés : Cardmarket n'a qu'une fiche
/// par produit, toutes éditions confondues. Un scellé non apparié garde sa cote TCGplayer.
pub fn match_sealed_to_cardmarket(
    sealed: &[SealedRef],
    products: &[CmProduct],
) -> HashMap<String, i64> {
    let candidates: Vec<(&CmProduct, HashSet<String>, Family)> = products
        .iter()
        .filter_map(|p| family_of_cardmarket(p).map(|f| (p, tokens(&p.name), f)))
        .collect();
    let mut index: HashMap<&str, Vec<usize>> = HashMap::new();
    for (i, (_, toks, _)) in candidates.iter().enumerate() {
        for t in toks {
            index.entry(t.as_str()).or_default().push(i);
        }
    }

    let mut out = HashMap::new();
    for s in sealed {
        let lower = s.name_en.to_lowercase();
        if lower.contains("1st edition") || lower.contains("shadowless") {
            continue;
        }
        let family = family_of_catalog(&s.category, &s.name_en);
        let cleaned = s.name_en.replace("(JP)", "");
        // Les noms TCGplayer commencent parfois par le nom de leur groupe : « SM - Forbidden
        // Light — Dusk Mane Necrozma Box ». On essaie aussi sans ce préfixe.
        let mut variants = vec![cleaned.clone()];
        if let Some((_, tail)) = cleaned.rsplit_once(" — ") {
            variants.push(tail.to_string());
        }

        let mut best: Option<(f64, i64)> = None;
        for name in &variants {
            let all = tokens(name);
            if all.is_empty() {
                continue;
            }
            let optional = optional_tokens(name);
            let required: HashSet<&String> = all.difference(&optional).collect();
            let mut seen = HashSet::new();
            let mut scored: Vec<(f64, i64)> = Vec::new();
            for t in &all {
                for &i in index.get(t.as_str()).into_iter().flatten() {
                    if !seen.insert(i) {
                        continue;
                    }
                    let (p, toks, fam) = &candidates[i];
                    if !compatible(family, *fam) || !required.iter().all(|r| toks.contains(*r)) {
                        continue;
                    }
                    let inter = all.intersection(toks).count() as f64;
                    let union = all.union(toks).count() as f64;
                    scored.push((inter / union, p.id_product));
                }
            }
            scored.sort_by(|a, b| b.0.total_cmp(&a.0));
            let Some(&(score, id)) = scored.first() else { continue };
            let second = scored.get(1).map(|s| s.0).unwrap_or(0.0);
            if score >= 0.6 && score - second >= 0.08 && best.is_none_or(|(b, _)| score > b) {
                best = Some((score, id));
            }
        }
        if let Some((_, id)) = best {
            out.insert(s.id.clone(), id);
        }
    }
    out
}

// ---------------------------------------------------------------------------------------------
// pokemontcg.io
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct PtcgSet {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub total: u32,
    #[serde(default)]
    pub printed_total: u32,
}

#[derive(Debug, Clone, Deserialize)]
pub struct PtcgList<T> {
    pub data: Vec<T>,
    #[serde(rename = "totalCount", default)]
    pub total_count: u32,
}

#[derive(Debug, Clone, Deserialize)]
pub struct PtcgCard {
    pub id: String,
    pub number: String,
}

/// Une extension du catalogue, telle que l'appariement en a besoin.
#[derive(Debug, Clone)]
pub struct SetRef {
    /// Identifiant du catalogue (`pkmn-sv03.5`).
    pub id: String,
    pub name_en: String,
    pub printed_total: u32,
    pub card_count: u32,
}

fn compact(s: &str) -> String {
    s.to_lowercase()
        .replace('&', "and")
        .chars()
        .map(fold_char)
        .filter(char::is_ascii_alphanumeric)
        .collect()
}

/// Identifiants pokemontcg.io probables d'une extension TCGdex : `sv03.5` → `sv3pt5`, `sv3.5`
/// ou `sv35` ; `sv01` → `sv1`.
fn ptcg_id_guesses(tcgdex_id: &str) -> Vec<String> {
    let raw = tcgdex_id.to_lowercase();
    let letters: String = raw.chars().take_while(|c| c.is_ascii_alphabetic()).collect();
    let rest = &raw[letters.len()..];
    let digits: String = rest.chars().take_while(|c| c.is_ascii_digit()).collect();
    if letters.is_empty() || digits.is_empty() {
        return vec![raw];
    }
    let number = digits.trim_start_matches('0');
    let number = if number.is_empty() { "0" } else { number };
    let tail = &rest[digits.len()..];
    match tail.strip_prefix(".5") {
        Some(suffix) => vec![
            format!("{letters}{number}pt5{suffix}"),
            format!("{letters}{number}5{suffix}"),
        ],
        None => vec![format!("{letters}{number}{tail}"), raw],
    }
}

/// Extensions que les règles automatiques ne relient pas (identifiant et nom trop différents),
/// vérifiées à la main sur la liste des extensions pokemontcg.io.
const PTCG_MANUAL_SETS: &[(&str, &str)] = &[
    ("pkmn-fut2020", "fut20"),  // Pokémon Futsal 2020 ↔ « Pokémon Futsal Collection »
    ("pkmn-30th-c", "me55c"),   // 30th Classic Collection ↔ « 30th Celebration: Classic Collection »
];

/// Extension du jeu mobile Pokémon Pocket (A1, A2b, B1a, P-A…) : cartes numériques, absentes de
/// Cardmarket comme de pokemontcg.io.
pub fn is_digital_only_set(set_id: &str) -> bool {
    let Some(raw) = set_id.strip_prefix("pkmn-") else { return false };
    let mut chars = raw.chars();
    match (chars.next(), chars.next()) {
        (Some('A' | 'B'), Some(d)) if d.is_ascii_digit() => true,
        (Some('P'), Some('-')) => true,
        _ => false,
    }
}

/// Extension pokemontcg.io de chaque extension du catalogue (hors japonaises et Pocket).
pub fn map_sets_to_ptcg(ours: &[SetRef], theirs: &[PtcgSet]) -> HashMap<String, String> {
    let by_id: HashMap<&str, &PtcgSet> = theirs.iter().map(|s| (s.id.as_str(), s)).collect();
    let mut by_name: HashMap<String, Vec<&PtcgSet>> = HashMap::new();
    for s in theirs {
        by_name.entry(compact(&s.name)).or_default().push(s);
    }
    let mut out = HashMap::new();
    for set in ours {
        let Some(raw) = set.id.strip_prefix("pkmn-") else { continue };
        if raw.starts_with("jp-") || is_digital_only_set(&set.id) {
            continue;
        }
        let manual = PTCG_MANUAL_SETS.iter().find(|(o, _)| *o == set.id).map(|(_, t)| *t);
        if let Some(id) = manual.filter(|t| by_id.contains_key(t)) {
            out.insert(set.id.clone(), id.to_string());
            continue;
        }
        let name = compact(&set.name_en);
        let close = |n: u32, m: u32| n.abs_diff(m) <= 3.max(m / 10);
        let guessed = ptcg_id_guesses(raw).into_iter().find_map(|g| {
            let p = by_id.get(g.as_str())?;
            let plausible = compact(&p.name) == name
                || close(p.total, set.card_count)
                || p.printed_total.abs_diff(set.printed_total) <= 1
                || p.id == raw.to_lowercase();
            plausible.then(|| p.id.clone())
        });
        let named = || match by_name.get(&name).map(Vec::as_slice) {
            Some([only]) => Some(only.id.clone()),
            _ => None,
        };
        if let Some(id) = guessed.or_else(named) {
            out.insert(set.id.clone(), id);
        }
    }
    out
}

/// Numéro d'une carte comme pokemontcg.io l'écrit : « 004/102 » → « 4 », « TG01 » reste « TG01 ».
pub fn ptcg_number(number: &str) -> String {
    let head = number.split('/').next().unwrap_or(number).trim();
    if !head.is_empty() && head.chars().all(|c| c.is_ascii_digit()) {
        let trimmed = head.trim_start_matches('0');
        if trimmed.is_empty() {
            "0".into()
        } else {
            trimmed.into()
        }
    } else {
        head.to_string()
    }
}

// ---------------------------------------------------------------------------------------------
// tcgcsv.com (prix TCGplayer)
// ---------------------------------------------------------------------------------------------

#[derive(Debug, Clone, Deserialize)]
pub struct TcgcsvList<T> {
    pub results: Vec<T>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgcsvGroup {
    pub group_id: u64,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgcsvPrice {
    pub product_id: i64,
    #[serde(default)]
    pub market_price: Option<f64>,
    #[serde(default)]
    pub low_price: Option<f64>,
    #[serde(default)]
    pub mid_price: Option<f64>,
}

impl TcgcsvPrice {
    /// Prix de marché TCGplayer, sinon prix médian, en centimes de dollar.
    pub fn market_cents(&self) -> Option<i64> {
        [self.market_price, self.mid_price]
            .into_iter()
            .flatten()
            .find(|v| v.is_finite() && *v > 0.0)
            .map(|v| (v * 100.0).round() as i64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn cm(id: i64, name: &str, category: &str) -> CmProduct {
        CmProduct {
            id_product: id,
            name: name.into(),
            category_name: category.into(),
            id_expansion: 0,
        }
    }

    fn sealed(id: &str, name: &str, category: &str) -> SealedRef {
        SealedRef {
            id: id.into(),
            name_en: name.into(),
            category: category.into(),
        }
    }

    #[test]
    fn sealed_products_match_only_clear_cardmarket_equivalents() {
        let products = vec![
            cm(1, "Team Rocket Booster Box", "Pokémon Display"),
            cm(2, "Team Rocket Booster", "Pokémon Booster"),
            cm(3, "Mega Evolution Booster Box", "Pokémon Display"),
            cm(4, "Galar Power Mini Tins: Dragapult Tin", "Pokémon Tins"),
            cm(5, "Galar Power Mini Tins: Dragapult & Toxtricity Tin", "Pokémon Tins"),
            cm(6, "Team Up: Torrential Cannon Theme Deck", "Pokémon Theme Decks"),
            cm(7, "Battle Styles Elite Trainer Box (Single Strike)", "Pokémon Elite Trainer Boxes"),
            cm(8, "Battle Styles Elite Trainer Box (Rapid Strike)", "Pokémon Elite Trainer Boxes"),
            cm(9, "Dusk Mane Necrozma Box", "Pokémon Box Set"),
            cm(10, "Astral Radiance Build & Battle Box", "Pokémon Box Set"),
            cm(11, "Phantom Forces Booster Box", "Pokémon Display"),
            cm(12, "Base Set Booster Box", "Pokémon Display"),
        ];
        let ours = vec![
            sealed("a", "Team Rocket Booster Box [Unlimited Edition]", "booster_box"),
            sealed("b", "Team Rocket Booster Box [1st Edition]", "booster_box"),
            sealed("c", "Team Rocket Booster Pack [Unlimited Edition]", "blister"),
            // « Half » absent du nom Cardmarket : pas la même boîte.
            sealed("d", "Mega Evolution Half Booster Box", "booster_box"),
            sealed("e", "Galar Power Mini Tin [Dragapult]", "tin"),
            sealed("f", "Team Up Theme Deck - \"Torrential Cannon\" [Blastoise]", "collection_box"),
            // Deux ETB Cardmarket possibles : ambigu, non apparié.
            sealed("g", "Battle Styles Elite Trainer Box", "elite_trainer_box"),
            sealed("h", "SM - Forbidden Light — Dusk Mane Necrozma Box", "collection_box"),
            // Un display de 10 boîtes n'est pas une boîte.
            sealed("i", "Astral Radiance Build & Battle Box Display", "collection_box"),
            sealed("j", "XY Phantom Forces Booster Box", "booster_box"),
            // « SM Base Set » n'est pas le Set de Base de 1999.
            sealed("k", "SM Base Set Booster Box", "booster_box"),
        ];
        let m = match_sealed_to_cardmarket(&ours, &products);
        assert_eq!(m.get("a"), Some(&1));
        assert_eq!(m.get("b"), None);
        assert_eq!(m.get("c"), Some(&2));
        assert_eq!(m.get("d"), None);
        assert_eq!(m.get("e"), Some(&4));
        assert_eq!(m.get("f"), Some(&6));
        assert_eq!(m.get("g"), None);
        assert_eq!(m.get("h"), Some(&9));
        assert_eq!(m.get("i"), None);
        assert_eq!(m.get("j"), Some(&11));
        assert_eq!(m.get("k"), None);
    }

    #[test]
    fn catalog_sets_map_to_pokemontcg_ids() {
        let theirs = vec![
            PtcgSet { id: "base1".into(), name: "Base".into(), total: 102, printed_total: 102 },
            PtcgSet { id: "fut20".into(), name: "Pokémon Futsal Collection".into(), total: 5, printed_total: 5 },
            PtcgSet { id: "sv3pt5".into(), name: "151".into(), total: 207, printed_total: 165 },
            PtcgSet { id: "sm35".into(), name: "Shining Legends".into(), total: 81, printed_total: 73 },
            PtcgSet { id: "base6".into(), name: "Legendary Collection".into(), total: 110, printed_total: 110 },
            PtcgSet { id: "sv1".into(), name: "Scarlet & Violet".into(), total: 258, printed_total: 198 },
        ];
        let set = |id: &str, name: &str, printed: u32, count: u32| SetRef {
            id: id.into(),
            name_en: name.into(),
            printed_total: printed,
            card_count: count,
        };
        let ours = vec![
            set("pkmn-base1", "Base Set", 102, 102),
            set("pkmn-sv03.5", "151", 165, 207),
            set("pkmn-sm3.5", "Shining Legends", 73, 81),
            set("pkmn-lc", "Legendary Collection", 110, 110),
            set("pkmn-sv01", "Scarlet & Violet", 198, 258),
            set("pkmn-A1", "Genetic Apex", 286, 286),
            set("pkmn-jp-SV4a", "Shiny Treasure ex", 190, 360),
            set("pkmn-fut2020", "Pokémon Futsal 2020", 5, 5),
            set("pkmn-30th-c", "30th Classic Collection", 30, 30),
        ];
        let m = map_sets_to_ptcg(&ours, &theirs);
        assert_eq!(m.get("pkmn-base1").map(String::as_str), Some("base1"));
        assert_eq!(m.get("pkmn-sv03.5").map(String::as_str), Some("sv3pt5"));
        assert_eq!(m.get("pkmn-sm3.5").map(String::as_str), Some("sm35"));
        assert_eq!(m.get("pkmn-lc").map(String::as_str), Some("base6"));
        assert_eq!(m.get("pkmn-sv01").map(String::as_str), Some("sv1"));
        assert_eq!(m.get("pkmn-A1"), None);
        assert_eq!(m.get("pkmn-fut2020").map(String::as_str), Some("fut20"));
        // Lien manuel vers une extension que pokemontcg.io n'a pas (encore) : ignoré.
        assert_eq!(m.get("pkmn-30th-c"), None);
        assert!(is_digital_only_set("pkmn-A2b") && is_digital_only_set("pkmn-B1a") && is_digital_only_set("pkmn-P-A"));
        assert!(!is_digital_only_set("pkmn-base1") && !is_digital_only_set("pkmn-bw1") && !is_digital_only_set("pkmn-ba20"));
        assert_eq!(m.get("pkmn-jp-SV4a"), None);
        assert_eq!(ptcg_number("004/102"), "4");
        assert_eq!(ptcg_number("TG01/TG30"), "TG01");
        assert_eq!(ptcg_number("SWSH001"), "SWSH001");
    }
}
