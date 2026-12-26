//! Records and errors exchanged with Kotlin and Swift through UniFFI.
//!
//! Plain data only: the behaviour lives on `PriceDexEngine` in `lib.rs`.

use thiserror::Error;

#[derive(Debug, Error, uniffi::Error)]
pub enum FfiError {
    #[error("database error: {msg}")]
    Database { msg: String },
    #[error("vision error: {msg}")]
    Vision { msg: String },
    #[error("trade error: {msg}")]
    Trade { msg: String },
    #[error("invalid argument: {msg}")]
    InvalidArgument { msg: String },
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCardSet {
    pub id: String,
    pub game: String,
    pub code: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub name_en: String,
    pub series: String,
    pub total_cards: u32,
    /// Date de sortie au format AAAA-MM-JJ, si connue.
    pub release_date: Option<String>,
    /// Logo de l'extension (TCGdex, version française) ; l'appli essaie la version anglaise s'il manque.
    pub logo_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCard {
    pub id: String,
    pub game: String,
    pub set_id: String,
    pub number: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub name_en: String,
    pub name_jp: Option<String>,
    pub rarity: String,
    pub illustrator: Option<String>,
    pub pokedex_number: Option<u32>,
    pub image_url: Option<String>,
    pub market_price_eur_cents: Option<i64>,
    pub sales_30d: u32,
    /// `None` sans cote, ou pour une carte à quelques centimes.
    #[uniffi(default = None)]
    pub price_confidence: Option<FfiPriceConfidence>,
}

/// À quel point une cote colle aux ventes.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiPriceConfidence {
    /// 3 : fiable, 2 : correcte, 1 : fragile.
    pub level: u8,
    /// « Cote fiable », dans la langue de l'app.
    pub label: String,
    /// Pourquoi, et l'écart habituel avec les ventes.
    pub explanation: String,
}

/// Écart mesuré entre nos cotes et les ventes suivantes, sur les derniers jours.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiPriceAccuracy {
    /// Une fois sur deux, les ventes suivantes sont à moins de ce pourcentage de la cote.
    pub median_percent: u32,
    pub compared: u32,
    /// Premier et dernier jour mesurés (AAAA-MM-JJ).
    pub from_day: String,
    pub to_day: String,
    /// Du plus fiable au plus fragile.
    pub levels: Vec<FfiLevelAccuracy>,
}

