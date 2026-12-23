mod card_images;
mod foreign_names;
mod price_confidence;

pub use card_images::{card_image_in, PRINTED_LANGUAGES};
pub use foreign_names::{all_foreign_names, foreign_names, FOREIGN_LANGUAGES};
pub use price_confidence::{KnownPrices, PriceConfidence};

use chrono::{DateTime, NaiveDate, Utc};
use serde::{Deserialize, Serialize};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum DomainError {
    #[error("invalid value for {field}: {reason}")]
    Validation { field: &'static str, reason: String },
    #[error("unsupported currency conversion from {from:?} to {to:?}")]
    CurrencyConversion { from: Currency, to: Currency },
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum TcgGame {
    Pokemon,
    OnePiece,
    Lorcana,
    YuGiOh,
    Magic,
    Riftbound,
    FleshAndBlood,
}

impl TcgGame {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Pokemon => "pokemon",
            Self::OnePiece => "one_piece",
            Self::Lorcana => "lorcana",
            Self::YuGiOh => "yugioh",
            Self::Magic => "magic",
            Self::Riftbound => "riftbound",
            Self::FleshAndBlood => "flesh_and_blood",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "pokemon" | "pkmn" => Some(Self::Pokemon),
            "one_piece" | "onepiece" | "op" => Some(Self::OnePiece),
            "lorcana" => Some(Self::Lorcana),
            "yugioh" | "yu_gi_oh" => Some(Self::YuGiOh),
            "magic" | "mtg" => Some(Self::Magic),
            "riftbound" => Some(Self::Riftbound),
            "flesh_and_blood" | "fab" => Some(Self::FleshAndBlood),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum CardLanguage {
    Fr,
    En,
    Jp,
    De,
    Es,
    It,
    /// Portugais du Brésil.
    Pt,
    Kr,
    /// Chinois simplifié (Chine continentale).
    Zh,
    /// Chinois traditionnel (Taïwan, Hong Kong).
    Tw,
}

impl CardLanguage {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Fr => "FR",
            Self::En => "EN",
            Self::Jp => "JP",
            Self::De => "DE",
            Self::Es => "ES",
            Self::It => "IT",
            Self::Pt => "PT",
            Self::Kr => "KR",
            Self::Zh => "ZH",
            Self::Tw => "TW",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_uppercase().as_str() {
            "FR" => Some(Self::Fr),
            "EN" => Some(Self::En),
            "JP" | "JA" => Some(Self::Jp),
            "DE" => Some(Self::De),
            "ES" => Some(Self::Es),
            "IT" => Some(Self::It),
            "PT" => Some(Self::Pt),
            "KR" | "KO" => Some(Self::Kr),
            "ZH" | "CN" => Some(Self::Zh),
            "TW" => Some(Self::Tw),
            _ => None,
        }
    }
}

/// Langues qui ont leurs propres fiches, et le début de leurs identifiants.
const OWN_RECORDS: [(&str, CardLanguage); 4] = [
    ("pkmn-jp-", CardLanguage::Jp),
    ("pkmn-kr-", CardLanguage::Kr),
    ("pkmn-tw-", CardLanguage::Tw),
    ("pkmn-cn-", CardLanguage::Zh),
];

/// Langue d'une fiche (carte, extension ou scellé) qui n'existe que dans une langue, d'après son identifiant.
/// `None` : une seule fiche pour toutes les langues occidentales, la langue est celle de l'exemplaire.
pub fn single_language(id: &str) -> Option<CardLanguage> {
    OWN_RECORDS.iter().find(|(prefix, _)| id.starts_with(prefix)).map(|(_, language)| *language)
}

/// Début des identifiants d'une langue qui a ses propres fiches.
pub fn language_prefix(language: CardLanguage) -> Option<&'static str> {
    OWN_RECORDS.iter().find(|(_, l)| *l == language).map(|(prefix, _)| *prefix)
}

/// Version d'une carte. L'ordre est celui de l'affichage.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize)]
#[serde(rename_all = "snake_case")]
pub enum CardFinish {
    Normal,
    Holo,
    ReverseHolo,
    /// Reverses à motif : Évolutions Prismatiques, Foudre Noire, Flamme Blanche…
    PokeBall,
    MasterBall,
    EnergySymbol,
    FriendBall,
    LoveBall,
    QuickBall,
    DuskBall,
    TeamRocket,
    FirstEdition,
    FullArt,
    AltArt,
    SecretRare,
    StampedPromo,
}

/// Une finition inconnue (ajoutée par une version plus récente de l'app sur un autre appareil) ne doit
/// pas bloquer toute la synchronisation.
impl<'de> Deserialize<'de> for CardFinish {
    fn deserialize<D: serde::Deserializer<'de>>(deserializer: D) -> Result<Self, D::Error> {
        let code = String::deserialize(deserializer)?;
        Ok(Self::from_str_code(&code).unwrap_or(Self::Normal))
    }
}

