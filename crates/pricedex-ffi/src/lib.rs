use std::collections::HashMap;
use std::sync::{Arc, Mutex};

use chrono::Utc;
use pricedex_db::{seed::seed_pokemon_starter_catalog, PriceDexDb};
use pricedex_domain::{
    AlertDirection, CardCondition, CardFinish, CardLanguage, CollectionEntry, Currency, GradedInfo,
    GradingCompany, ItemKind, PriceAlert, PriceQuote,
};
use pricedex_pricing::{
    compute_portfolio, estimate_grading_roi, evaluate_price_alerts, FxRates, LiquidityTier,
};
use pricedex_trade::{FairnessVerdict, TradeLineItem, TradeSession, TradeSide};
use pricedex_vision::{
    analyze_card_centering_from_bytes, compute_dhash_from_bytes, match_card_by_dhash,
    match_card_hybrid, normalize_barcode, parse_slab_qr_or_cert,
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

/// Main mobile engine object shared across Android (Kotlin) and iOS (Swift) via UniFFI.
#[derive(uniffi::Object)]
pub struct PriceDexEngine {
    db: PriceDexDb,
    fx: FxRates,
    trades: Mutex<HashMap<String, TradeSession>>,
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
        Ok(Arc::new(Self {
            db,
            fx: FxRates::default(),
            trades: Mutex::new(HashMap::new()),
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
        Ok(Arc::new(Self {
            db,
            fx: FxRates::default(),
            trades: Mutex::new(HashMap::new()),
        }))
    }

    /// Merges a bundled offline SQLite catalog snapshot (e.g., TCGdex FR/EN/JP) into the user DB.
    pub fn merge_catalog_snapshot(&self, snapshot_path: String) -> Result<u32, FfiError> {
        let count = self
            .db
            .merge_catalog_from_path(&snapshot_path)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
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
        let mut out = Vec::with_capacity(products.len());
        for p in products {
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
            let price_eur = quote
                .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            out.push(FfiSealedProduct {
                id: p.id,
                name_fr: p.name_fr,
                name_en: p.name_en,
                category: p.category.as_str().to_string(),
                ean_barcode: p.ean_barcode,
                language: p.language.as_str().to_string(),
                market_price_eur_cents: price_eur,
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
                Ok(Some(FfiSealedProduct {
                    id: p.id,
                    name_fr: p.name_fr,
                    name_en: p.name_en,
                    category: p.category.as_str().to_string(),
                    ean_barcode: p.ean_barcode,
                    language: p.language.as_str().to_string(),
                    market_price_eur_cents: quote
                        .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)),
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
        let query_hash = if image_bytes.is_empty() {
            None
        } else {
            compute_dhash_from_bytes(&image_bytes).ok()
        };
        let cards = self
            .db
            .list_all_cards(10_000)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let matches = match_card_hybrid(
            query_hash,
            ocr_text_hint.as_deref(),
            &cards,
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
}

fn liquidity_label(tier: LiquidityTier) -> &'static str {
    match tier {
        LiquidityTier::High => "Très liquide",
        LiquidityTier::Medium => "Liquide",
        LiquidityTier::Low => "Peu liquide",
        LiquidityTier::Illiquid => "Rare / Illiquide",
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
}
