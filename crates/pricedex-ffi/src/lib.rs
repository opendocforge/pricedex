use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use chrono::{Datelike, Utc};
use pricedex_db::{
    multitcg::seed_multitcg_catalog, seed::seed_pokemon_starter_catalog, PriceDexDb,
};
use pricedex_domain::{
    AlertDirection, Binder, BinderMode, Card, CardCondition, CardFinish, CardLanguage,
    CollectionEntry, Currency, GradedInfo, GradingCompany, ItemKind, PriceAlert, PriceQuote,
    PriceSource, TcgGame,
};
use pricedex_pricing::{
    compute_portfolio, estimate_grading_roi, evaluate_price_alerts, FxRates, LiquidityTier,
};
use pricedex_trade::{FairnessVerdict, TradeLineItem, TradeSession, TradeSide};
use pricedex_vision::{
    analyze_card_centering_from_bytes, compute_dhash_from_bytes, compute_dual_dhash_from_bytes,
    match_card_by_dhash, normalize_barcode, parse_slab_qr_or_cert, ScanIndex, SetScanMeta,
};
use thiserror::Error;
use uuid::Uuid;

uniffi::setup_scaffolding!();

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
    pub name_fr: String,
    pub name_en: String,
    pub series: String,
    pub total_cards: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCard {
    pub id: String,
    pub game: String,
    pub set_id: String,
    pub number: String,
    pub name_fr: String,
    pub name_en: String,
    pub name_jp: Option<String>,
    pub rarity: String,
    pub illustrator: Option<String>,
    pub pokedex_number: Option<u32>,
    pub image_url: Option<String>,
    pub market_price_eur_cents: Option<i64>,
    pub sales_30d: u32,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBinderSlot {
    pub card_id: String,
    pub number: String,
    pub name_fr: String,
    pub rarity: String,
    pub image_url: Option<String>,
    pub owned_quantity: u32,
    pub market_price_eur_cents: Option<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiSealedProduct {
    pub id: String,
    pub name_fr: String,
    pub name_en: String,
    pub category: String,
    pub ean_barcode: Option<String>,
    pub language: String,
    pub market_price_eur_cents: Option<i64>,
    /// `true` quand aucune cote n'existe pour ce produit : `market_price_eur_cents` est alors
    /// la valeur relevée à l'import du catalogue, pas un prix de marché à jour.
    pub market_price_is_estimate: bool,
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

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiScanCandidate {
    pub card_id: String,
    pub name_fr: String,
    pub number: String,
    pub confidence: f32,
    pub matched_by_ocr: bool,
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

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiPortfolioPoint {
    pub date_label: String,
    pub market_value_cents: i64,
    pub invested_cents: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiCardMover {
    pub card_id: String,
    pub name_fr: String,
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
    pub condition: String,
    pub graded_label: Option<String>,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiVariantPrice {
    pub finish: String,
    pub label: String,
    pub price_cents: i64,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiGradedEstimate {
    pub label: String,
    pub company: String,
    pub grade: f32,
    pub estimated_eur_cents: i64,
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
    /// Source of the reference price (`cardmarket_trend`, else `cardmarket_floor_nm`); `None` without a quote.
    pub price_source: Option<String>,
    /// When that quote was recorded (RFC 3339), so the UI can show how fresh the price is.
    pub price_recorded_at_iso: Option<String>,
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
    pub name_fr: String,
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
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiBinderPageMatch {
    pub slot_index: u32,
    pub card_id: String,
    pub name_fr: String,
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

/// Main mobile engine object shared across Android (Kotlin) and iOS (Swift) via UniFFI.
#[derive(uniffi::Object)]
pub struct PriceDexEngine {
    db: PriceDexDb,
    fx: FxRates,
    trades: Mutex<HashMap<String, TradeSession>>,
    scan_cache: Mutex<Option<Vec<Card>>>,
    scan_index: Mutex<Option<ScanIndex>>,
}

#[uniffi::export]
impl PriceDexEngine {
    #[uniffi::constructor]
    pub fn new(db_path: String) -> Result<Arc<Self>, FfiError> {
        let db = PriceDexDb::open_file(&db_path).map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        seed_pokemon_starter_catalog(&db).map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        seed_multitcg_catalog(&db).map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        Ok(Arc::new(Self {
            db,
            fx: FxRates::default(),
            trades: Mutex::new(HashMap::new()),
            scan_cache: Mutex::new(None),
            scan_index: Mutex::new(None),
        }))
    }

    #[uniffi::constructor]
    pub fn open_in_memory() -> Result<Arc<Self>, FfiError> {
        let db = PriceDexDb::open_in_memory().map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        seed_pokemon_starter_catalog(&db).map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        seed_multitcg_catalog(&db).map_err(|e| FfiError::Database {
            msg: e.to_string(),
        })?;
        Ok(Arc::new(Self {
            db,
            fx: FxRates::default(),
            trades: Mutex::new(HashMap::new()),
            scan_cache: Mutex::new(None),
            scan_index: Mutex::new(None),
        }))
    }

    /// Merges a bundled offline SQLite catalog snapshot (e.g., TCGdex FR/EN/JP) into the user DB.
    pub fn merge_catalog_snapshot(&self, snapshot_path: String) -> Result<u32, FfiError> {
        let count = self
            .db
            .merge_catalog_from_path(&snapshot_path)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        if let Ok(mut guard) = self.scan_cache.lock() {
            *guard = None;
        }
        if let Ok(mut guard) = self.scan_index.lock() {
            *guard = None;
        }
        Ok(count as u32)
    }

    /// Applique le flux de prix quotidien (`prices.json` publié par GitHub Actions).
    /// Retourne le nombre de cartes mises à jour (0 si ce flux était déjà appliqué).
    pub fn apply_price_feed_json(&self, json: String) -> Result<u32, FfiError> {
        let stats = self
            .db
            .apply_price_feed_json(&json)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(stats.cards_updated as u32)
    }

    /// Date (RFC 3339) du dernier flux de prix appliqué, pour afficher « Prix du … ».
    pub fn price_feed_updated_at(&self) -> Option<String> {
        self.db.price_feed_generated_at().ok().flatten()
    }

    /// Every card present in the collection with its current market price, so that lists of
    /// owned items do not need one `get_card_detail` call per row.
    pub fn list_owned_cards(&self) -> Result<Vec<FfiCard>, FfiError> {
        let cards = self
            .db
            .list_owned_cards()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(cards.len());
        for c in cards {
            let quote = self
                .db
                .latest_price_quote(
                    ItemKind::Card,
                    &c.id,
                    CardLanguage::Fr,
                    c.default_finish,
                    None,
                )
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let (price_eur, sales_30d) = match quote {
                Some(q) => (
                    Some(
                        self.fx
                            .convert_minor(q.price_cents, q.currency, Currency::Eur),
                    ),
                    q.sales_30d,
                ),
                None => (None, 0),
            };
            out.push(FfiCard {
                id: c.id,
                game: c.game.as_str().to_string(),
                set_id: c.set_id,
                number: c.number,
                name_fr: c.name_fr,
                name_en: c.name_en,
                name_jp: c.name_jp,
                rarity: c.rarity,
                illustrator: c.illustrator,
                pokedex_number: c.pokedex_number,
                image_url: c.image_url,
                market_price_eur_cents: price_eur,
                sales_30d,
            });
        }
        Ok(out)
    }

    /// Distinct cards owned per set id, computed in one query (sets with none are absent).
    pub fn owned_card_count_by_set(&self) -> Result<HashMap<String, u32>, FfiError> {
        let counts = self
            .db
            .owned_card_count_by_set()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(counts.into_iter().collect())
    }

    pub fn list_sets(&self) -> Result<Vec<FfiCardSet>, FfiError> {
        let sets = self
            .db
            .list_sets(None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(sets
            .into_iter()
            .map(|s| FfiCardSet {
                id: s.id,
                game: s.game.as_str().to_string(),
                code: s.code,
                name_fr: s.name_fr,
                name_en: s.name_en,
                series: s.series,
                total_cards: s.total_cards,
            })
            .collect())
    }

    pub fn search_cards(&self, query: String, limit: u32) -> Result<Vec<FfiCard>, FfiError> {
        let cards = self
            .db
            .search_cards(&query, limit as usize)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(cards.len());
        for c in cards {
            let quote = self
                .db
                .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let (price_eur, sales_30d) = match quote {
                Some(q) => (
                    Some(self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)),
                    q.sales_30d,
                ),
                None => (None, 0),
            };
            out.push(FfiCard {
                id: c.id,
                game: c.game.as_str().to_string(),
                set_id: c.set_id,
                number: c.number,
                name_fr: c.name_fr,
                name_en: c.name_en,
                name_jp: c.name_jp,
                rarity: c.rarity,
                illustrator: c.illustrator,
                pokedex_number: c.pokedex_number,
                image_url: c.image_url,
                market_price_eur_cents: price_eur,
                sales_30d,
            });
        }
        Ok(out)
    }

    /// Returns every card in a set annotated with the user's owned quantity for the 3x3 Visual Binder.
    pub fn get_binder_grid(&self, set_id: String) -> Result<Vec<FfiBinderSlot>, FfiError> {
        let cards = self
            .db
            .list_cards_in_set(&set_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let entries = self
            .db
            .list_collection_entries(None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        let mut owned_map: HashMap<String, u32> = HashMap::new();
        for e in entries {
            if e.item_kind == ItemKind::Card {
                *owned_map.entry(e.catalog_id).or_insert(0) += e.quantity;
            }
        }

        let mut slots = Vec::with_capacity(cards.len());
        for c in cards {
            let price_eur = self
                .db
                .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?
                .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            let qty = owned_map.get(&c.id).copied().unwrap_or(0);
            slots.push(FfiBinderSlot {
                card_id: c.id,
                number: c.number,
                name_fr: c.name_fr,
                rarity: c.rarity,
                image_url: c.image_url,
                owned_quantity: qty,
                market_price_eur_cents: price_eur,
            });
        }
        Ok(slots)
    }

    pub fn list_sealed_products(&self) -> Result<Vec<FfiSealedProduct>, FfiError> {
        let products = self
            .db
            .list_sealed_products()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let quote_map = self
            .db
            .list_latest_sealed_prices_eur()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(products.len());
        for p in products {
            let quoted = quote_map.get(&p.id).copied();
            out.push(FfiSealedProduct {
                id: p.id,
                name_fr: p.name_fr,
                name_en: p.name_en,
                category: p.category.as_str().to_string(),
                ean_barcode: p.ean_barcode,
                language: p.language.as_str().to_string(),
                market_price_is_estimate: quoted.is_none() && p.msrp_eur_cents.is_some(),
                market_price_eur_cents: quoted.or(p.msrp_eur_cents),
            });
        }
        Ok(out)
    }

    pub fn scan_sealed_barcode(
        &self,
        raw_barcode: String,
    ) -> Result<Option<FfiSealedProduct>, FfiError> {
        let Some(ean) = normalize_barcode(&raw_barcode) else {
            return Ok(None);
        };
        let found = self
            .db
            .find_sealed_by_ean(&ean)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        match found {
            Some(p) => {
                let quote = self
                    .db
                    .latest_price_quote(
                        ItemKind::Sealed,
                        &p.id,
                        p.language,
                        CardFinish::Normal,
                        None,
                    )
                    .map_err(|e| FfiError::Database { msg: e.to_string() })?;
                let quoted = quote.map(|q| {
                    self.fx
                        .convert_minor(q.price_cents, q.currency, Currency::Eur)
                });
                Ok(Some(FfiSealedProduct {
                    id: p.id,
                    name_fr: p.name_fr,
                    name_en: p.name_en,
                    category: p.category.as_str().to_string(),
                    ean_barcode: p.ean_barcode,
                    language: p.language.as_str().to_string(),
                    market_price_is_estimate: quoted.is_none() && p.msrp_eur_cents.is_some(),
                    market_price_eur_cents: quoted.or(p.msrp_eur_cents),
                }))
            }
            None => Ok(None),
        }
    }

    pub fn parse_slab_qr(&self, raw_qr: String) -> Option<FfiParsedSlab> {
        parse_slab_qr_or_cert(&raw_qr).map(|p| FfiParsedSlab {
            company: p.company.as_str().to_string(),
            cert_number: p.cert_number,
        })
    }

    pub fn scan_card_image(
        &self,
        image_bytes: Vec<u8>,
        top_k: u32,
    ) -> Result<Vec<FfiScanCandidate>, FfiError> {
        let query_hash = compute_dhash_from_bytes(&image_bytes).map_err(|e| FfiError::Vision {
            msg: e.to_string(),
        })?;
        let index = self
            .db
            .list_cards_with_visual_hashes()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let matches = match_card_by_dhash(query_hash, &index, top_k.max(1) as usize);
        Ok(matches
            .into_iter()
            .map(|m| FfiScanCandidate {
                card_id: m.card_id,
                name_fr: m.name_fr,
                number: m.number,
                confidence: m.confidence,
                matched_by_ocr: m.matched_by_ocr,
            })
            .collect())
    }

    /// Hybrid industrial scanner fusing 4-corner perspective rectification + visual hash
    /// with on-device OCR text hints from ML Kit (Android) or Apple Vision (iOS).
    pub fn scan_card_hybrid(
        &self,
        image_bytes: Vec<u8>,
        ocr_text_hint: Option<String>,
        top_k: u32,
    ) -> Result<Vec<FfiScanCandidate>, FfiError> {
        let query_hashes = if image_bytes.is_empty() {
            None
        } else {
            compute_dual_dhash_from_bytes(&image_bytes).ok()
        };
        let mut idx_guard = self.scan_index.lock().map_err(|_| FfiError::Database {
            msg: "scan index mutex poisoned".into(),
        })?;
        if idx_guard.is_none() {
            let cards = self
                .db
                .list_all_cards(250_000)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let sets_vec = self
                .db
                .list_sets(None)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let set_meta: HashMap<String, SetScanMeta> = sets_vec
                .into_iter()
                .map(|s| {
                    (
                        s.id,
                        SetScanMeta {
                            code: s.code,
                            release_year: s.release_date.map(|d| d.year()),
                        },
                    )
                })
                .collect();
            *idx_guard = Some(ScanIndex::build(&cards, &set_meta));
        }
        let index = idx_guard.as_ref().expect("scan index initialized");
        let matches = index.match_hybrid(
            query_hashes,
            ocr_text_hint.as_deref(),
            top_k.max(1) as usize,
        );
        Ok(matches
            .into_iter()
            .map(|m| FfiScanCandidate {
                card_id: m.card_id,
                name_fr: m.name_fr,
                number: m.number,
                confidence: m.confidence,
                matched_by_ocr: m.matched_by_ocr,
            })
            .collect())
    }

    pub fn analyze_centering(&self, image_bytes: Vec<u8>) -> Result<FfiCenteringReport, FfiError> {
        let r = analyze_card_centering_from_bytes(&image_bytes).map_err(|e| FfiError::Vision {
            msg: e.to_string(),
        })?;
        Ok(FfiCenteringReport {
            horizontal_left_pct: r.horizontal_left_pct,
            horizontal_right_pct: r.horizontal_right_pct,
            vertical_top_pct: r.vertical_top_pct,
            vertical_bottom_pct: r.vertical_bottom_pct,
            centering_subgrade: r.centering_subgrade,
            psa_10_eligible: r.psa_10_eligible,
            bgs_black_label_eligible: r.bgs_black_label_eligible,
            estimated_grade_10_prob: r.estimated_grade_10_prob,
            summary: r.summary,
        })
    }

    pub fn estimate_grading_roi(
        &self,
        catalog_id: String,
        language: String,
        company: String,
        prob_grade_10: f32,
    ) -> Result<FfiGradingRoi, FfiError> {
        let lang = CardLanguage::from_str_code(&language).unwrap_or(CardLanguage::Fr);
        let comp = GradingCompany::from_str_code(&company).unwrap_or(GradingCompany::Psa);
        let roi = estimate_grading_roi(&self.db, &catalog_id, lang, comp, prob_grade_10, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiGradingRoi {
            company: roi.company.as_str().to_string(),
            raw_value_cents: roi.raw_value_cents,
            grading_fee_cents: roi.grading_fee_cents,
            estimated_grade_10_value_cents: roi.estimated_grade_10_value_cents,
            estimated_grade_9_value_cents: roi.estimated_grade_9_value_cents,
            expected_value_cents: roi.expected_value_cents,
            recommended: roi.recommended,
            verdict: roi.verdict,
        })
    }

    pub fn get_price_history(
        &self,
        catalog_id: String,
        language: String,
    ) -> Result<Vec<FfiPricePoint>, FfiError> {
        let lang = CardLanguage::from_str_code(&language).unwrap_or(CardLanguage::Fr);
        let quotes = self
            .db
            .price_history(ItemKind::Card, &catalog_id, lang, None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(quotes
            .into_iter()
            .map(|q| FfiPricePoint {
                recorded_at_iso: q.recorded_at.to_rfc3339(),
                price_cents: q.price_cents,
                currency: q.currency.as_str().to_string(),
                source: q.source.as_str().to_string(),
                sales_30d: q.sales_30d,
            })
            .collect())
    }

    /// Applies a JSON array of `PriceQuote` objects fetched from `pricedex-server`.
    pub fn apply_price_snapshot_json(&self, snapshot_json: String) -> Result<u32, FfiError> {
        let quotes: Vec<PriceQuote> =
            serde_json::from_str(&snapshot_json).map_err(|e| FfiError::InvalidArgument {
                msg: e.to_string(),
            })?;
        for q in &quotes {
            self.db
                .insert_price_quote(q)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        }
        Ok(quotes.len() as u32)
    }

    pub fn create_price_alert(
        &self,
        catalog_id: String,
        language: String,
        direction: String,
        threshold_cents: i64,
        currency: String,
    ) -> Result<String, FfiError> {
        let id = Uuid::new_v4().to_string();
        let alert = PriceAlert {
            id: id.clone(),
            item_kind: ItemKind::Card,
            catalog_id,
            language: CardLanguage::from_str_code(&language).unwrap_or(CardLanguage::Fr),
            direction: AlertDirection::from_str_code(&direction).unwrap_or(AlertDirection::Below),
            threshold_cents,
            currency: Currency::from_str_code(&currency).unwrap_or(Currency::Eur),
            active: true,
            created_at: Utc::now(),
        };
        self.db
            .upsert_price_alert(&alert)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(id)
    }

    pub fn check_triggered_alerts(&self) -> Result<Vec<FfiTriggeredAlert>, FfiError> {
        let hits = evaluate_price_alerts(&self.db, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(hits
            .into_iter()
            .map(|h| FfiTriggeredAlert {
                alert_id: h.alert.id,
                catalog_id: h.alert.catalog_id,
                direction: h.alert.direction.as_str().to_string(),
                threshold_cents: h.alert.threshold_cents,
                current_price_cents: h.current_price_cents,
                currency: h.currency.as_str().to_string(),
            })
            .collect())
    }

    pub fn add_card_to_collection(&self, input: FfiAddCardRequest) -> Result<String, FfiError> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now();
        let graded = match (input.graded_company, input.graded_score) {
            (Some(c), Some(score)) => {
                GradingCompany::from_str_code(&c).map(|company| GradedInfo {
                    company,
                    grade: score,
                    cert_number: input.graded_cert,
                })
            }
            _ => None,
        };

        let entry = CollectionEntry {
            id: id.clone(),
            binder_id: input.binder_id,
            item_kind: ItemKind::Card,
            catalog_id: input.catalog_id,
            language: CardLanguage::from_str_code(&input.language).unwrap_or(CardLanguage::Fr),
            finish: CardFinish::from_str_code(&input.finish).unwrap_or(CardFinish::Normal),
            condition: CardCondition::from_str_code(&input.condition).unwrap_or(CardCondition::NM),
            graded,
            quantity: input.quantity.max(1),
            purchase_price_cents: input.purchase_price_cents,
            purchase_currency: Currency::from_str_code(&input.purchase_currency)
                .unwrap_or(Currency::Eur),
            acquired_at: None,
            notes: input.notes,
            created_at: now,
            updated_at: now,
        };

        self.db
            .upsert_collection_entry(&entry)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(id)
    }

    pub fn add_sealed_to_collection(&self, input: FfiAddSealedRequest) -> Result<String, FfiError> {
        let id = Uuid::new_v4().to_string();
        let now = Utc::now();
        let entry = CollectionEntry {
            id: id.clone(),
            binder_id: None,
            item_kind: ItemKind::Sealed,
            catalog_id: input.catalog_id,
            language: CardLanguage::from_str_code(&input.language).unwrap_or(CardLanguage::Fr),
            finish: CardFinish::Normal,
            condition: CardCondition::NM,
            graded: None,
            quantity: input.quantity.max(1),
            purchase_price_cents: input.purchase_price_cents,
            purchase_currency: Currency::from_str_code(&input.purchase_currency)
                .unwrap_or(Currency::Eur),
            acquired_at: None,
            notes: input.notes,
            created_at: now,
            updated_at: now,
        };
        self.db
            .upsert_collection_entry(&entry)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(id)
    }

    pub fn remove_collection_entry(&self, entry_id: String) -> Result<bool, FfiError> {
        self.db
            .delete_collection_entry(&entry_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn get_portfolio_summary(
        &self,
        currency: String,
        binder_id: Option<String>,
    ) -> Result<FfiPortfolioSummary, FfiError> {
        let cur = Currency::from_str_code(&currency).unwrap_or(Currency::Eur);
        let p = compute_portfolio(&self.db, binder_id.as_deref(), cur, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiPortfolioSummary {
            currency: p.currency.as_str().to_string(),
            total_items: p.total_items,
            unique_entries: p.unique_entries,
            total_market_value_cents: p.total_market_value_cents,
            total_cost_basis_cents: p.total_cost_basis_cents,
            unrealized_pnl_cents: p.unrealized_pnl_cents,
            roi_percent: p.roi_percent,
            singles_value_cents: p.singles_value_cents,
            graded_value_cents: p.graded_value_cents,
            sealed_value_cents: p.sealed_value_cents,
            average_liquidity_score: p.average_liquidity_score,
            entries: p
                .entries
                .into_iter()
                .map(|e| FfiPortfolioEntry {
                    entry_id: e.entry_id,
                    catalog_id: e.catalog_id,
                    item_kind: e.item_kind.as_str().to_string(),
                    quantity: e.quantity,
                    unit_market_value_cents: e.unit_market_value_cents,
                    total_market_value_cents: e.total_market_value_cents,
                    unrealized_pnl_cents: e.unrealized_pnl_cents,
                    liquidity_label: liquidity_label(e.liquidity_tier).to_string(),
                    liquidity_score: e.liquidity_score,
                })
                .collect(),
        })
    }

    pub fn list_binders(&self) -> Result<Vec<FfiBinder>, FfiError> {
        let binders = self
            .db
            .list_binders()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(binders.len());
        for b in binders {
            let prog = self
                .db
                .binder_progress(&b.id)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let (owned, total, pct) = match prog {
                Some(p) => (p.owned_unique, p.total_target, p.completion_percent),
                None => (0, 0, 0.0),
            };
            out.push(FfiBinder {
                id: b.id,
                name: b.name,
                game: b.game.as_str().to_string(),
                language: b.language.as_str().to_string(),
                mode: b.mode.as_str().to_string(),
                owned_unique: owned,
                total_target: total,
                completion_percent: pct,
            });
        }
        Ok(out)
    }

    pub fn export_csv(&self) -> Result<String, FfiError> {
        self.db
            .export_collection_csv()
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn import_csv(&self, csv_content: String, binder_id: Option<String>) -> Result<u32, FfiError> {
        let count = self
            .db
            .import_collection_csv(&csv_content, binder_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(count as u32)
    }

    pub fn export_sync_json(&self) -> Result<String, FfiError> {
        self.db
            .export_sync_entries_json()
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn merge_sync_json(&self, payload_json: String) -> Result<u32, FfiError> {
        let merged = self
            .db
            .merge_sync_entries_json(&payload_json)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(merged as u32)
    }

    pub fn create_trade_session(&self, currency: String) -> Result<FfiTradeBalance, FfiError> {
        let cur = Currency::from_str_code(&currency).unwrap_or(Currency::Eur);
        let session = TradeSession::new(cur);
        let balance = session_to_ffi_balance(&session);
        let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        guard.insert(session.id.clone(), session);
        Ok(balance)
    }

    #[allow(clippy::too_many_arguments)]
    pub fn add_trade_item(
        &self,
        session_id: String,
        side: String,
        catalog_id: String,
        display_name: String,
        unit_value_cents: i64,
        quantity: u32,
    ) -> Result<FfiTradeBalance, FfiError> {
        let parsed_side = match side.to_ascii_lowercase().as_str() {
            "mine" | "me" => TradeSide::Mine,
            "partner" | "other" => TradeSide::Partner,
            _ => {
                return Err(FfiError::InvalidArgument {
                    msg: format!("unknown trade side: {side}"),
                })
            }
        };
        let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        let session = guard.get_mut(&session_id).ok_or_else(|| FfiError::Trade {
            msg: format!("trade session not found: {session_id}"),
        })?;
        session
            .add_item(TradeLineItem {
                id: Uuid::new_v4().to_string(),
                side: parsed_side,
                item_kind: ItemKind::Card,
                catalog_id,
                display_name,
                language: CardLanguage::Fr,
                finish: CardFinish::Normal,
                condition: CardCondition::NM,
                graded: None,
                quantity: quantity.max(1),
                unit_value_cents,
            })
            .map_err(|e| FfiError::Trade { msg: e.to_string() })?;
        Ok(session_to_ffi_balance(session))
    }

    pub fn get_trade_qr_uri(&self, session_id: String) -> Result<String, FfiError> {
        let guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        let session = guard.get(&session_id).ok_or_else(|| FfiError::Trade {
            msg: format!("trade session not found: {session_id}"),
        })?;
        session
            .to_qr_uri()
            .map_err(|e| FfiError::Trade { msg: e.to_string() })
    }

    pub fn import_trade_qr_uri(&self, qr_uri: String) -> Result<FfiTradeBalance, FfiError> {
        let session = TradeSession::from_qr_uri(&qr_uri)
            .map_err(|e| FfiError::Trade { msg: e.to_string() })?;
        let balance = session_to_ffi_balance(&session);
        let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        guard.insert(session.id.clone(), session);
        Ok(balance)
    }

    /// Valide l'échange : transfère les cartes dans la collection et enregistre dans le journal.
    pub fn complete_trade_session(&self, session_id: String) -> Result<FfiTradeRecord, FfiError> {
        let (room_code, my_total, partner_total, my_items, partner_items) = {
            let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
                msg: "trade lock poisoned".into(),
            })?;
            let session = guard.get_mut(&session_id).ok_or_else(|| FfiError::Trade {
                msg: format!("trade session not found: {session_id}"),
            })?;
            let bal = session.compute_balance();
            session.finalized = true;
            let mine: Vec<TradeLineItem> = session
                .items
                .iter()
                .filter(|i| i.side == TradeSide::Mine)
                .cloned()
                .collect();
            let partner: Vec<TradeLineItem> = session
                .items
                .iter()
                .filter(|i| i.side == TradeSide::Partner)
                .cloned()
                .collect();
            (
                session.room_code.clone(),
                bal.my_total_cents,
                bal.partner_total_cents,
                mine,
                partner,
            )
        };

        let now = Utc::now();
        // Ajoute les cartes reçues du partenaire dans ma collection
        for item in &partner_items {
            self.db
                .upsert_collection_entry(&CollectionEntry {
                    id: Uuid::new_v4().to_string(),
                    binder_id: None,
                    item_kind: item.item_kind,
                    catalog_id: item.catalog_id.clone(),
                    language: item.language,
                    finish: item.finish,
                    condition: item.condition,
                    graded: item.graded.clone(),
                    quantity: item.quantity,
                    purchase_price_cents: Some(item.unit_value_cents),
                    purchase_currency: Currency::Eur,
                    acquired_at: Some(now.date_naive()),
                    notes: Some(format!("Échange {room_code}")),
                    created_at: now,
                    updated_at: now,
                })
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        }

        // Retire les cartes cédées si présentes dans ma collection
        for item in &my_items {
            if let Ok(existing) = self.db.list_entries_for_card(&item.catalog_id) {
                if let Some(first) = existing.first() {
                    if first.quantity <= item.quantity {
                        let _ = self.db.delete_collection_entry(&first.id);
                    } else {
                        let mut updated = first.clone();
                        updated.quantity -= item.quantity;
                        updated.updated_at = now;
                        let _ = self.db.upsert_collection_entry(&updated);
                    }
                }
            }
        }

        let my_summary = if my_items.is_empty() {
            "Aucun objet".into()
        } else {
            my_items
                .iter()
                .map(|i| i.display_name.clone())
                .collect::<Vec<_>>()
                .join(", ")
        };
        let partner_summary = if partner_items.is_empty() {
            "Aucun objet".into()
        } else {
            partner_items
                .iter()
                .map(|i| i.display_name.clone())
                .collect::<Vec<_>>()
                .join(", ")
        };

        let rec = self
            .db
            .record_trade_history(&room_code, my_total, partner_total, &my_summary, &partner_summary)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiTradeRecord {
            id: rec.id,
            room_code: rec.room_code,
            my_total_cents: rec.my_total_cents,
            partner_total_cents: rec.partner_total_cents,
            my_summary: rec.my_summary,
            partner_summary: rec.partner_summary,
            completed_at: rec.completed_at,
        })
    }

    pub fn list_trade_history(&self) -> Result<Vec<FfiTradeRecord>, FfiError> {
        let rows = self
            .db
            .list_trade_history()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(rows
            .into_iter()
            .map(|r| FfiTradeRecord {
                id: r.id,
                room_code: r.room_code,
                my_total_cents: r.my_total_cents,
                partner_total_cents: r.partner_total_cents,
                my_summary: r.my_summary,
                partner_summary: r.partner_summary,
                completed_at: r.completed_at,
            })
            .collect())
    }

    /// Courbe historique réelle du portefeuille (Valeur marché vs Capital investi).
    pub fn get_portfolio_history(&self, days: u32) -> Result<Vec<FfiPortfolioPoint>, FfiError> {
        let pts = self
            .db
            .compute_portfolio_history(days)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(pts
            .into_iter()
            .map(|p| FfiPortfolioPoint {
                date_label: p.date_label,
                market_value_cents: p.market_value_cents,
                invested_cents: p.invested_cents,
            })
            .collect())
    }

    /// Tableau de bord analytique : profit réalisé, Pokédex, Wishlist, Doublons et Top Hausses/Baisses.
    pub fn get_portfolio_analytics(&self) -> Result<FfiPortfolioAnalytics, FfiError> {
        let realized = self
            .db
            .total_realized_profit_cents()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let (pokedex_owned, _) = self
            .db
            .get_pokedex_grid()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let wishlist_count = self
            .db
            .list_wishlist()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .len() as u32;
        let duplicates_count = self
            .db
            .list_duplicate_card_ids()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .len() as u32;
        let movers = self
            .db
            .compute_top_movers(8)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let sold = self
            .db
            .list_sold_entries()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        Ok(FfiPortfolioAnalytics {
            realized_profit_cents: realized,
            pokedex_owned,
            pokedex_total: 1025,
            wishlist_count,
            duplicates_count,
            top_movers: movers
                .into_iter()
                .map(|m| FfiCardMover {
                    card_id: m.card_id,
                    name_fr: m.name_fr,
                    number: m.number,
                    image_url: m.image_url,
                    previous_cents: m.previous_cents,
                    current_cents: m.current_cents,
                    delta_percent: m.delta_percent,
                })
                .collect(),
            sold_entries: sold
                .into_iter()
                .map(|s| FfiSoldEntry {
                    id: s.id,
                    catalog_id: s.catalog_id,
                    display_name: s.display_name,
                    language: s.language,
                    finish: s.finish,
                    condition: s.condition,
                    quantity: s.quantity,
                    purchase_price_cents: s.purchase_price_cents,
                    sold_price_cents: s.sold_price_cents,
                    fees_cents: s.fees_cents,
                    realized_profit_cents: s.realized_profit_cents,
                    sold_at: s.sold_at,
                })
                .collect(),
        })
    }

    /// Fiche complète d'une carte : cotes multi-marchés, grille par état, variantes, estimations gradées, historique et exemplaires possédés.
    pub fn get_card_detail(&self, card_id: String) -> Result<FfiCardDetail, FfiError> {
        let card = self
            .db
            .get_card_by_id(&card_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .ok_or_else(|| FfiError::InvalidArgument {
                msg: format!("carte introuvable : {card_id}"),
            })?;

        let fr_history = self
            .db
            .price_history(ItemKind::Card, &card.id, CardLanguage::Fr, None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let en_latest = self
            .db
            .latest_price_quote(ItemKind::Card, &card.id, CardLanguage::En, card.default_finish, None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        let floor_quote = fr_history
            .iter()
            .rev()
            .find(|q| q.source == PriceSource::CardmarketFloorNm);
        let trend_quote = fr_history
            .iter()
            .rev()
            .find(|q| q.source == PriceSource::CardmarketTrend);
        let floor_eur = floor_quote.map(|q| {
            self.fx
                .convert_minor(q.price_cents, q.currency, Currency::Eur)
        });
        let trend_eur = trend_quote.map(|q| {
            self.fx
                .convert_minor(q.price_cents, q.currency, Currency::Eur)
        });
        let reference_quote = trend_quote.or(floor_quote);
        let reference_eur = trend_eur.or(floor_eur);
        let usd_market = en_latest.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Usd));

        let cond_defs = [
            (CardCondition::NM, "Near Mint"),
            (CardCondition::EX, "Excellent"),
            (CardCondition::GD, "Good"),
            (CardCondition::PL, "Played"),
            (CardCondition::PO, "Poor"),
        ];
        let base_nm = reference_eur.unwrap_or(0);
        let condition_prices = cond_defs
            .iter()
            .map(|(cond, label)| {
                let mult = cond.price_multiplier();
                FfiConditionPrice {
                    condition: cond.as_str().to_string(),
                    label: (*label).to_string(),
                    multiplier_percent: (mult * 100.0).round() as u32,
                    price_cents: (base_nm as f64 * mult).round() as i64,
                }
            })
            .collect();

        let variant_defs = [
            ("normal", "Normal", 1.00f64),
            ("reverse_holo", "Reverse Holo", 1.25),
            ("holo", "Holo", 1.15),
            ("pokeball_reverse", "Poké Ball Rev.", 1.85),
            ("masterball_reverse", "Master Ball Rev.", 3.60),
            ("first_edition", "1ère Édition", 2.40),
        ];
        let variant_prices: Vec<FfiVariantPrice> = variant_defs
            .iter()
            .map(|(finish, label, mult)| FfiVariantPrice {
                finish: (*finish).to_string(),
                label: (*label).to_string(),
                price_cents: (base_nm as f64 * mult).round() as i64,
            })
            .collect();

        let graded_defs = [
            ("PSA 9", "PSA", 9.0f32, 1.75f64),
            ("PSA 10", "PSA", 10.0, 3.40),
            ("PCA 9.5", "PCA", 9.5, 1.95),
            ("BGS 9.5", "BGS", 9.5, 2.40),
            ("CGC 10", "CGC", 10.0, 2.75),
        ];
        let graded_estimates: Vec<FfiGradedEstimate> = graded_defs
            .iter()
            .map(|(label, company, grade, mult)| {
                let gkey = format!("{company}:{grade:.1}");
                let real_quote = self
                    .db
                    .latest_price_quote(ItemKind::Card, &card.id, CardLanguage::Fr, card.default_finish, Some(&gkey))
                    .ok()
                    .flatten()
                    .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
                FfiGradedEstimate {
                    label: (*label).to_string(),
                    company: (*company).to_string(),
                    grade: *grade,
                    estimated_eur_cents: real_quote.unwrap_or_else(|| (base_nm as f64 * mult).round() as i64),
                }
            })
            .collect();

        let history: Vec<FfiCardPricePoint> = fr_history
            .iter()
            .filter(|q| q.source != PriceSource::CardmarketFloorNm || fr_history.len() <= 2)
            .map(|q| FfiCardPricePoint {
                date_label: q.recorded_at.format("%d/%m").to_string(),
                price_cents: self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur),
                source: q.source.as_str().to_string(),
            })
            .collect();

        let owned = self
            .db
            .list_entries_for_card(&card.id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let owned_copies = owned
            .into_iter()
            .map(|e| FfiOwnedCopy {
                entry_id: e.id,
                binder_id: e.binder_id,
                language: e.language.as_str().to_string(),
                finish: e.finish.as_str().to_string(),
                condition: e.condition.as_str().to_string(),
                graded_label: e
                    .graded
                    .map(|g| format!("{} {:.1}", g.company.as_str(), g.grade)),
                quantity: e.quantity,
                purchase_price_cents: e.purchase_price_cents,
            })
            .collect();

        let in_wishlist = self
            .db
            .is_in_wishlist(&card.id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        let sales_30d = fr_history.last().map(|q| q.sales_30d).unwrap_or(0);
        Ok(FfiCardDetail {
            card: FfiCard {
                id: card.id,
                game: card.game.as_str().to_string(),
                set_id: card.set_id,
                number: card.number,
                name_fr: card.name_fr,
                name_en: card.name_en,
                name_jp: card.name_jp,
                rarity: card.rarity,
                illustrator: card.illustrator,
                pokedex_number: card.pokedex_number,
                image_url: card.image_url,
                market_price_eur_cents: reference_eur,
                sales_30d,
            },
            in_wishlist,
            floor_eur_cents: floor_eur,
            trend_eur_cents: trend_eur,
            usd_market_cents: usd_market,
            condition_prices,
            variant_prices,
            graded_estimates,
            history,
            owned_copies,
            price_source: reference_quote.map(|q| q.source.as_str().to_string()),
            price_recorded_at_iso: reference_quote.map(|q| q.recorded_at.to_rfc3339()),
        })
    }

    pub fn toggle_wishlist(
        &self,
        card_id: String,
        language: String,
        target_price_cents: Option<i64>,
    ) -> Result<bool, FfiError> {
        let lang = CardLanguage::from_str_code(&language).unwrap_or(CardLanguage::Fr);
        self.db
            .toggle_wishlist(&card_id, lang, target_price_cents)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn list_wishlist(&self) -> Result<Vec<FfiWishlistItem>, FfiError> {
        let items = self
            .db
            .list_wishlist()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::new();
        for w in items {
            if let Ok(Some(c)) = self.db.get_card_by_id(&w.catalog_id) {
                let quote = self
                    .db
                    .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                    .ok()
                    .flatten();
                let (price_eur, sales) = match quote {
                    Some(q) => (
                        Some(self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)),
                        q.sales_30d,
                    ),
                    None => (None, 0),
                };
                out.push(FfiWishlistItem {
                    card: FfiCard {
                        id: c.id,
                        game: c.game.as_str().to_string(),
                        set_id: c.set_id,
                        number: c.number,
                        name_fr: c.name_fr,
                        name_en: c.name_en,
                        name_jp: c.name_jp,
                        rarity: c.rarity,
                        illustrator: c.illustrator,
                        pokedex_number: c.pokedex_number,
                        image_url: c.image_url,
                        market_price_eur_cents: price_eur,
                        sales_30d: sales,
                    },
                    language: w.language,
                    target_price_cents: w.target_price_cents,
                });
            }
        }
        Ok(out)
    }

    pub fn list_duplicates(&self) -> Result<Vec<FfiBinderSlot>, FfiError> {
        let dups = self
            .db
            .list_duplicate_card_ids()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::new();
        for (card_id, qty) in dups {
            if let Ok(Some(c)) = self.db.get_card_by_id(&card_id) {
                let quote = self
                    .db
                    .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                    .ok()
                    .flatten();
                let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
                out.push(FfiBinderSlot {
                    card_id: c.id,
                    number: c.number,
                    name_fr: c.name_fr,
                    rarity: c.rarity,
                    image_url: c.image_url,
                    owned_quantity: qty,
                    market_price_eur_cents: price_eur,
                });
            }
        }
        Ok(out)
    }

    pub fn get_pokedex_summary(&self) -> Result<FfiPokedexSummary, FfiError> {
        let (owned, slots) = self
            .db
            .get_pokedex_grid()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let catalog_species = slots.len() as u32;
        Ok(FfiPokedexSummary {
            owned_species: owned,
            catalog_species,
            national_total: 1025,
            slots: slots
                .into_iter()
                .map(|s| FfiPokedexSlot {
                    pokedex_number: s.pokedex_number,
                    name_fr: s.name_fr,
                    name_en: s.name_en,
                    representative_card_id: s.representative_card_id,
                    image_url: s.image_url,
                    owned_quantity: s.owned_quantity,
                    total_prints: s.total_prints,
                })
                .collect(),
        })
    }

    pub fn mark_entry_sold(
        &self,
        entry_id: String,
        sold_price_cents: i64,
        currency: String,
    ) -> Result<FfiSoldEntry, FfiError> {
        self.mark_entry_sold_with_fees(entry_id, sold_price_cents, 0, currency)
    }

    pub fn mark_entry_sold_with_fees(
        &self,
        entry_id: String,
        sold_price_cents: i64,
        fees_cents: i64,
        currency: String,
    ) -> Result<FfiSoldEntry, FfiError> {
        let cur = Currency::from_str_code(&currency).unwrap_or(Currency::Eur);
        let rec = self
            .db
            .mark_entry_sold_with_fees(&entry_id, sold_price_cents, fees_cents, cur)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiSoldEntry {
            id: rec.id,
            catalog_id: rec.catalog_id,
            display_name: rec.display_name,
            language: rec.language,
            finish: rec.finish,
            condition: rec.condition,
            quantity: rec.quantity,
            purchase_price_cents: rec.purchase_price_cents,
            sold_price_cents: rec.sold_price_cents,
            fees_cents: rec.fees_cents,
            realized_profit_cents: rec.realized_profit_cents,
            sold_at: rec.sold_at,
        })
    }

    /// Scanne une page complète de classeur 3×3 en une seule photo (hors-ligne, Rust).
    pub fn scan_binder_page(&self, image_bytes: Vec<u8>) -> Result<Vec<FfiBinderPageMatch>, FfiError> {
        let mut cache_guard = self.scan_cache.lock().map_err(|_| FfiError::Database {
            msg: "scan cache mutex poisoned".into(),
        })?;
        if cache_guard.is_none() {
            let loaded = self
                .db
                .list_all_cards(250_000)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            *cache_guard = Some(loaded);
        }
        let cards = cache_guard.as_deref().unwrap_or(&[]);
        let matches = pricedex_vision::scan_binder_page_3x3(&image_bytes, cards)
            .map_err(|e| FfiError::Vision { msg: e.to_string() })?;
        Ok(matches
            .into_iter()
            .map(|m| FfiBinderPageMatch {
                slot_index: m.slot_index,
                card_id: m.card_id,
                name_fr: m.name_fr,
                number: m.number,
                confidence: m.confidence,
            })
            .collect())
    }

    /// Liste les extensions filtrées par jeu (`pokemon`, `pokemon_jp`, `one_piece`, `lorcana`, ou `None` = tous).
    pub fn list_sets_by_game(&self, game: Option<String>) -> Result<Vec<FfiCardSet>, FfiError> {
        let sets = self
            .db
            .list_sets_filtered(game.as_deref())
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(sets
            .into_iter()
            .map(|s| FfiCardSet {
                id: s.id,
                game: s.game.as_str().to_string(),
                code: s.code,
                name_fr: s.name_fr,
                name_en: s.name_en,
                series: s.series,
                total_cards: s.total_cards,
            })
            .collect())
    }

    /// Recherche de cartes filtrée par jeu (`pokemon`, `pokemon_jp`, `one_piece`, `lorcana`, ou `None` = tous).
    pub fn search_cards_by_game(
        &self,
        query: String,
        game: Option<String>,
        limit: u32,
    ) -> Result<Vec<FfiCard>, FfiError> {
        let cards = self
            .db
            .search_cards_filtered(&query, game.as_deref(), limit.max(1) as usize)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        let mut out = Vec::with_capacity(cards.len());
        for c in cards {
            let quote = self
                .db
                .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let (price_eur, sales_30d) = match quote {
                Some(q) => (
                    Some(self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)),
                    q.sales_30d,
                ),
                None => (None, 0),
            };
            out.push(FfiCard {
                id: c.id,
                game: c.game.as_str().to_string(),
                set_id: c.set_id,
                number: c.number,
                name_fr: c.name_fr,
                name_en: c.name_en,
                name_jp: c.name_jp,
                rarity: c.rarity,
                illustrator: c.illustrator,
                pokedex_number: c.pokedex_number,
                image_url: c.image_url,
                market_price_eur_cents: price_eur,
                sales_30d,
            });
            if out.len() >= limit as usize {
                break;
            }
        }
        Ok(out)
    }

    /// Master Set d'un Pokémon (ou personnage One Piece/Lorcana) sur toutes les extensions.
    pub fn get_pokemon_master_set(&self, pokemon_name: String) -> Result<Vec<FfiBinderSlot>, FfiError> {
        let cards = self
            .db
            .list_cards_by_pokemon_name(&pokemon_name, 1000)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let entries = self
            .db
            .list_collection_entries(None)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut owned_by_card: HashMap<String, u32> = HashMap::new();
        for e in entries {
            if e.item_kind == ItemKind::Card {
                *owned_by_card.entry(e.catalog_id).or_insert(0) += e.quantity;
            }
        }
        let mut out = Vec::with_capacity(cards.len());
        for c in cards {
            let owned = owned_by_card.get(&c.id).copied().unwrap_or(0);
            let quote = self
                .db
                .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                .ok()
                .flatten();
            let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            out.push(FfiBinderSlot {
                card_id: c.id,
                number: c.number,
                name_fr: c.name_fr,
                rarity: c.rarity,
                image_url: c.image_url,
                owned_quantity: owned,
                market_price_eur_cents: price_eur,
            });
        }
        Ok(out)
    }

    /// Crée un classeur personnalisé (Master Set d'extension, d'illustrateur ou libre).
    pub fn create_custom_binder(
        &self,
        name: String,
        game: String,
        language: String,
        target_set_id: Option<String>,
    ) -> Result<String, FfiError> {
        let id = format!("binder-{}", Uuid::new_v4().simple());
        let parsed_game = TcgGame::from_str_code(&game).unwrap_or(TcgGame::Pokemon);
        let parsed_lang = CardLanguage::from_str_code(&language).unwrap_or(CardLanguage::Fr);
        let mode = if target_set_id.is_some() {
            BinderMode::MasterSet
        } else {
            BinderMode::Custom
        };
        self.db
            .upsert_binder(&Binder {
                id: id.clone(),
                name: name.trim().to_string(),
                game: parsed_game,
                language: parsed_lang,
                mode,
                target_set_id,
                target_illustrator: None,
                created_at: Utc::now(),
            })
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(id)
    }

    pub fn delete_binder(&self, binder_id: String) -> Result<(), FfiError> {
        self.db
            .delete_binder(&binder_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    /// Convertit un montant EUR (en centimes) vers la devise affichée (EUR, USD, CHF, GBP, JPY, CAD).
    pub fn convert_eur_cents(&self, amount_eur_cents: i64, to_currency: String) -> i64 {
        let target = Currency::from_str_code(&to_currency).unwrap_or(Currency::Eur);
        self.fx.convert_minor(amount_eur_cents, Currency::Eur, target)
    }

    /// Historique du portefeuille converti dans la devise choisie par l'utilisateur.
    pub fn get_portfolio_history_in_currency(
        &self,
        days: u32,
        currency: String,
    ) -> Result<Vec<FfiPortfolioPoint>, FfiError> {
        let target = Currency::from_str_code(&currency).unwrap_or(Currency::Eur);
        let pts = self
            .db
            .compute_portfolio_history(days)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(pts
            .into_iter()
            .map(|p| FfiPortfolioPoint {
                date_label: p.date_label,
                market_value_cents: self.fx.convert_minor(p.market_value_cents, Currency::Eur, target),
                invested_cents: self.fx.convert_minor(p.invested_cents, Currency::Eur, target),
            })
            .collect())
    }

    pub fn list_price_alerts(&self) -> Result<Vec<FfiPriceAlert>, FfiError> {
        let alerts = self
            .db
            .list_active_alerts()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(alerts.len());
        for a in alerts {
            let card = self.db.get_card_by_id(&a.catalog_id).ok().flatten();
            let card_name = card
                .as_ref()
                .map(|c| format!("{} ({})", c.name_fr, c.number))
                .unwrap_or_else(|| a.catalog_id.clone());
            let finish = card
                .as_ref()
                .map(|c| c.default_finish)
                .unwrap_or(CardFinish::Normal);
            let quote = self
                .db
                .latest_price_quote(ItemKind::Card, &a.catalog_id, a.language, finish, None)
                .ok()
                .flatten();
            let current_price_cents =
                quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, a.currency));
            let triggered = match (current_price_cents, a.direction) {
                (Some(cur), AlertDirection::Above) => cur >= a.threshold_cents,
                (Some(cur), AlertDirection::Below) => cur <= a.threshold_cents,
                (None, _) => false,
            };
            out.push(FfiPriceAlert {
                alert_id: a.id,
                catalog_id: a.catalog_id,
                card_name,
                language: a.language.as_str().to_string(),
                direction: a.direction.as_str().to_string(),
                threshold_cents: a.threshold_cents,
                current_price_cents,
                currency: a.currency.as_str().to_string(),
                triggered,
            });
        }
        Ok(out)
    }

    pub fn delete_price_alert(&self, alert_id: String) -> Result<bool, FfiError> {
        self.db
            .delete_price_alert(&alert_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn rename_binder(&self, binder_id: String, new_name: String) -> Result<bool, FfiError> {
        self.db
            .rename_binder(&binder_id, &new_name)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn assign_entry_to_binder(
        &self,
        entry_id: String,
        binder_id: Option<String>,
    ) -> Result<bool, FfiError> {
        self.db
            .assign_entry_to_binder(&entry_id, binder_id.as_deref())
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    pub fn get_custom_binder_grid(&self, binder_id: String) -> Result<Vec<FfiBinderSlot>, FfiError> {
        let rows = self
            .db
            .list_custom_binder_slots(&binder_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(rows.len());
        for (c, qty) in rows {
            let quote = self
                .db
                .latest_price_quote(ItemKind::Card, &c.id, CardLanguage::Fr, c.default_finish, None)
                .ok()
                .flatten();
            let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            out.push(FfiBinderSlot {
                card_id: c.id,
                number: c.number,
                name_fr: c.name_fr,
                rarity: c.rarity,
                image_url: c.image_url,
                owned_quantity: qty,
                market_price_eur_cents: price_eur,
            });
        }
        Ok(out)
    }

    pub fn get_catalog_stats(&self) -> Result<FfiCatalogStats, FfiError> {
        let (total_sets, total_cards, hashed_cards, total_sealed) = self
            .db
            .catalog_stats()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiCatalogStats {
            total_sets,
            total_cards,
            hashed_cards,
            total_sealed,
        })
    }
}

fn liquidity_label(tier: LiquidityTier) -> &'static str {
    match tier {
        LiquidityTier::High => "Très liquide",
        LiquidityTier::Medium => "Liquide",
        LiquidityTier::Low => "Peu liquide",
        LiquidityTier::Illiquid => "Rare / Illiquide",
        // Volume de ventes inconnu : les apps n'affichent pas de libellé vide.
        LiquidityTier::Unknown => "",
    }
}

fn session_to_ffi_balance(session: &TradeSession) -> FfiTradeBalance {
    let b = session.compute_balance();
    let verdict = match b.verdict {
        FairnessVerdict::Balanced => "Équilibré (±5%)",
        FairnessVerdict::FavorsMine => "À ton avantage",
        FairnessVerdict::FavorsPartner => "À l'avantage du partenaire",
    };
    FfiTradeBalance {
        session_id: session.id.clone(),
        room_code: session.room_code.clone(),
        currency: b.currency.as_str().to_string(),
        my_total_cents: b.my_total_cents,
        partner_total_cents: b.partner_total_cents,
        delta_for_me_cents: b.delta_for_me_cents,
        imbalance_percent: b.imbalance_percent,
        verdict: verdict.to_string(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_engine_end_to_end_flow() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let cards = engine.search_cards("Dracaufeu".into(), 10).unwrap();
        assert!(!cards.is_empty());

        let entry_id = engine
            .add_card_to_collection(FfiAddCardRequest {
                catalog_id: "pkmn-sv3pt5-199".into(),
                binder_id: Some("binder-default-151-fr".into()),
                language: "FR".into(),
                finish: "alt_art".into(),
                condition: "NM".into(),
                graded_company: None,
                graded_score: None,
                graded_cert: None,
                quantity: 1,
                purchase_price_cents: Some(15000),
                purchase_currency: "EUR".into(),
                notes: None,
            })
            .unwrap();
        assert!(!entry_id.is_empty());

        // 3x3 Visual Binder Grid shows owned count = 1 for Dracaufeu ex
        let grid = engine.get_binder_grid("pkmn-sv3pt5".into()).unwrap();
        let zard = grid.iter().find(|s| s.card_id == "pkmn-sv3pt5-199").unwrap();
        assert_eq!(zard.owned_quantity, 1);

        // Hybrid OCR scan identifies exact card even without image bytes
        let hybrid = engine
            .scan_card_hybrid(vec![], Some("Dracaufeu ex 199/165".to_string()), 3)
            .unwrap();
        assert_eq!(hybrid[0].card_id, "pkmn-sv3pt5-199");
        assert!(hybrid[0].matched_by_ocr);

        // Price alerts fire when market price exceeds threshold
        engine
            .create_price_alert(
                "pkmn-sv3pt5-199".into(),
                "FR".into(),
                "above".into(),
                18000,
                "EUR".into(),
            )
            .unwrap();
        let triggered = engine.check_triggered_alerts().unwrap();
        assert_eq!(triggered.len(), 1);
        assert_eq!(triggered[0].current_price_cents, 19800);

        // Cloud LWW sync roundtrip
        let sync_json = engine.export_sync_json().unwrap();
        let engine2 = PriceDexEngine::open_in_memory().unwrap();
        let merged = engine2.merge_sync_json(sync_json).unwrap();
        assert_eq!(merged, 1);

        let portfolio = engine.get_portfolio_summary("EUR".into(), None).unwrap();
        assert_eq!(portfolio.total_market_value_cents, 19800);
        assert_eq!(portfolio.unrealized_pnl_cents, 4800);

        let trade = engine.create_trade_session("EUR".into()).unwrap();
        let updated = engine
            .add_trade_item(
                trade.session_id.clone(),
                "mine".into(),
                "pkmn-sv3pt5-199".into(),
                "Dracaufeu ex".into(),
                19800,
                1,
            )
            .unwrap();
        assert_eq!(updated.my_total_cents, 19800);
        let qr = engine.get_trade_qr_uri(trade.session_id).unwrap();
        let imported = engine.import_trade_qr_uri(qr).unwrap();
        assert_eq!(imported.my_total_cents, 19800);
    }

    #[test]
    fn sealed_products_without_quote_are_flagged_as_estimates() {
        use pricedex_domain::{SealedCategory, SealedProduct};

        let engine = PriceDexEngine::open_in_memory().unwrap();
        // Produit du catalogue sans aucune cote : seule la valeur figée à l'import existe.
        engine
            .db
            .upsert_sealed_product(&SealedProduct {
                id: "sealed-test-no-quote".into(),
                game: TcgGame::Pokemon,
                set_id: None,
                name_fr: "Coffret sans cote".into(),
                name_en: "Unquoted box".into(),
                category: SealedCategory::EliteTrainerBox,
                ean_barcode: Some("0820650999999".into()),
                language: CardLanguage::Fr,
                msrp_eur_cents: Some(46_459),
            })
            .unwrap();

        let products = engine.list_sealed_products().unwrap();
        let unquoted = products
            .iter()
            .find(|p| p.id == "sealed-test-no-quote")
            .unwrap();
        assert!(unquoted.market_price_is_estimate);
        assert_eq!(unquoted.market_price_eur_cents, Some(46_459));
        let quoted = products
            .iter()
            .find(|p| p.id == "sealed-sv3pt5-etb-fr")
            .unwrap();
        assert!(!quoted.market_price_is_estimate);

        let scanned = engine
            .scan_sealed_barcode("0820650999999".into())
            .unwrap()
            .unwrap();
        assert!(scanned.market_price_is_estimate);
        let scanned = engine
            .scan_sealed_barcode("0820650556845".into())
            .unwrap()
            .unwrap();
        assert!(!scanned.market_price_is_estimate);
    }

    #[test]
    fn full_catalog_v2_ocr_accuracy_and_speed() {
        let catalog_path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../../android/app/src/main/assets/pricedex-catalog.db");
        if !catalog_path.exists() {
            return;
        }
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let merged = engine
            .merge_catalog_snapshot(catalog_path.to_string_lossy().to_string())
            .unwrap();
        assert!(merged > 50_000, "expected full catalog, got {merged}");

        // Warmup builds ScanIndex once
        let t_build = std::time::Instant::now();
        let _ = engine.scan_card_hybrid(vec![], Some("[HEADER]\nPikachu\n[FOOTER]\n58/102".into()), 3).unwrap();
        let build_ms = t_build.elapsed().as_millis();

        let cases: &[(&str, &str, &str)] = &[
            (
                "Mewtwo EX XY107 (missing metallic EX badge)",
                "[HEADER]\nBASE Mewtwo PV 170\n[FOOTER]\nIllus. 5ban Graphics XY107 ©2016 Pokémon Règle pour les Pokémon-EX",
                "pkmn-xyp-XY107",
            ),
            (
                "Dracaufeu ex 151 (printed MEW + glare slash 1991165 + typo)",
                "[HEADER]\nNIVEAU 2 Dracaufeux PV 330\n[FOOTER]\nMEW FR 1991165 ©2023 Pokémon",
                "pkmn-sv03.5-199",
            ),
            (
                "Noctali VMAX Moonbreon (glare missed VMAX in header)",
                "[HEADER]\nNoctali PV 310\n[FOOTER]\n215/203 Illus. KEIICHIRO ITO ©2021 Pokémon",
                "pkmn-swsh7-215",
            ),
            (
                "Pikachu Base Set 1999",
                "[HEADER]\nPikachu 40 PV\n[FOOTER]\nIllus. Mitsuhiro Arita ©1999 Wizards 58/102",
                "pkmn-base1-58",
            ),
            (
                "Galarian Gallery GG01/GG70 vs DB GG01/70",
                "[HEADER]\nBASE Voltorbe de Hisui PV 50\n[FOOTER]\nGG01/GG70 ©2023",
                "pkmn-swsh12.5gg-GG01",
            ),
            (
                "Japanese 151 SV2A 199/165 via Latin footer only",
                "[HEADER]\n330\n[FOOTER]\nSV2A 199/165 ©2023",
                "pkmn-jp-SV2a-199",
            ),
        ];

        for &(label, ocr, expected_id) in cases {
            let t0 = std::time::Instant::now();
            let res = engine.scan_card_hybrid(vec![], Some(ocr.to_string()), 3).unwrap();
            let elapsed_ms = t0.elapsed().as_millis();
            println!(
                "  [{elapsed_ms} ms] {label} -> top1={} ({:.0}%)",
                res.first().map(|c| c.card_id.as_str()).unwrap_or("NONE"),
                res.first().map(|c| c.confidence * 100.0).unwrap_or(0.0)
            );
            assert!(
                !res.is_empty(),
                "{label}: expected {expected_id}, got empty result"
            );
            // Starter seed has pkmn-sv3pt5-199 alongside catalog pkmn-sv03.5-199; accept either for 151 Charizard
            let ok = res[0].card_id == expected_id
                || (expected_id == "pkmn-sv03.5-199" && res[0].card_id == "pkmn-sv3pt5-199");
            assert!(
                ok,
                "{label}: expected {expected_id}, got top3={:?}",
                res.iter().map(|c| (&c.card_id, &c.name_fr, &c.number, c.confidence)).collect::<Vec<_>>()
            );
        }

        // Empty OCR + no image -> must return empty (zero false positives)
        let empty = engine.scan_card_hybrid(vec![], Some("".into()), 3).unwrap();
        assert!(empty.is_empty());
        println!("Full catalog ScanIndex build={build_ms}ms, all 6 real-world cases PASSED!");
    }
}