impl CardFinish {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Normal => "normal",
            Self::ReverseHolo => "reverse_holo",
            Self::Holo => "holo",
            Self::FullArt => "full_art",
            Self::AltArt => "alt_art",
            Self::SecretRare => "secret_rare",
            Self::FirstEdition => "first_edition",
            Self::StampedPromo => "stamped_promo",
            Self::PokeBall => "poke_ball",
            Self::MasterBall => "master_ball",
            Self::EnergySymbol => "energy_symbol",
            Self::FriendBall => "friend_ball",
            Self::LoveBall => "love_ball",
            Self::QuickBall => "quick_ball",
            Self::DuskBall => "dusk_ball",
            Self::TeamRocket => "team_rocket",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "normal" => Some(Self::Normal),
            "reverse_holo" | "reverse" => Some(Self::ReverseHolo),
            "holo" => Some(Self::Holo),
            "full_art" | "fullart" => Some(Self::FullArt),
            "alt_art" | "altart" | "sir" | "sar" => Some(Self::AltArt),
            "secret_rare" | "secret" => Some(Self::SecretRare),
            "first_edition" | "1st_ed" => Some(Self::FirstEdition),
            "stamped_promo" | "promo" => Some(Self::StampedPromo),
            "poke_ball" | "pokeball_reverse" => Some(Self::PokeBall),
            "master_ball" | "masterball_reverse" => Some(Self::MasterBall),
            "energy_symbol" => Some(Self::EnergySymbol),
            "friend_ball" => Some(Self::FriendBall),
            "love_ball" => Some(Self::LoveBall),
            "quick_ball" => Some(Self::QuickBall),
            "dusk_ball" => Some(Self::DuskBall),
            "team_rocket" => Some(Self::TeamRocket),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum CardCondition {
    MT,
    NM,
    EX,
    GD,
    LP,
    PL,
    PO,
}

impl CardCondition {
    /// Empirical Cardmarket price multiplier relative to a Near Mint (NM) baseline.
    pub fn price_multiplier(&self) -> f64 {
        match self {
            Self::MT => 1.08,
            Self::NM => 1.00,
            Self::EX => 0.65,
            Self::GD => 0.41,
            Self::LP => 0.30,
            Self::PL => 0.22,
            Self::PO => 0.17,
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Self::MT => "MT",
            Self::NM => "NM",
            Self::EX => "EX",
            Self::GD => "GD",
            Self::LP => "LP",
            Self::PL => "PL",
            Self::PO => "PO",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_uppercase().as_str() {
            "MT" | "MINT" => Some(Self::MT),
            "NM" | "NEAR_MINT" => Some(Self::NM),
            "EX" | "EXCELLENT" => Some(Self::EX),
            "GD" | "GOOD" => Some(Self::GD),
            "LP" | "LIGHT_PLAYED" => Some(Self::LP),
            "PL" | "PLAYED" => Some(Self::PL),
            "PO" | "POOR" => Some(Self::PO),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum Currency {
    Eur,
    Usd,
    Jpy,
    Gbp,
    Chf,
    Cad,
}

impl Currency {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Eur => "EUR",
            Self::Usd => "USD",
            Self::Jpy => "JPY",
            Self::Gbp => "GBP",
            Self::Chf => "CHF",
            Self::Cad => "CAD",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_uppercase().as_str() {
            "EUR" => Some(Self::Eur),
            "USD" => Some(Self::Usd),
            "JPY" => Some(Self::Jpy),
            "GBP" => Some(Self::Gbp),
            "CHF" => Some(Self::Chf),
            "CAD" => Some(Self::Cad),
            _ => None,
        }
    }

    pub fn symbol(&self) -> &'static str {
        match self {
            Self::Eur => "€",
            Self::Usd => "$",
            Self::Jpy => "¥",
            Self::Gbp => "£",
            Self::Chf => "CHF",
            Self::Cad => "CA$",
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "UPPERCASE")]
pub enum GradingCompany {
    Psa,
    Pca,
    Bgs,
    Cgc,
    CollectAura,
    Ace,
}

impl GradingCompany {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Psa => "PSA",
            Self::Pca => "PCA",
            Self::Bgs => "BGS",
            Self::Cgc => "CGC",
            Self::CollectAura => "COLLECTAURA",
            Self::Ace => "ACE",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_uppercase().as_str() {
            "PSA" => Some(Self::Psa),
            "PCA" => Some(Self::Pca),
            "BGS" | "BECKETT" => Some(Self::Bgs),
            "CGC" => Some(Self::Cgc),
            "COLLECTAURA" => Some(Self::CollectAura),
            "ACE" => Some(Self::Ace),
            _ => None,
        }
    }

    /// Standard grading service fee in EUR cents (used by the ROI estimator).
    pub fn typical_fee_eur_cents(&self) -> i64 {
        match self {
            Self::Psa => 2800,
            Self::Pca => 1800,
            Self::Bgs => 3500,
            Self::Cgc => 2200,
            Self::CollectAura => 1600,
            Self::Ace => 2000,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct GradedInfo {
    pub company: GradingCompany,
    pub grade: f32,
    pub cert_number: Option<String>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct CardSet {
    pub id: String,
    pub game: TcgGame,
    pub code: String,
    pub name_fr: String,
    pub name_en: String,
    pub series: String,
    pub total_cards: u32,
    pub release_date: Option<NaiveDate>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Card {
    pub id: String,
    pub game: TcgGame,
    pub set_id: String,
    pub number: String,
    pub name_fr: String,
    pub name_en: String,
    pub name_jp: Option<String>,
    pub rarity: String,
    pub illustrator: Option<String>,
    pub pokedex_number: Option<u32>,
    pub default_finish: CardFinish,
    pub image_url: Option<String>,
    /// Optional 64-bit perceptual hash (dHash) for instant offline scanner matching.
    pub visual_hash: Option<u64>,
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct SealedProduct {
    pub id: String,
    pub game: TcgGame,
    pub set_id: Option<String>,
    pub name_fr: String,
    pub name_en: String,
    pub category: SealedCategory,
    pub ean_barcode: Option<String>,
    pub language: CardLanguage,
    pub msrp_eur_cents: Option<i64>,
}

impl SealedProduct {
    /// Valeur relevée à l'import du catalogue, faute de cote. Au-delà de 1 000 €, elle venait surtout
    /// d'une annonce jamais vendue : mieux vaut « sans prix ».
    pub fn catalog_value_cents(&self) -> Option<i64> {
        self.msrp_eur_cents.filter(|c| (1..=100_000).contains(c))
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum SealedCategory {
    BoosterBox,
    EliteTrainerBox,
    BoosterBundle,
    Blister,
    Tin,
    CollectionBox,
    Case,
}

impl SealedCategory {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::BoosterBox => "booster_box",
            Self::EliteTrainerBox => "elite_trainer_box",
            Self::BoosterBundle => "booster_bundle",
            Self::Blister => "blister",
            Self::Tin => "tin",
            Self::CollectionBox => "collection_box",
            Self::Case => "case",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "booster_box" | "display" => Some(Self::BoosterBox),
            "elite_trainer_box" | "etb" => Some(Self::EliteTrainerBox),
            "booster_bundle" | "bundle" => Some(Self::BoosterBundle),
            "blister" => Some(Self::Blister),
            "tin" => Some(Self::Tin),
            "collection_box" | "coffret" => Some(Self::CollectionBox),
            "case" => Some(Self::Case),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum ItemKind {
    Card,
    Sealed,
}

impl ItemKind {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Card => "card",
            Self::Sealed => "sealed",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "card" => Some(Self::Card),
            "sealed" => Some(Self::Sealed),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct CollectionEntry {
    pub id: String,
    pub binder_id: Option<String>,
    pub item_kind: ItemKind,
    /// References either `Card.id` or `SealedProduct.id`.
    pub catalog_id: String,
    pub language: CardLanguage,
    pub finish: CardFinish,
    pub condition: CardCondition,
    pub graded: Option<GradedInfo>,
    pub quantity: u32,
    /// Optional acquisition price per unit in minor units (cents).
    pub purchase_price_cents: Option<i64>,
    pub purchase_currency: Currency,
    pub acquired_at: Option<NaiveDate>,
    pub notes: Option<String>,
    pub created_at: DateTime<Utc>,
    pub updated_at: DateTime<Utc>,
}

/// Élément échangé par la synchronisation cloud : une entrée de collection, ou sa
/// « pierre tombale » (`deleted = true`) une fois supprimée ou vendue.
///
/// Pour une pierre tombale, `updated_at` est la date de suppression : la règle
/// Last-Write-Wins s'applique alors aux suppressions comme aux modifications, et une
/// carte supprimée ne revient plus à la synchronisation suivante. Le format JSON reste
/// celui de [`CollectionEntry`], avec un champ `deleted` présent seulement quand il est vrai.
#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct SyncEntry {
    #[serde(flatten)]
    pub entry: CollectionEntry,
    #[serde(default, skip_serializing_if = "is_false")]
    pub deleted: bool,
}

fn is_false(value: &bool) -> bool {
    !*value
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum BinderMode {
    Custom,
    MasterSet,
    Pokedex,
    Illustrator,
    Wishlist,
}

impl BinderMode {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Custom => "custom",
            Self::MasterSet => "master_set",
            Self::Pokedex => "pokedex",
            Self::Illustrator => "illustrator",
            Self::Wishlist => "wishlist",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "custom" => Some(Self::Custom),
            "master_set" => Some(Self::MasterSet),
            "pokedex" => Some(Self::Pokedex),
            "illustrator" => Some(Self::Illustrator),
            "wishlist" => Some(Self::Wishlist),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Binder {
    pub id: String,
    pub name: String,
    pub game: TcgGame,
    pub language: CardLanguage,
    pub mode: BinderMode,
    pub target_set_id: Option<String>,
    pub target_illustrator: Option<String>,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum PriceSource {
    CardmarketFloorNm,
    CardmarketTrend,
    /// Moyenne des ventes Cardmarket sur 30 ou 7 jours, placée à J-30 / J-7 pour amorcer la
    /// courbe d'une carte tant qu'aucun relevé quotidien n'existe à ces dates.
    CardmarketAverage,
    /// Cote recalculée : la tendance Cardmarket du jour contredit nettement les moyennes des ventes
    /// et le prix TCGplayer, on affiche leur médiane à la place.
    CardmarketEstimate,
    EbaySoldAvg,
    TcgPlayerMarket,
    MercariJp,
}

impl PriceSource {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::CardmarketFloorNm => "cardmarket_floor_nm",
            Self::CardmarketTrend => "cardmarket_trend",
            Self::CardmarketAverage => "cardmarket_avg",
            Self::CardmarketEstimate => "cardmarket_estimate",
            Self::EbaySoldAvg => "ebay_sold_avg",
            Self::TcgPlayerMarket => "tcgplayer_market",
            Self::MercariJp => "mercari_jp",
        }
    }

    /// Cote de référence d'une carte : la tendance Cardmarket, ou l'estimation qui la remplace.
    pub fn is_cardmarket_reference(&self) -> bool {
        matches!(self, Self::CardmarketTrend | Self::CardmarketEstimate)
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "cardmarket_floor_nm" => Some(Self::CardmarketFloorNm),
            "cardmarket_trend" => Some(Self::CardmarketTrend),
            "cardmarket_avg" => Some(Self::CardmarketAverage),
            "cardmarket_estimate" => Some(Self::CardmarketEstimate),
            "ebay_sold_avg" => Some(Self::EbaySoldAvg),
            "tcgplayer_market" => Some(Self::TcgPlayerMarket),
            "mercari_jp" => Some(Self::MercariJp),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PriceQuote {
    pub item_kind: ItemKind,
    pub catalog_id: String,
    pub language: CardLanguage,
    pub finish: CardFinish,
    pub graded_key: Option<String>,
    pub source: PriceSource,
    /// Price in minor currency units (e.g., 12500 = 125.00 EUR, or 15000 = 15000 JPY).
    pub price_cents: i64,
    pub currency: Currency,
    /// Sales volume over the last 30 days (drives PriceDex's Liquidity Index).
    pub sales_30d: u32,
    pub recorded_at: DateTime<Utc>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum AlertDirection {
    Above,
    Below,
}

impl AlertDirection {
    pub fn as_str(&self) -> &'static str {
        match self {
            Self::Above => "above",
            Self::Below => "below",
        }
    }

    pub fn from_str_code(code: &str) -> Option<Self> {
        match code.to_ascii_lowercase().as_str() {
            "above" => Some(Self::Above),
            "below" => Some(Self::Below),
            _ => None,
        }
    }
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct PriceAlert {
    pub id: String,
    pub item_kind: ItemKind,
    pub catalog_id: String,
    pub language: CardLanguage,
    pub direction: AlertDirection,
    pub threshold_cents: i64,
    pub currency: Currency,
    pub active: bool,
    pub created_at: DateTime<Utc>,
}

#[derive(Debug, Clone, PartialEq, Serialize, Deserialize)]
pub struct BinderProgress {
    pub binder_id: String,
    pub owned_unique: u32,
    pub total_target: u32,
    pub completion_percent: f32,
}

/// Formats a `GradedInfo` into a stable lookup key like `"PSA:10.0"`.
/// Rang de rareté d'une carte (plus haut = plus rare), pour classer une extension « les plus
/// rares d'abord ». Les libellés du catalogue mêlent français et anglais ; une carte au libellé
/// inconnu dont le numéro dépasse le total imprimé de l'extension est une secrète.
pub fn rarity_tier(rarity: &str, number: &str, printed_total: u32) -> u8 {
    let r = rarity.to_lowercase();
    let has = |needles: &[&str]| needles.iter().any(|n| r.contains(n));
    let tier = if has(&["hyper", "secret", "secrète", "gold", "mega ultra", "méga ultra", "crown", "couronne",
        "rainbow", "arc-en-ciel", "black white"]) {
        10
    } else if has(&["illustration spéciale", "special illustration", "special art", "magnifique"]) {
        9
    } else if has(&[
        "ultra", "full art", "ace spec", "rare ace", "ace rare", "amazing", "radiant", "radieux",
        "prism", "shining", "kagayaku", "lv.x", "legend", "break", "vmax", "vstar", "high-tech",
    ]) {
        8
    } else if has(&["illustration rare", "art rare", "shiny", "chromatique", "super rare", "triple",
        "character", "trainer rare", "mega attack", "futuristic", "pikachu rare", "rgb"]) {
        7
    } else if has(&["double rare", "holo rare v", "rare holo v"]) {
        6
    } else if has(&["holo"]) {
        5
    } else if has(&["peu commune", "uncommon"]) {
        2
    } else if has(&["commune", "common"]) {
        1
    } else if has(&["rare", "promo"]) {
        4
    } else {
        0
    };
    if tier < 9 && printed_total > 0 {
        let head = number.split('/').next().unwrap_or(number);
        if let Ok(n) = head.trim().parse::<u32>() {
            if n > printed_total {
                return tier.max(9);
            }
        }
    }
    tier
}

/// Rareté dans la langue de l'app. Le catalogue mêle les libellés français de TCGdex et anglais de
/// TCGplayer ; un libellé sans traduction établie (raretés japonaises…) est rendu tel quel, une rareté inconnue
/// est vide.
pub fn rarity_label(rarity: &str, english: bool) -> String {
    const LABELS: &[(&[&str], &str, &str)] = &[
        (&["commune", "common"], "Commune", "Common"),
        (&["peu commune", "uncommon"], "Peu commune", "Uncommon"),
        (&["holo rare", "rare holo"], "Rare holo", "Holo Rare"),
        (&["double rare"], "Double rare", "Double Rare"),
        (&["ultra rare"], "Ultra rare", "Ultra Rare"),
        (&["secret rare"], "Rare secrète", "Secret Rare"),
        (&["magnifique rare"], "Magnifique rare", "Secret Rare"),
        (&["rainbow rare"], "Rare arc-en-ciel", "Rainbow Rare"),
        (&["hyper rare"], "Hyper rare", "Hyper Rare"),
        (&["mega hyper rare"], "Méga hyper rare", "Mega Hyper Rare"),
        (&["illustration rare"], "Illustration rare", "Illustration Rare"),
        (&["illustration spéciale rare", "special illustration rare"], "Illustration spéciale rare", "Special Illustration Rare"),
        (&["shiny rare"], "Chromatique rare", "Shiny Rare"),
        (&["shiny holo rare"], "Chromatique rare holo", "Shiny Holo Rare"),
        (&["chromatique ultra rare", "shiny ultra rare"], "Chromatique ultra rare", "Shiny Ultra Rare"),
        (&["high-tech rare", "ace spec rare"], "HIGH-TECH rare", "ACE SPEC Rare"),
        (&["radieux rare", "radiant rare"], "Radieux rare", "Radiant Rare"),
        (&["classic collection"], "Collection Classique", "Classic Collection"),
    ];
    let wanted = rarity.trim().to_lowercase();
    // Pas une rareté : le catalogue ne la connaît pas.
    if matches!(wanted.as_str(), "inconnue" | "japonaise" | "none" | "unconfirmed") {
        return String::new();
    }
    LABELS
        .iter()
        .find(|(names, _, _)| names.contains(&wanted.as_str()))
        .map_or_else(|| rarity.to_string(), |(_, fr, en)| (if english { en } else { fr }).to_string())
}

/// Langues de cotation essayées pour valoriser un exemplaire, dans l'ordre.
///
/// La cote Cardmarket (rangée sous la langue FR, commune à toutes les langues d'une même
/// carte) passe en premier : c'est le prix affiché sur la fiche et sur Cardmarket. La cote
/// propre à la langue de l'exemplaire vient ensuite, puis l'anglais (TCGplayer, en dollars),
/// qui n'est qu'un dernier recours : il s'écarte souvent de plus de 30 % du prix européen.
pub fn valuation_languages(own: CardLanguage) -> Vec<CardLanguage> {
    let mut langs = vec![CardLanguage::Fr];
    for lang in [own, CardLanguage::En] {
        if !langs.contains(&lang) {
            langs.push(lang);
        }
    }
    langs
}

pub fn format_graded_key(info: &GradedInfo) -> String {
    format!("{}:{:.1}", info.company.as_str(), info.grade)
}

/// Coefficient appliqué à la cote brute (NM) d'une carte quand le flux ne donne pas de cote
/// pour cette note : c'est l'estimation affichée sur la fiche de la carte.
pub fn graded_value_multiplier(company: GradingCompany, grade: f32) -> f64 {
    // (note 10, note 9.5, note 9) par société ; en dessous de 9, la note pèse peu sur le prix.
    let (ten, nine_half, nine) = match company {
        GradingCompany::Psa => (3.40, 2.20, 1.75),
        GradingCompany::Bgs => (3.20, 2.40, 1.50),
        GradingCompany::Cgc => (2.75, 1.90, 1.40),
        GradingCompany::Pca => (2.40, 1.95, 1.50),
        GradingCompany::CollectAura | GradingCompany::Ace => (2.20, 1.70, 1.35),
    };
    if grade >= 10.0 {
        ten
    } else if grade >= 9.5 {
        nine_half
    } else if grade >= 9.0 {
        nine
    } else if grade >= 8.0 {
        1.20
    } else {
        1.0
    }
}

#[cfg(test)]
mod rarity_tests {
    use super::*;

    #[test]
    fn rarity_tiers_rank_the_rarest_first() {
        assert!(rarity_tier("Hyper Rare", "230/193", 193) > rarity_tier("Illustration spéciale rare", "203/193", 193));
        assert!(rarity_tier("Illustration spéciale rare", "203/193", 193) > rarity_tier("Ultra Rare", "180/193", 193));
        assert!(rarity_tier("Ultra Rare", "180/193", 193) > rarity_tier("Illustration rare", "150/193", 193));
        assert!(rarity_tier("Double rare", "50/193", 193) > rarity_tier("Holo Rare", "4/102", 102));
        assert!(rarity_tier("Rare", "10/102", 102) > rarity_tier("Peu Commune", "40/102", 102));
        assert!(rarity_tier("Uncommon", "40/102", 102) > rarity_tier("Common", "60/102", 102));
        // Libellé inconnu au-delà du total imprimé : une secrète.
        assert_eq!(rarity_tier("Inconnue", "105/102", 102), 9);
        assert_eq!(rarity_tier("Inconnue", "5/102", 102), 0);
        assert_eq!(rarity_tier("Rainbow Rare", "50/193", 193), rarity_tier("Hyper Rare", "50/193", 193));
    }

    #[test]
    fn rarity_is_shown_in_the_app_language() {
        assert_eq!(rarity_label("Uncommon", false), "Peu commune");
        assert_eq!(rarity_label("Peu Commune", true), "Uncommon");
        assert_eq!(rarity_label("Illustration spéciale rare", true), "Special Illustration Rare");
        assert_eq!(rarity_label("Special Art Rare", false), "Special Art Rare", "rareté japonaise");
        assert_eq!(rarity_label("Inconnue", false), "");
        // Traduire ne change pas le rang.
        for raw in ["Common", "Secret Rare", "Rainbow Rare", "Shiny Holo Rare", "ACE SPEC Rare", "Holo Rare"] {
            let (fr, en) = (rarity_label(raw, false), rarity_label(raw, true));
            assert_eq!(rarity_tier(&fr, "1/9", 9), rarity_tier(&en, "1/9", 9), "{raw}");
        }
    }
}