#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiLevelAccuracy {
    pub level: u8,
    pub label: String,
    pub median_percent: u32,
    pub compared: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBinderSlot {
    pub card_id: String,
    pub number: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub rarity: String,
    pub image_url: Option<String>,
    pub owned_quantity: u32,
    pub market_price_eur_cents: Option<i64>,
    /// Rang de rareté (plus haut = plus rare), pour classer « les plus rares d'abord ».
    pub rarity_tier: u8,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSealedProduct {
    pub id: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub name_en: String,
    pub category: String,
    pub ean_barcode: Option<String>,
    pub language: String,
    pub market_price_eur_cents: Option<i64>,
    /// `true` quand aucune cote n'existe pour ce produit : `market_price_eur_cents` est alors
    /// la valeur relevée à l'import du catalogue, pas un prix de marché à jour.
    pub market_price_is_estimate: bool,
    #[uniffi(default = None)]
    pub price_confidence: Option<FfiPriceConfidence>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBinder {
    pub id: String,
    pub name: String,
    pub game: String,
    pub language: String,
    pub mode: String,
    pub owned_unique: u32,
    pub total_target: u32,
    pub completion_percent: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAddCardRequest {
    pub catalog_id: String,
    pub binder_id: Option<String>,
    pub language: String,
    pub finish: String,
    pub condition: String,
    pub graded_company: Option<String>,
    pub graded_score: Option<f32>,
    pub graded_cert: Option<String>,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub purchase_currency: String,
    pub notes: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiAddSealedRequest {
    pub catalog_id: String,
    pub language: String,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub purchase_currency: String,
    pub notes: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPortfolioEntry {
    pub entry_id: String,
    pub catalog_id: String,
    pub item_kind: String,
    pub quantity: u32,
    pub unit_market_value_cents: i64,
    pub total_market_value_cents: i64,
    pub unrealized_pnl_cents: Option<i64>,
    pub liquidity_label: String,
    pub liquidity_score: u8,
    /// Date d'ajout à la collection, en secondes Unix (tri « Ajout récent »).
    pub added_at_unix: i64,
    /// Note d'une carte gradée (« PSA 10 ») ; `None` pour une carte brute ou un scellé.
    pub graded_label: Option<String>,
    /// Reverse, 1re édition… : valeur de cette version, dont la variation n'est pas connue.
    #[uniffi(default = false)]
    pub other_version: bool,
    /// Image de la carte dans la langue de cet exemplaire ; `None` : celle de sa fiche.
    #[uniffi(default = None)]
    pub image_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPortfolioSummary {
    pub currency: String,
    pub total_items: u32,
    pub unique_entries: u32,
    pub total_market_value_cents: i64,
    pub total_cost_basis_cents: i64,
    pub unrealized_pnl_cents: i64,
    pub roi_percent: f32,
    pub singles_value_cents: i64,
    pub graded_value_cents: i64,
    pub sealed_value_cents: i64,
    pub average_liquidity_score: u8,
    pub entries: Vec<FfiPortfolioEntry>,
}

/// Coins d'une carte dans une image : haut-gauche, haut-droit, bas-droit, bas-gauche
/// (carte vue en portrait).
#[derive(Debug, Clone, Copy, PartialEq, uniffi::Record)]
pub struct FfiCardQuad {
    pub tl_x: f32,
    pub tl_y: f32,
    pub tr_x: f32,
    pub tr_y: f32,
    pub br_x: f32,
    pub br_y: f32,
    pub bl_x: f32,
    pub bl_y: f32,
}

/// Carte repérée sur une image de l'aperçu caméra.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiFrameDetection {
    /// Coins dans le repère de l'image remise à l'endroit.
    pub quad: FfiCardQuad,
    /// Dimensions de l'image remise à l'endroit (pour projeter les coins sur l'écran).
    pub frame_width: u32,
    pub frame_height: u32,
    pub confidence: f32,
}

/// Photo analysée : carte localisée, redressée et prête pour l'OCR et l'identification.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiLocatedCard {
    /// Carte vue de face en JPEG (63:88, 630 px de large au moins), à l'endroit.
    pub card_jpeg: Vec<u8>,
    /// Zone au-dessus de la carte, où se trouve l'étiquette d'un boîtier de gradation : à lire puis
    /// à passer à `read_slab_label`. Absente quand elle sort de la photo.
    pub label_jpeg: Option<Vec<u8>>,
    /// Coins de la carte dans la photo envoyée.
    pub quad: FfiCardQuad,
    /// Faux si aucun contour n'a été trouvé (le cadre central a servi de repli).
    pub detected: bool,
    pub confidence: f32,
    /// Empreinte visuelle à passer à `identify_card`.
    pub visual_signature: Vec<f32>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiScanCandidate {
    pub card_id: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub number: String,
    pub confidence: f32,
    pub matched_by_ocr: bool,
    /// Pour choisir d'un coup d'œil quand la première proposition n'est pas la bonne.
    pub image_url: Option<String>,
    pub set_name: String,
    /// Langue imprimée sur la carte (« FR », « EN », « JP », « DE », « IT », « ES »), si le texte lu le
    /// dit ; sinon, celle que l'utilisateur ajoute d'habitude.
    pub language: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCenteringReport {
    pub horizontal_left_pct: f32,
    pub horizontal_right_pct: f32,
    pub vertical_top_pct: f32,
    pub vertical_bottom_pct: f32,
    pub centering_subgrade: f32,
    pub psa_10_eligible: bool,
    pub bgs_black_label_eligible: bool,
    pub estimated_grade_10_prob: f32,
    pub summary: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGradingRoi {
    pub company: String,
    pub raw_value_cents: i64,
    pub grading_fee_cents: i64,
    pub estimated_grade_10_value_cents: i64,
    pub estimated_grade_9_value_cents: i64,
    pub expected_value_cents: i64,
    pub recommended: bool,
    pub verdict: String,
}

/// Étiquette d'une carte gradée.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSlabLabel {
    pub company: String,
    pub grade: Option<f32>,
    pub cert_number: Option<String>,
}

/// Produit scellé proposé d'après une photo.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSealedCandidate {
    pub product: FfiSealedProduct,
    pub confidence: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiParsedSlab {
    pub company: String,
    pub cert_number: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPricePoint {
    pub recorded_at_iso: String,
    pub price_cents: i64,
    pub currency: String,
    pub source: String,
    pub sales_30d: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTriggeredAlert {
    pub alert_id: String,
    pub catalog_id: String,
    pub direction: String,
    pub threshold_cents: i64,
    pub current_price_cents: i64,
    pub currency: String,
    /// Nom et numéro de la carte, pour le texte de la notification.
    pub card_name: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTradeBalance {
    pub session_id: String,
    pub room_code: String,
    pub currency: String,
    pub my_total_cents: i64,
    pub partner_total_cents: i64,
    pub delta_for_me_cents: i64,
    pub imbalance_percent: f32,
    pub verdict: String,
}

/// Une carte posée sur la table d'échange, d'un côté ou de l'autre.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTradeItem {
    pub item_id: String,
    /// « mine » : je la donne ; « partner » : je la reçois.
    pub side: String,
    pub catalog_id: String,
    pub display_name: String,
    pub image_url: Option<String>,
    pub unit_value_cents: i64,
    pub quantity: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPortfolioPoint {
    pub date_label: String,
    /// Jours écoulés depuis le 1er janvier 1970, pour placer un ajout sur la courbe.
    pub epoch_day: i64,
    pub market_value_cents: i64,
    pub invested_cents: i64,
}

/// Photo d'un produit scellé, sans son fond (voir `cut_out_product`).
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCutOut {
    pub rgba: Vec<u8>,
    pub width: u32,
    pub height: u32,
}

/// Couleurs du style « Vitrine », tirées de la carte montrée (0xRRGGBB).
#[derive(Debug, Clone, Copy, uniffi::Record)]
pub struct FfiCardTone {
    /// Fond : le texte blanc y reste lisible.
    pub ground: u32,
    /// Même teinte plus claire, pour le prix géant derrière la carte.
    pub glow: u32,
}

/// Évolution de la cote d'un objet de la collection.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPriceChange {
    /// `card` ou `sealed`.
    pub item_kind: String,
    pub catalog_id: String,
    /// Variation en pourcentage ; `None` avec moins de deux jours relevés.
    pub delta_percent: Option<f32>,
    /// Jours réellement couverts par la variation : moins que demandé tant que l'historique est court.
    pub span_days: u32,
    /// Une cote par jour relevé, en centimes d'euro, de la plus ancienne à la plus récente.
    pub points: Vec<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCardMover {
    pub card_id: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub number: String,
    pub image_url: Option<String>,
    pub previous_cents: i64,
    pub current_cents: i64,
    pub delta_percent: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiConditionPrice {
    pub condition: String,
    pub label: String,
    pub multiplier_percent: u32,
    pub price_cents: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCardPricePoint {
    pub date_label: String,
    pub price_cents: i64,
    pub source: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiOwnedCopy {
    pub entry_id: String,
    pub binder_id: Option<String>,
    pub language: String,
    pub finish: String,
    /// Nom de la finition dans la langue de l'app (« Reverse Holo »).
    pub finish_label: String,
    pub condition: String,
    pub graded_label: Option<String>,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    /// Valeur actuelle de la ligne (toute la quantité, en centimes d'euro) selon l'état ou la note ;
    /// `None` sans cote.
    pub value_cents: Option<i64>,
    /// Plus ou moins-value de la ligne ; `None` sans cote ou sans prix d'achat.
    pub gain_cents: Option<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiVariantPrice {
    pub finish: String,
    pub label: String,
    /// `None` quand aucune vente de cette version n'est connue.
    pub price_cents: Option<i64>,
    /// Vrai pour un prix du marché américain (TCGplayer) converti, faux pour une cote Cardmarket.
    pub us_market: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGradedEstimate {
    pub label: String,
    pub company: String,
    pub grade: f32,
    pub estimated_eur_cents: i64,
    /// Vrai quand aucune vente gradée n'est relevée : le prix est la cote brute multipliée par
    /// le coefficient de la note. Faux pour une cote gradée réelle.
    pub is_estimate: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPriceAlert {
    pub alert_id: String,
    pub catalog_id: String,
    pub card_name: String,
    pub language: String,
    pub direction: String,
    pub threshold_cents: i64,
    pub current_price_cents: Option<i64>,
    pub currency: String,
    pub triggered: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCatalogStats {
    pub total_sets: u32,
    pub total_cards: u32,
    pub hashed_cards: u32,
    pub total_sealed: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCardDetail {
    pub card: FfiCard,
    pub in_wishlist: bool,
    pub floor_eur_cents: Option<i64>,
    pub trend_eur_cents: Option<i64>,
    pub usd_market_cents: Option<i64>,
    pub condition_prices: Vec<FfiConditionPrice>,
    pub variant_prices: Vec<FfiVariantPrice>,
    pub graded_estimates: Vec<FfiGradedEstimate>,
    pub history: Vec<FfiCardPricePoint>,
    pub owned_copies: Vec<FfiOwnedCopy>,
    /// Source of the reference price (`cardmarket_trend`, else `cardmarket_floor_nm`, else
    /// `tcgplayer_market`, the US market price converted to euros); `None` without a quote.
    pub price_source: Option<String>,
    /// When that quote was recorded (RFC 3339), so the UI can show how fresh the price is.
    pub price_recorded_at_iso: Option<String>,
    /// Finition du catalogue (`normal`, `holo`, `alt_art`…), proposée par défaut à l'ajout.
    pub default_finish: String,
    /// Sans cote, pourquoi : `pocket` (carte du jeu mobile, qui ne se vend pas), `language` (carte
    /// coréenne ou taïwanaise, que nos sources ne cotent pas) ou `unknown`. `None` quand la carte a une cote.
    pub no_price_reason: Option<String>,
    /// La carte dans chaque langue dont on a l'image. Vide pour une fiche d'une seule langue.
    pub printed: Vec<FfiPrintedCard>,
    /// La langue à montrer d'abord : celle des exemplaires possédés s'ils sont tous dans la même, sinon
    /// celle de l'image de la fiche.
    pub shown_language: Option<String>,
    /// Pour une carte `language` : la japonaise de même dessin, dont la cote sert de repère.
    #[uniffi(default = None)]
    pub japanese_reference: Option<FfiCard>,
}

/// Une langue dont les cartes s'ajoutent à la demande.
#[derive(Debug, Clone, PartialEq, uniffi::Record)]
pub struct FfiLanguagePack {
    /// `KR`, `TW` ou `ZH`.
    pub language: String,
    /// Fichiers à télécharger, à côté du sommaire. `prices` : cotes propres à cette langue.
    pub file: String,
    pub prices: Option<String>,
    pub sets: u32,
    pub cards: u32,
    pub sealed: u32,
    pub installed: bool,
    /// À télécharger sans attendre : une nouvelle version est parue, ou la collection contient des cartes de
    /// cette langue que l'app ne connaît pas (sauvegarde restaurée, autre appareil).
    pub outdated: bool,
}

/// Une carte dans une des langues qui partagent sa fiche.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPrintedCard {
    /// Code de la langue (« DE »).
    pub language: String,
    /// Nom écrit sur la carte.
    pub name: String,
    pub image_url: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiWishlistItem {
    pub card: FfiCard,
    pub language: String,
    pub target_price_cents: Option<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSoldEntry {
    pub id: String,
    pub catalog_id: String,
    pub display_name: String,
    pub language: String,
    pub finish: String,
    pub condition: String,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub sold_price_cents: i64,
    pub fees_cents: i64,
    pub realized_profit_cents: i64,
    pub sold_at: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPokedexSlot {
    pub pokedex_number: u32,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub name_en: String,
    pub representative_card_id: String,
    pub image_url: Option<String>,
    pub owned_quantity: u32,
    pub total_prints: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPokedexSummary {
    pub owned_species: u32,
    pub catalog_species: u32,
    pub national_total: u32,
    pub slots: Vec<FfiPokedexSlot>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTradeRecord {
    pub id: String,
    pub room_code: String,
    pub my_total_cents: i64,
    pub partner_total_cents: i64,
    pub my_summary: String,
    pub partner_summary: String,
    pub completed_at: String,
    pub currency: String,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBinderPageMatch {
    pub slot_index: u32,
    pub card_id: String,
    /// Nom à afficher, dans la langue de l'app (voir `PriceDexEngine::set_language`).
    pub name: String,
    pub number: String,
    pub confidence: f32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPortfolioAnalytics {
    pub realized_profit_cents: i64,
    pub pokedex_owned: u32,
    pub pokedex_total: u32,
    pub wishlist_count: u32,
    pub duplicates_count: u32,
    pub top_movers: Vec<FfiCardMover>,
    pub sold_entries: Vec<FfiSoldEntry>,
}

/// Un jour de la courbe de prix d'un produit.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiChartPoint {
    /// Jour (AAAA-MM-JJ).
    pub day: String,
    /// Jours écoulés depuis le 1er janvier 1970, pour placer le point sur l'axe du temps.
    pub epoch_day: i64,
    /// Cote du jour, en centimes d'euro (la ligne).
    pub price_cents: Option<i64>,
    /// Moyenne des ventes réelles du jour sur Cardmarket, en centimes d'euro (les points).
    pub sales_cents: Option<i64>,
    /// Point d'amorce : moyenne des ventes sur 30 ou 7 jours, pas un relevé du jour.
    pub estimated: bool,
}

/// Courbe de prix et cotes du jour d'une carte ou d'un scellé.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPriceChart {
    pub points: Vec<FfiChartPoint>,
    /// Cote du jour en centimes d'euro.
    pub current_cents: Option<i64>,
    /// Prix le plus bas proposé sur Cardmarket (« à partir de »).
    pub low_cents: Option<i64>,
    /// Prix TCGplayer converti en euros, à titre indicatif.
    pub usd_market_eur_cents: Option<i64>,
    /// `cardmarket`, `tcgplayer`, `catalog` (valeur figée du catalogue) ou `none`.
    pub source: String,
    pub recorded_at_iso: Option<String>,
    /// Prix des ventes aux États-Unis (TCGplayer) convertis en euros, un par semaine depuis février
    /// 2024. Vide sans cote Cardmarket : ces prix sont alors dans `points`.
    #[uniffi(default = [])]
    pub us_points: Vec<FfiChartPoint>,
}

/// Liens vers les places de marché.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiMarketLinks {
    pub cardmarket_url: String,
    /// `true` : le lien ouvre la fiche exacte du produit ; `false` : une recherche.
    pub cardmarket_exact: bool,
    pub tcgplayer_url: Option<String>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTrendItem {
    /// `card` ou `sealed`.
    pub item_kind: String,
    pub catalog_id: String,
    pub name: String,
    /// Extension et numéro d'une carte ; vide pour un scellé.
    pub subtitle: String,
    pub image_url: Option<String>,
    /// Catégorie d'un scellé (`booster_box`, `elite_trainer_box`…).
    pub sealed_category: Option<String>,
    pub from_cents: i64,
    pub to_cents: i64,
    pub delta_percent: f32,
    /// `true` : variation relevée jour après jour ; `false` : moyenne des ventes 7 jours
    /// comparée à celle sur 30 jours (en attendant assez d'historique).
    pub from_history: bool,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiTrendGroup {
    /// `cards`, `etb`, `displays` ou `sealed`.
    pub family: String,
    pub window_days: u32,
    pub risers: Vec<FfiTrendItem>,
    pub fallers: Vec<FfiTrendItem>,
}
