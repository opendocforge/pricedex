//! Sources publiques du flux de prix, au-delà de TCGdex :
//!
//! - les fichiers publics de Cardmarket (guide des prix et liste des produits scellés), pour
//!   coter les scellés au prix affiché sur Cardmarket ;
//! - tcgcsv.com (copie quotidienne des prix TCGplayer), pour les scellés absents de Cardmarket.

use std::collections::{HashMap, HashSet};

use serde::Deserialize;

pub const CARDMARKET_PRICE_GUIDE_URL: &str =
    "https://downloads.s3.cardmarket.com/productCatalog/priceGuide/price_guide_6.json";
pub const CARDMARKET_SINGLES_URL: &str =
    "https://downloads.s3.cardmarket.com/productCatalog/productList/products_singles_6.json";
pub const CARDMARKET_NONSINGLES_URL: &str =
    "https://downloads.s3.cardmarket.com/productCatalog/productList/products_nonsingles_6.json";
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
    // Colonnes « -holo » : la version reverse d'une carte qui existe aussi en normale.
    #[serde(rename = "low-holo", default)]
    pub low_holo: Option<f64>,
    #[serde(rename = "trend-holo", default)]
    pub trend_holo: Option<f64>,
    #[serde(rename = "avg1-holo", default)]
    pub avg1_holo: Option<f64>,
    #[serde(rename = "avg7-holo", default)]
    pub avg7_holo: Option<f64>,
    #[serde(rename = "avg30-holo", default)]
    pub avg30_holo: Option<f64>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct CmProductList {
    pub products: Vec<CmProduct>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CmProduct {
    pub id_product: i64,
    pub name: String,
    #[serde(default)]
    pub category_name: String,
    #[serde(default)]
    pub id_expansion: i64,
    /// Création de la fiche : « 2026-12-18 17:39:55 ».
    #[serde(default)]
    pub date_added: Option<String>,
}

/// Prix en euros du guide, en centimes. Zéro veut dire « aucun ».
pub fn cents(v: Option<f64>) -> Option<i64> {
    v.filter(|x| x.is_finite() && *x > 0.0).map(|x| (x * 100.0).round() as i64)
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

pub(crate) fn has_word(name: &str, word: &str) -> bool {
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
pub(crate) fn fold_char(c: char) -> char {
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

/// Vrai quand un mot de Cardmarket absent de notre nom annonce un autre produit : une édition
/// anniversaire (« 30th Celebration » n'est pas « Celebrations »), une enseigne (« Costco »), ou un
/// carton d'une autre contenance (24 boosters sous blister chez Cardmarket, 144 chez TCGplayer).
fn names_another_product(ours: &HashSet<String>, theirs: &HashSet<String>) -> bool {
    let sleeved_case = ours.contains("sleeved") && ours.contains("case");
    theirs.difference(ours).any(|w| {
        let digits = w.chars().take_while(char::is_ascii_digit).count();
        w == "costco" || (digits > 0 && (&w[digits..] == "th" || (sleeved_case && digits == w.len())))
    })
}

/// Scellés dont le seul homonyme Cardmarket est un autre produit : le coffret Dracaufeu-EX de
/// Cardmarket est celui d'Étincelles (2014), pas celui d'Évolutions (2016).
const NOT_ON_CARDMARKET: [&str; 1] = ["XY - Evolutions — Charizard EX Box"];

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
        if lower.contains("1st edition") || lower.contains("shadowless") || NOT_ON_CARDMARKET.contains(&s.name_en.as_str()) {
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
                    if !compatible(family, *fam)
                        || !required.iter().all(|r| toks.contains(*r))
                        || names_another_product(&all, toks)
                    {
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
// Cartes : fiches Cardmarket homonymes
// ---------------------------------------------------------------------------------------------

/// Une carte cotée et la fiche Cardmarket que TCGdex lui attribue.
#[derive(Debug, Clone)]
pub struct CardRef {
    pub id: String,
    pub set_id: String,
    /// Numéro imprimé (`076/236`, `TG01/TG30`, `SL4/95`).
    pub number: String,
    pub cm_product_id: i64,
}

/// Rattachements vérifiés à la main, prioritaires sur les règles (carte → fiche Cardmarket).
const CM_MANUAL_PRODUCTS: &[(&str, i64)] = &[];

/// Cartes d'ancrage voisines qui doivent être dans l'ordre pour se fier aux identifiants.
const MIN_ANCHORS: usize = 8;
const MIN_ORDERED: f64 = 0.95;

/// Numéro d'une carte séparé en préfixe et valeur : « 076/236 » → ("", 76), « SL4/95 » → ("SL", 4).
fn split_number(number: &str) -> Option<(String, u32)> {
    let head = number.split('/').next()?.trim();
    let letters: String = head.chars().take_while(|c| c.is_ascii_alphabetic()).collect();
    head[letters.len()..].parse().ok().map(|n| (letters, n))
}

/// Nom du Pokémon ou de la carte seul : « Voltorb Lv.33 [Fast Ball] » → « voltorb ».
fn base_name(product: &str) -> String {
    let name = product.split('[').next().unwrap_or(product);
    let name = name.split(" Lv.").next().unwrap_or(name);
    name.trim().to_lowercase()
}

/// Corrige les cartes rattachées à la mauvaise fiche Cardmarket ; rend seulement les changements.
///
/// Plusieurs fiches d'une extension portent parfois le même nom (carte normale et holo numérotée à
/// part, version tamponnée, deux cartes du même Pokémon). TCGdex prend alors parfois la mauvaise,
/// ou la même pour deux cartes. Or Cardmarket numérote les fiches d'une extension dans l'ordre des
/// cartes : la bonne fiche est celle dont l'identifiant tombe entre ceux des cartes voisines dont
/// le rattachement ne fait pas de doute. Sans réponse unique, rien ne change.
///
/// Quand la fiche proposée n'est encore attribuée à aucune carte, l'ordre ne suffit pas (Cardmarket
/// crée aussi des fiches à part pour les versions tamponnées) : `confirm(carte, fiche)` tranche, en
/// comparant les prix.
pub fn resolve_card_products(
    cards: &[CardRef],
    products: &[CmProduct],
    confirm: impl Fn(&CardRef, i64) -> bool,
) -> HashMap<String, i64> {
    let by_id: HashMap<i64, &CmProduct> = products.iter().map(|p| (p.id_product, p)).collect();
    let mut exact_names: HashMap<(i64, &str), usize> = HashMap::new();
    let mut homonyms: HashMap<(i64, String), Vec<i64>> = HashMap::new();
    for p in products {
        *exact_names.entry((p.id_expansion, p.name.as_str())).or_default() += 1;
        homonyms
            .entry((p.id_expansion, base_name(&p.name)))
            .or_default()
            .push(p.id_product);
    }
    let mut uses: HashMap<i64, usize> = HashMap::new();
    for c in cards {
        *uses.entry(c.cm_product_id).or_default() += 1;
    }
    let sure = |c: &CardRef| {
        by_id.get(&c.cm_product_id).is_some_and(|p| {
            uses[&c.cm_product_id] == 1 && exact_names[&(p.id_expansion, p.name.as_str())] == 1
        })
    };

    // Cartes regroupées par extension (catalogue et Cardmarket) et préfixe de numéro.
    type Group<'a> = Vec<(u32, &'a CardRef)>;
    let mut groups: HashMap<(&str, i64, String), Group> = HashMap::new();
    for c in cards {
        let (Some(p), Some((prefix, n))) = (by_id.get(&c.cm_product_id), split_number(&c.number))
        else {
            continue;
        };
        groups
            .entry((c.set_id.as_str(), p.id_expansion, prefix))
            .or_default()
            .push((n, c));
    }

    let mut fixed: HashMap<String, i64> = HashMap::new();
    let mut undecided: Vec<&CardRef> = Vec::new();
    for ((_, expansion, _), mut group) in groups {
        group.sort_by_key(|(n, c)| (*n, c.id.clone()));
        let anchors: Vec<(u32, i64)> = group
            .iter()
            .filter(|(_, c)| sure(c))
            .map(|(n, c)| (*n, c.cm_product_id))
            .collect();
        let ordered = anchors.windows(2).filter(|w| w[0].1 < w[1].1).count();
        let reliable = anchors.len() > MIN_ANCHORS
            && ordered as f64 >= MIN_ORDERED * (anchors.len() - 1) as f64;
        // Cartes douteuses du même nom entre deux mêmes ancres, dans l'ordre des numéros.
        let mut slots: HashMap<(i64, i64, String), Vec<&CardRef>> = HashMap::new();
        for (n, c) in group.iter().filter(|(_, c)| !sure(c)) {
            let at = anchors.partition_point(|(a, _)| a < n);
            let bounds = (at > 0 && at < anchors.len()).then(|| (anchors[at - 1].1, anchors[at].1));
            match bounds.filter(|(lo, hi)| reliable && lo < hi) {
                Some((lo, hi)) => {
                    let name = base_name(&by_id[&c.cm_product_id].name);
                    slots.entry((lo, hi, name)).or_default().push(c);
                }
                None => undecided.push(c),
            }
        }
        for ((lo, hi, name), slot) in slots {
            let mut inside: Vec<i64> = homonyms
                .get(&(expansion, name))
                .into_iter()
                .flatten()
                .copied()
                .filter(|id| lo < *id && *id < hi)
                .collect();
            inside.sort_unstable();
            if inside.len() == slot.len() {
                for (c, id) in slot.iter().zip(inside) {
                    fixed.insert(c.id.clone(), id);
                }
            } else {
                undecided.extend(slot);
            }
        }
    }
    // Une carte sans réponse dont la fiche vient d'être donnée à une autre : elle prend la seule
    // fiche homonyme encore libre, s'il n'en reste qu'une.
    let mut taken: HashSet<i64> = cards
        .iter()
        .filter(|c| sure(c))
        .map(|c| c.cm_product_id)
        .chain(fixed.values().copied())
        .collect();
    undecided.sort_by(|a, b| a.id.cmp(&b.id));
    for c in undecided {
        if !taken.contains(&c.cm_product_id) {
            continue;
        }
        let p = by_id[&c.cm_product_id];
        let free: Vec<i64> = homonyms[&(p.id_expansion, base_name(&p.name))]
            .iter()
            .copied()
            .filter(|id| !taken.contains(id) && by_id[id].name == p.name)
            .collect();
        if let [only] = free[..] {
            taken.insert(only);
            fixed.insert(c.id.clone(), only);
        }
    }
    let current: HashMap<&str, &CardRef> = cards.iter().map(|c| (c.id.as_str(), c)).collect();
    fixed.retain(|id, product| {
        let card = current[id.as_str()];
        // Fiche partagée ou échangée avec une autre carte : l'ordre des numéros suffit.
        let settled = uses[&card.cm_product_id] > 1 || uses.contains_key(product);
        card.cm_product_id != *product && (settled || confirm(card, *product))
    });
    for (id, product) in CM_MANUAL_PRODUCTS {
        if current.get(id).is_some_and(|c| c.cm_product_id != *product) {
            fixed.insert(id.to_string(), *product);
        }
    }
    // Un changement refusé peut laisser une fiche à sa carte d'origine : personne d'autre ne la prend.
    loop {
        let kept: HashSet<i64> = cards
            .iter()
            .filter(|c| !fixed.contains_key(&c.id))
            .map(|c| c.cm_product_id)
            .collect();
        let before = fixed.len();
        fixed.retain(|_, product| !kept.contains(product));
        if fixed.len() == before {
            return fixed;
        }
    }
}

/// Extension du jeu mobile Pokémon Pocket (A1, A2b, B1a, P-A…) : cartes numériques, absentes de
/// Cardmarket.
pub fn is_digital_only_set(set_id: &str) -> bool {
    let Some(raw) = set_id.strip_prefix("pkmn-") else { return false };
    let mut chars = raw.chars();
    match (chars.next(), chars.next()) {
        (Some('A' | 'B'), Some(d)) if d.is_ascii_digit() => true,
        (Some('P'), Some('-')) => true,
        _ => false,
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
    #[serde(default)]
    pub name: String,
    #[serde(default)]
    pub published_on: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgcsvPrice {
    pub product_id: i64,
    /// Version : « Normal », « Holofoil », « 1st Edition »…
    #[serde(default)]
    pub sub_type_name: String,
    #[serde(default)]
    pub market_price: Option<f64>,
    #[serde(default)]
    pub low_price: Option<f64>,
    #[serde(default)]
    pub high_price: Option<f64>,
}

impl TcgcsvPrice {
    /// Prix des ventes seulement, en centimes de dollar. Pour une carte rare, le prix médian est
    /// celui de quelques annonces jamais vendues : il ne vaut pas une cote.
    pub fn sold_cents(&self) -> Option<i64> {
        self.market_price
            .filter(|v| v.is_finite() && *v > 0.0)
            .map(|v| (v * 100.0).round() as i64)
    }

    /// Produit jamais vendu : la moins chère de plusieurs annonces, en centimes de dollar. Une annonce
    /// seule ne vaut rien (« 188 888,88 $ » pour une caisse de boosters).
    pub fn asked_cents(&self) -> Option<i64> {
        let (low, high) = (self.low_price?, self.high_price?);
        (low.is_finite() && low > 0.0 && high > low).then(|| (low * 100.0).round() as i64)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_single_offer_is_not_a_price() {
        let price = |market, low, high| TcgcsvPrice {
            product_id: 1,
            sub_type_name: "Normal".into(),
            market_price: market,
            low_price: low,
            high_price: high,
        };
        // Caisse d'Ombres Ardentes, relevée le 20/12/2026 : une seule annonce, à 188 888,88 $.
        let alone = price(None, Some(188_888.88), Some(188_888.88));
        assert_eq!((alone.sold_cents(), alone.asked_cents()), (None, None));
        let several = price(None, Some(1_599.99), Some(1_624.97));
        assert_eq!((several.sold_cents(), several.asked_cents()), (None, Some(159_999)));
        assert_eq!(price(Some(15_444.44), Some(24_226.0), Some(29_999.95)).sold_cents(), Some(1_544_444));
    }

    fn cm(id: i64, name: &str, category: &str) -> CmProduct {
        CmProduct {
            id_product: id,
            name: name.into(),
            category_name: category.into(),
            ..Default::default()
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
    fn a_neighbouring_sealed_product_is_not_a_match() {
        let products = vec![
            cm(1, "30th Celebration: Mini Tin Display", "Pokémon Tins"),
            cm(2, "Celebrations Mini Tins: 8-Tin Display Box", "Pokémon Tins"),
            cm(3, "Chaos Rising 24 Sleeved Booster Case", "Pokémon Booster"),
            cm(4, "Ascended Heroes: Costco 5-Pack Mini Tins", "Pokémon Tins"),
            cm(5, "Charizard EX Box", "Pokémon Box Set"),
        ];
        let ours = vec![
            sealed("a", "Celebrations Mini Tin Display", "tin"),
            sealed("b", "30th Celebration Mini Tin Display", "tin"),
            // 144 boosters chez TCGplayer, 24 chez Cardmarket.
            sealed("c", "Chaos Rising Sleeved Booster Case", "case"),
            sealed("d", "Ascended Heroes Mini Tins 5-Pack", "tin"),
            sealed("e", "XY - Evolutions — Charizard EX Box", "collection_box"),
            sealed("f", "XY - Flashfire — Charizard EX Box", "collection_box"),
        ];
        let m = match_sealed_to_cardmarket(&ours, &products);
        assert_eq!((m.get("a"), m.get("b")), (Some(&2), Some(&1)));
        assert_eq!((m.get("c"), m.get("d"), m.get("e")), (None, None, None));
        assert_eq!(m.get("f"), Some(&5));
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
    fn homonymous_cards_follow_the_order_of_their_neighbours() {
        let product = |id: i64, name: &str| CmProduct {
            id_product: id,
            name: name.into(),
            category_name: "Pokémon Single".into(),
            id_expansion: 7,
            date_added: None,
        };
        // Fiches 101 à 120 dans l'ordre des cartes 1 à 20 ; la carte 10 a une jumelle holo (90),
        // les cartes 15 et 16 sont deux « Voltorb » différents.
        let mut products: Vec<CmProduct> = (1..=20)
            .filter(|n| ![10, 15, 16].contains(n))
            .map(|n| product(100 + n, &format!("Card {n} [Tackle]")))
            .collect();
        products.push(product(110, "Entei [Fire Spin]"));
        products.push(product(90, "Entei [Fire Spin]"));
        products.push(product(115, "Voltorb Lv.28 [Screech]"));
        products.push(product(116, "Voltorb Lv.33 [Fast Ball]"));
        let card = |id: &str, number: &str, product: i64| CardRef {
            id: id.into(),
            set_id: "pkmn-test".into(),
            number: number.into(),
            cm_product_id: product,
        };
        let mut cards: Vec<CardRef> = (1..=20)
            .filter(|n| ![10, 15, 16].contains(n))
            .map(|n| card(&format!("c{n}"), &format!("{n:03}/20"), 100 + n))
            .collect();
        cards.push(card("c10", "010/20", 90)); // devrait être 110
        cards.push(card("H1", "H1/H5", 110)); // l'holo, qui devrait être 90
        cards.push(card("c15", "015/20", 116)); // les deux Voltorb partagent une fiche
        cards.push(card("c16", "016/20", 116));

        let fixed = resolve_card_products(&cards, &products, |_, _| false);
        assert_eq!(fixed.get("c10"), Some(&110));
        assert_eq!(fixed.get("H1"), Some(&90));
        assert_eq!(fixed.get("c15"), Some(&115));
        assert_eq!(fixed.get("c16"), None, "déjà juste : pas un changement");
        assert_eq!(fixed.len(), 3);

        // Trop peu de repères sûrs : on ne touche à rien.
        let few: Vec<CardRef> = cards.iter().filter(|c| c.id != "H1").take(5).cloned().chain([card("c10", "010/20", 90)]).collect();
        assert!(resolve_card_products(&few, &products, |_, _| true).is_empty());

        // Fiche proposée sans propriétaire (la carte H1 n'est pas au catalogue) : le prix tranche.
        let alone: Vec<CardRef> = cards.iter().filter(|c| c.id != "H1").cloned().collect();
        let refused = resolve_card_products(&alone, &products, |_, _| false);
        assert_eq!(refused.get("c10"), None);
        let accepted = resolve_card_products(&alone, &products, |c, p| c.id == "c10" && p == 110);
        assert_eq!(accepted.get("c10"), Some(&110));
    }

    #[test]
    fn mobile_game_sets_are_told_apart() {
        assert!(is_digital_only_set("pkmn-A2b") && is_digital_only_set("pkmn-B1a") && is_digital_only_set("pkmn-P-A"));
        assert!(!is_digital_only_set("pkmn-base1") && !is_digital_only_set("pkmn-bw1") && !is_digital_only_set("pkmn-ba20"));
    }
}
