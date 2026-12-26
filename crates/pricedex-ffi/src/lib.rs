use std::collections::{HashMap, HashSet};
use std::sync::{
    atomic::{AtomicBool, Ordering},
    Arc, Mutex,
};

use chrono::{Datelike, Utc};
use pricedex_db::{
    multitcg::seed_multitcg_catalog, seed::seed_pokemon_starter_catalog, PriceDexDb,
};
use pricedex_domain::{
    card_image_in, foreign_names, single_language, AlertDirection, Binder, BinderMode, Card, CardCondition, CardFinish, CardLanguage,
    CollectionEntry, Currency, GradedInfo, GradingCompany, ItemKind, PriceAlert, PriceQuote,
    PriceSource, TcgGame, PRINTED_LANGUAGES,
};
use pricedex_pricing::{
    compute_portfolio, estimate_grading_roi, evaluate_price_alerts, portfolio_history, take_new_alerts,
    value_entry,
    FxRates, LiquidityTier,
};
use pricedex_trade::{FairnessVerdict, TradeLineItem, TradeSession, TradeSide};
use pricedex_vision::{
    analyze_card_centering_from_bytes, detect_card_luma, locate_guided, rectify_card_perspective,
    slab_label_view, CardQuad, Point2f, ScanIndex, SealedIndex, SetScanMeta, VisualIndex,
};
use uuid::Uuid;

uniffi::setup_scaffolding!();

mod collection_import;
mod language_packs;
mod price_confidence;
mod scan_sealed;
mod set_logos;
mod types;
mod versions;
pub use collection_import::*;
pub use types::*;

/// Main mobile engine object shared across Android (Kotlin) and iOS (Swift) via UniFFI.
#[derive(uniffi::Object)]
pub struct PriceDexEngine {
    db: PriceDexDb,
    fx: FxRates,
    trades: Mutex<HashMap<String, TradeSession>>,
    scan_index: Mutex<Option<ScanIndex>>,
    /// Index visuel livré avec l'app, complété des cartes arrivées avec les mises à jour.
    visual: Mutex<Option<Arc<VisualIndex>>>,
    sealed: Mutex<Option<Arc<SealedIndex>>>,
    english: AtomicBool,
}

/// Teinte dominante d'une image de carte (pixels RGBA, `width` par ligne) pour le style « Vitrine ».
#[uniffi::export]
pub fn card_tone(rgba: Vec<u8>, width: u32, dark: bool) -> FfiCardTone {
    let tone = pricedex_vision::card_tone(&rgba, width as usize, dark);
    FfiCardTone { ground: tone.ground, glow: tone.glow }
}

/// Photo d'un produit scellé sans son fond blanc, recadrée au plus près (pixels RGBA, couleurs non
/// multipliées par l'opacité). Rien quand la photo n'a pas de fond blanc : elle se montre telle quelle.
#[uniffi::export]
pub fn cut_out_product(rgba: Vec<u8>, width: u32) -> Option<FfiCutOut> {
    let cut = pricedex_vision::cut_out_product(&rgba, width as usize)?;
    Some(FfiCutOut { width: cut.width as u32, height: cut.height as u32, rgba: cut.rgba })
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
            scan_index: Mutex::new(None),
            visual: Mutex::new(None),
            sealed: Mutex::new(None),
            english: AtomicBool::new(false),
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
            scan_index: Mutex::new(None),
            visual: Mutex::new(None),
            sealed: Mutex::new(None),
            english: AtomicBool::new(false),
        }))
    }

    /// Langue des noms et des libellés renvoyés par le moteur : `en`, sinon français.
    pub fn set_language(&self, language: String) {
        let english = language.trim().to_ascii_lowercase().starts_with("en");
        self.english.store(english, Ordering::Relaxed);
    }

    /// Sauvegarde légère (JSON) : ce que l'utilisateur a saisi, sans le catalogue ni les cotes.
    pub fn export_user_backup(&self) -> Result<String, FfiError> {
        self.db
            .export_user_backup()
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    /// Restaure une sauvegarde après une réinstallation, sans rien écraser. À appeler une fois le
    /// catalogue installé. Rend le nombre d'éléments restaurés.
    pub fn restore_user_backup(&self, json: String) -> Result<u32, FfiError> {
        self.db
            .restore_user_backup(&json)
            .map(|n| n as u32)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }

    /// Merges a bundled offline SQLite catalog snapshot (e.g., TCGdex FR/EN/JP) into the user DB.
    pub fn merge_catalog_snapshot(&self, snapshot_path: String) -> Result<u32, FfiError> {
        let count = self
            .db
            .merge_catalog_from_path(&snapshot_path)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        self.forget_scan_index();
        Ok(count as u32)
    }

    /// Révision de la dernière mise à jour du catalogue appliquée (`None` : catalogue d'origine).
    /// Tant que `catalog.json` annonce la même, il n'y a rien à télécharger.
    pub fn catalog_revision(&self) -> Option<String> {
        self.db.catalog_revision().ok().flatten()
    }

    /// Applique `catalog-update.json` : nouvelles extensions et cartes, corrections, doublons
    /// fusionnés. La collection suit. Rend le nombre de cartes ajoutées.
    pub fn apply_catalog_update_json(&self, json: String) -> Result<u32, FfiError> {
        let stats = self
            .db
            .apply_catalog_update_json(&json)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        self.forget_scan_index();
        Ok(stats.cards_added as u32)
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

    /// Ce que valent nos cotes face aux ventes suivantes ; `None` tant que le flux ne l'a pas mesuré.
    pub fn price_accuracy(&self) -> Option<FfiPriceAccuracy> {
        self.measured_accuracy()
    }

    /// Every card present in the collection with its current market price, so that lists of
    /// owned items do not need one `get_card_detail` call per row.
    pub fn list_owned_cards(&self) -> Result<Vec<FfiCard>, FfiError> {
        let cards = self
            .db
            .list_owned_cards()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        cards.into_iter().map(|c| self.card_with_price(c)).collect()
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
        self.to_ffi_sets(sets)
    }

    pub fn search_cards(&self, query: String, limit: u32) -> Result<Vec<FfiCard>, FfiError> {
        let cards = self
            .db
            .search_cards(&query, limit as usize)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        cards.into_iter().map(|c| self.card_with_price(c)).collect()
    }

    /// La même illustration dans une autre langue : version japonaise d'une carte française et
    /// inversement, puis coréenne et chinoises si l'utilisateur les a ajoutées. Vide si rien de sûr.
    pub fn list_card_versions(&self, card_id: String) -> Result<Vec<FfiCard>, FfiError> {
        let card = self
            .db
            .get_card_by_id(&card_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .ok_or_else(|| FfiError::InvalidArgument {
                msg: format!("carte introuvable : {card_id}"),
            })?;
        self.versions_of(&card)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .into_iter()
            .map(|c| self.card_with_price(c))
            .collect()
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
        // Langue des exemplaires de chaque carte ; `None` s'ils n'ont pas tous la même.
        let mut languages: HashMap<String, Option<CardLanguage>> = HashMap::new();
        for e in entries {
            if e.item_kind == ItemKind::Card {
                let common = languages.entry(e.catalog_id.clone()).or_insert(Some(e.language));
                *common = common.filter(|l| *l == e.language);
                *owned_map.entry(e.catalog_id).or_insert(0) += e.quantity;
            }
        }

        let printed_total = self
            .db
            .get_set(&set_id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?
            .map(|s| s.total_cards)
            .unwrap_or(0);
        let mut slots = Vec::with_capacity(cards.len());
        for c in cards {
            let rarity_tier = pricedex_domain::rarity_tier(&c.rarity, &c.number, printed_total);
            let price_eur = self
                .db
                .latest_card_quote(&c.id, c.default_finish)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?
                .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            let qty = owned_map.get(&c.id).copied().unwrap_or(0);
            let own_image = languages.get(&c.id).copied().flatten().and_then(|l| card_image_in(&c.id, l, c.image_url.as_deref()));
            let image_url = own_image.or_else(|| self.image_shown(&c.id, c.image_url));
            slots.push(FfiBinderSlot {
                card_id: c.id,
                number: c.number,
                name: self.shown(c.name_fr, &c.name_en),
                rarity: self.rarity_shown(&c.rarity),
                image_url,
                owned_quantity: qty,
                market_price_eur_cents: price_eur,
                rarity_tier,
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
            .list_latest_sealed_prices(Currency::Eur)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        // Scellé absent de Cardmarket : prix TCGplayer converti.
        let usd_map = self
            .db
            .list_latest_sealed_prices(Currency::Usd)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let mut out = Vec::with_capacity(products.len());
        for p in products {
            let quoted = quote_map.get(&p.id).copied().or_else(|| {
                usd_map
                    .get(&p.id)
                    .map(|usd| self.fx.convert_minor(*usd, Currency::Usd, Currency::Eur))
            });
            out.push(self.shown_sealed(p, quoted));
        }
        Ok(out)
    }

    /// Repère une carte sur une image de l'aperçu (plan Y d'une image YUV), pour dessiner son
    /// contour à l'écran et déclencher la photo quand elle ne bouge plus. Rapide (≈ 20 ms) :
    /// à appeler sur une image réduite (≈ 960 px de côté long).
    pub fn detect_card_in_frame(
        &self,
        width: u32,
        height: u32,
        row_stride: u32,
        luma: Vec<u8>,
        rotation_degrees: u32,
    ) -> Option<FfiFrameDetection> {
        let d = detect_card_luma(width, height, row_stride, &luma, rotation_degrees)?;
        let (fw, fh) = if rotation_degrees % 180 == 90 { (height, width) } else { (width, height) };
        Some(FfiFrameDetection {
            quad: to_ffi_quad(&d.quad),
            frame_width: fw,
            frame_height: fh,
            confidence: d.confidence,
        })
    }

    /// Analyse une photo (JPEG/PNG, déjà à l'endroit) : repère la carte, même en pochette, dans un
    /// toploader ou tête en bas, en cherchant le cadrage qui ressemble le plus à une carte connue,
    /// puis la redresse. La carte est rendue à la définition de la photo, pour bien lire le texte.
    ///
    /// `measure_edges` : pré-gradation d'une carte nue, redressée sur son bord physique, dont
    /// dépend la mesure du centrage, plutôt que sur le cadrage qui la reconnaît le mieux.
    pub fn locate_card_in_photo(&self, image_bytes: Vec<u8>, measure_edges: bool) -> Result<FfiLocatedCard, FfiError> {
        let img = image::load_from_memory(&image_bytes).map_err(|e| FfiError::Vision { msg: e.to_string() })?;
        let located = locate_guided(&img, &*self.visual_index()?);
        let quad = if measure_edges { &located.edge } else { &located.quad };
        let (width, height) = straight_card_size(quad);
        let card = rectify_card_perspective(&img, quad, width, height);
        let label = if measure_edges { None } else { slab_label_view(&img, quad) };
        Ok(FfiLocatedCard {
            card_jpeg: jpeg_of(&card)?,
            label_jpeg: label.map(|l| jpeg_of(&l)).transpose()?,
            quad: to_ffi_quad(quad),
            detected: located.detected,
            confidence: located.confidence,
            visual_signature: located.signature,
        })
    }

    /// Identifie une carte à partir de l'empreinte visuelle de `locate_card_in_photo` (liste vide :
    /// texte seul) et du texte lu sur la carte redressée (zones `[HEADER]`, `[FOOTER]`, `[BODY]`
    /// acceptées). Avec une empreinte, `confidence` est une vraie probabilité : 0,9 veut dire
    /// « juste neuf fois sur dix ». Rien n'est proposé quand aucune carte connue ne colle.
    pub fn identify_card(
        &self,
        visual_signature: Vec<f32>,
        ocr_text_hint: Option<String>,
        top_k: u32,
    ) -> Result<Vec<FfiScanCandidate>, FfiError> {
        let text = ocr_text_hint.as_deref();
        self.with_scan_index(|index, visual| match (visual_signature.is_empty(), text) {
            (false, _) => index.match_photo(&visual.similarities(&visual_signature), text, top_k as usize),
            (true, Some(t)) => index.match_text(t, top_k as usize),
            (true, None) => Vec::new(),
        })
        .map(|m| self.to_ffi_candidates(m))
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
            verdict: if self.english() { english_roi_verdict(&roi) } else { roi.verdict },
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
        Ok(hits.into_iter().map(|h| self.to_ffi_alert(h)).collect())
    }

    /// Alertes franchies depuis le dernier appel, à notifier : une seule fois par franchissement.
    /// L'alerte se réarme quand le prix repasse de l'autre côté du seuil.
    pub fn take_new_alerts(&self) -> Result<Vec<FfiTriggeredAlert>, FfiError> {
        let hits = take_new_alerts(&self.db, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(hits.into_iter().map(|h| self.to_ffi_alert(h)).collect())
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
        let owned = self.db.list_owned_cards().map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let pictures: HashMap<String, String> = owned.into_iter().filter_map(|c| Some((c.id, c.image_url?))).collect();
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
                    item_kind: e.item_kind.as_str().to_string(),
                    quantity: e.quantity,
                    unit_market_value_cents: e.unit_market_value_cents,
                    total_market_value_cents: e.total_market_value_cents,
                    unrealized_pnl_cents: e.unrealized_pnl_cents,
                    liquidity_label: liquidity_label(e.liquidity_tier, self.english()).to_string(),
                    liquidity_score: e.liquidity_score,
                    added_at_unix: e.added_at_unix,
                    graded_label: e.graded_label,
                    other_version: e.other_version,
                    image_url: card_image_in(&e.catalog_id, e.language, pictures.get(&e.catalog_id).map(String::as_str)),
                    catalog_id: e.catalog_id,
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
        let balance = session_to_ffi_balance(&session, self.english());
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
        // Finition du catalogue (holo, alt art, secrète…) : une carte reçue entre dans la
        // collection telle qu'elle est, avec sa cote, et non comme une « normale ».
        let (item_kind, finish) = match self.db.get_card_by_id(&catalog_id) {
            Ok(Some(card)) => (ItemKind::Card, card.default_finish),
            _ => match self.db.get_sealed_product(&catalog_id) {
                Ok(Some(_)) => (ItemKind::Sealed, CardFinish::Normal),
                _ => (ItemKind::Card, CardFinish::Normal),
            },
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
                item_kind,
                catalog_id,
                display_name,
                language: CardLanguage::Fr,
                finish,
                condition: CardCondition::NM,
                graded: None,
                quantity: quantity.max(1),
                unit_value_cents,
            })
            .map_err(|e| FfiError::Trade { msg: e.to_string() })?;
        Ok(session_to_ffi_balance(session, self.english()))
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

    /// Les cartes posées sur la table, des deux côtés, avec leur image.
    pub fn list_trade_items(&self, session_id: String) -> Result<Vec<FfiTradeItem>, FfiError> {
        let items: Vec<TradeLineItem> = {
            let guard = self.trades.lock().map_err(|_| FfiError::Trade {
                msg: "trade lock poisoned".into(),
            })?;
            let session = guard.get(&session_id).ok_or_else(|| FfiError::Trade {
                msg: format!("trade session not found: {session_id}"),
            })?;
            session.items.clone()
        };
        Ok(items
            .into_iter()
            .map(|item| {
                let image_url = if item.item_kind == ItemKind::Card {
                    self.db
                        .get_card_by_id(&item.catalog_id)
                        .ok()
                        .flatten()
                        .and_then(|c| c.image_url)
                } else {
                    None
                };
                FfiTradeItem {
                    item_id: item.id,
                    side: match item.side {
                        TradeSide::Mine => "mine".into(),
                        TradeSide::Partner => "partner".into(),
                    },
                    catalog_id: item.catalog_id,
                    display_name: item.display_name,
                    image_url,
                    unit_value_cents: item.unit_value_cents,
                    quantity: item.quantity,
                }
            })
            .collect())
    }

    /// Retire une carte de la table.
    pub fn remove_trade_item(&self, session_id: String, item_id: String) -> Result<FfiTradeBalance, FfiError> {
        let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        let session = guard.get_mut(&session_id).ok_or_else(|| FfiError::Trade {
            msg: format!("trade session not found: {session_id}"),
        })?;
        session
            .remove_item(&item_id)
            .map_err(|e| FfiError::Trade { msg: e.to_string() })?;
        Ok(session_to_ffi_balance(session, self.english()))
    }

    /// Importe la table scannée sur le téléphone de l'autre, vue de mon côté : ce qu'il donne,
    /// je le reçois.
    pub fn import_trade_qr_uri(&self, qr_uri: String) -> Result<FfiTradeBalance, FfiError> {
        let session = TradeSession::from_qr_uri(&qr_uri)
            .map_err(|e| FfiError::Trade { msg: e.to_string() })?
            .mirrored();
        let balance = session_to_ffi_balance(&session, self.english());
        let mut guard = self.trades.lock().map_err(|_| FfiError::Trade {
            msg: "trade lock poisoned".into(),
        })?;
        guard.insert(session.id.clone(), session);
        Ok(balance)
    }

    /// Valide l'échange : transfère les cartes dans la collection et enregistre dans le journal.
    pub fn complete_trade_session(&self, session_id: String) -> Result<FfiTradeRecord, FfiError> {
        let (room_code, currency, my_total, partner_total, my_items, partner_items) = {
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
                session.currency,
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
                    // Valeur retenue dans l'échange, dans la devise de la session ; sans
                    // valeur (carte sans cote), aucun prix d'achat n'est inventé.
                    purchase_price_cents: Some(item.unit_value_cents).filter(|v| *v > 0),
                    purchase_currency: currency,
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
            .record_trade_history(
                &room_code,
                my_total,
                partner_total,
                &my_summary,
                &partner_summary,
                currency.as_str(),
            )
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(FfiTradeRecord {
            id: rec.id,
            room_code: rec.room_code,
            my_total_cents: rec.my_total_cents,
            partner_total_cents: rec.partner_total_cents,
            my_summary: rec.my_summary,
            partner_summary: rec.partner_summary,
            completed_at: rec.completed_at,
            currency: rec.currency,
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
                currency: r.currency,
            })
            .collect())
    }

    /// Courbe historique réelle du portefeuille (Valeur marché vs Capital investi).
    pub fn get_portfolio_history(&self, days: u32) -> Result<Vec<FfiPortfolioPoint>, FfiError> {
        let pts = portfolio_history(&self.db, days, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(pts
            .into_iter()
            .map(|p| FfiPortfolioPoint {
                date_label: p.date_label,
                epoch_day: p.epoch_day,
                market_value_cents: p.market_value_cents,
                invested_cents: p.invested_cents,
            })
            .collect())
    }

    /// Mini-courbe et variation de chaque carte brute et scellé de la collection, sur `days`
    /// jours au plus. Rien n'est inventé : un objet sans deux relevés à des jours différents
    /// n'a pas de variation.
    pub fn owned_price_changes(&self, days: u32) -> Result<Vec<FfiPriceChange>, FfiError> {
        let series = self
            .db
            .owned_price_series(days)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(series
            .into_iter()
            .map(|s| {
                let change = s.change();
                FfiPriceChange {
                    item_kind: s.item_kind.as_str().to_string(),
                    catalog_id: s.catalog_id,
                    delta_percent: change.map(|(percent, _)| percent),
                    span_days: change.map_or(0, |(_, span)| span),
                    points: s.days.into_iter().map(|(_, cents)| cents).collect(),
                }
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
                    name: self.shown(m.name_fr, &m.name_en),
                    number: m.number,
                    image_url: self.image_shown(&m.card_id, m.image_url),
                    card_id: m.card_id,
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
            .find(|q| q.source.is_cardmarket_reference());
        let floor_eur = floor_quote.map(|q| {
            self.fx
                .convert_minor(q.price_cents, q.currency, Currency::Eur)
        });
        let trend_eur = trend_quote.map(|q| {
            self.fx
                .convert_minor(q.price_cents, q.currency, Currency::Eur)
        });
        let usd_market = en_latest
            .as_ref()
            .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Usd));
        // Sans cote Cardmarket, le prix du marché américain converti en euros : le même que dans les
        // listes et dans la valeur de la collection.
        let reference_quote = trend_quote.or(floor_quote).or(en_latest.as_ref());
        let reference_eur = trend_eur.or(floor_eur).or(en_latest
            .as_ref()
            .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)));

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

        // Versions : celle du catalogue porte la cote de la carte ; les autres ont la leur, Cardmarket
        // pour la reverse, sinon le marché américain.
        let mut finish_quotes = self
            .db
            .finish_quotes(ItemKind::Card, &card.id, CardLanguage::Fr)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        finish_quotes.extend(
            self.db
                .finish_quotes(ItemKind::Card, &card.id, CardLanguage::En)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?,
        );
        let printed = self.db.market_refs(&card.id).unwrap_or_default().versions;
        let mut finishes = printed.unwrap_or_else(|| usual_versions(&card));
        finishes.extend(finish_quotes.iter().map(|q| q.finish));
        finishes.push(card.default_finish);
        finishes.sort_unstable();
        finishes.dedup();
        let variant_prices: Vec<FfiVariantPrice> = finishes
            .into_iter()
            .map(|finish| {
                let (price_cents, currency) = if finish == card.default_finish {
                    (reference_eur, reference_quote.map(|q| q.currency))
                } else {
                    let quote = finish_quotes.iter().find(|q| q.finish == finish);
                    let eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
                    (eur, quote.map(|q| q.currency))
                };
                FfiVariantPrice {
                    finish: finish.as_str().to_string(),
                    label: finish_label(finish, self.english()).to_string(),
                    price_cents,
                    us_market: currency == Some(Currency::Usd),
                }
            })
            .collect();

        // Même coefficient que la valeur d'un exemplaire gradé dans la collection.
        let graded_defs = [
            ("PSA 9", GradingCompany::Psa, 9.0f32),
            ("PSA 10", GradingCompany::Psa, 10.0),
            ("PCA 9.5", GradingCompany::Pca, 9.5),
            ("BGS 9.5", GradingCompany::Bgs, 9.5),
            ("CGC 10", GradingCompany::Cgc, 10.0),
        ];
        // Ni cote gradée ni cote brute : aucun prix, plutôt que 0 €.
        let graded_estimates: Vec<FfiGradedEstimate> = graded_defs
            .iter()
            .filter_map(|(label, company, grade)| {
                let company_code = company.as_str();
                let mult = pricedex_domain::graded_value_multiplier(*company, *grade);
                let gkey = format!("{company_code}:{grade:.1}");
                let real_quote = self
                    .db
                    .latest_price_quote(ItemKind::Card, &card.id, CardLanguage::Fr, card.default_finish, Some(&gkey))
                    .ok()
                    .flatten()
                    .map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
                let estimate = (base_nm > 0).then(|| (base_nm as f64 * mult).round() as i64);
                Some(FfiGradedEstimate {
                    label: (*label).to_string(),
                    company: company_code.to_string(),
                    grade: *grade,
                    estimated_eur_cents: real_quote.or(estimate)?,
                    is_estimate: real_quote.is_none(),
                })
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
            .map(|e| {
                // Même calcul que l'accueil : la valeur d'un exemplaire tient compte de son état ou de sa note.
                let valued = value_entry(&self.db, &e, Currency::Eur, &self.fx)
                    .map_err(|e| FfiError::Database { msg: e.to_string() })?;
                let value_cents =
                    Some(valued.total_market_value_cents).filter(|cents| *cents > 0);
                Ok(FfiOwnedCopy {
                    entry_id: e.id,
                    binder_id: e.binder_id,
                    language: e.language.as_str().to_string(),
                    finish: e.finish.as_str().to_string(),
                    finish_label: finish_label(e.finish, self.english()).to_string(),
                    condition: e.condition.as_str().to_string(),
                    graded_label: valued.graded_label,
                    quantity: e.quantity,
                    purchase_price_cents: e.purchase_price_cents,
                    value_cents,
                    gain_cents: value_cents.and(valued.unrealized_pnl_cents),
                })
            })
            .collect::<Result<Vec<_>, FfiError>>()?;

        let in_wishlist = self
            .db
            .is_in_wishlist(&card.id)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;

        let no_price_reason = if reference_eur.is_some() {
            None
        } else {
            let set = self
                .db
                .get_set(&card.set_id)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let pocket = set.is_some_and(|s| s.series.contains("Pocket"));
            // Aucune de nos sources ne cote ces deux langues.
            let own_language = matches!(single_language(&card.id), Some(CardLanguage::Kr | CardLanguage::Tw));
            Some(if pocket { "pocket" } else if own_language { "language" } else { "unknown" })
        };
        // Un repère, jamais compté dans les totaux.
        let japanese_reference = match no_price_reason {
            Some("language") => self
                .db
                .japanese_twin(&card.id)
                .and_then(|id| id.map_or(Ok(None), |id| self.db.get_card_by_id(&id)))
                .map_err(|e| FfiError::Database { msg: e.to_string() })?
                .map(|twin| self.card_with_price(twin))
                .transpose()?,
            _ => None,
        };

        let catalog_image = card.image_url;
        let image_url = self.image_shown(&card.id, catalog_image.clone());
        let printed: Vec<FfiPrintedCard> = PRINTED_LANGUAGES
            .into_iter()
            .filter_map(|language| {
                let name = match language {
                    CardLanguage::Fr => card.name_fr.clone(),
                    _ => foreign_names(&card.name_en)
                        .find(|(l, _)| *l == language)
                        .map_or_else(|| card.name_en.clone(), |(_, name)| name.to_string()),
                };
                let image_url = card_image_in(&card.id, language, catalog_image.as_deref())?;
                Some(FfiPrintedCard { language: language.as_str().to_string(), name, image_url })
            })
            .collect();
        let owned_language = owned_copies.first().map(|c| c.language.clone());
        let shown_language = owned_language
            .filter(|l| owned_copies.iter().all(|c| c.language == *l) && printed.iter().any(|p| p.language == *l))
            .or_else(|| printed.iter().find(|p| Some(&p.image_url) == image_url.as_ref()).map(|p| p.language.clone()));

        let sales_30d = fr_history.last().map(|q| q.sales_30d).unwrap_or(0);
        let price_confidence = self.price_confidence(&card.id, reference_quote.map(|q| q.recorded_at));
        Ok(FfiCardDetail {
            card: FfiCard {
                id: card.id,
                game: card.game.as_str().to_string(),
                set_id: card.set_id,
                number: card.number,
                name: self.shown(card.name_fr, &card.name_en),
                name_en: card.name_en,
                name_jp: card.name_jp,
                rarity: self.rarity_shown(&card.rarity),
                illustrator: card.illustrator,
                pokedex_number: card.pokedex_number,
                image_url,
                market_price_eur_cents: reference_eur,
                sales_30d,
                price_confidence,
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
            default_finish: card.default_finish.as_str().to_string(),
            no_price_reason: no_price_reason.map(str::to_string),
            printed,
            shown_language,
            japanese_reference,
        })
    }

    /// Chemin du fichier d'historique d'un produit sur la branche `price-feed`
    /// (`history/pkmn-sv03.5.json`), à télécharger pour [`Self::get_price_chart`].
    pub fn price_history_path(&self, item_kind: String, catalog_id: String) -> String {
        format!("history/{}.json", self.history_bucket(&item_kind, &catalog_id))
    }

    /// Même chose pour les prix américains, un par semaine depuis février 2024 (`us/pkmn-sv03.5.json`).
    pub fn us_history_path(&self, item_kind: String, catalog_id: String) -> String {
        format!("us/{}.json", self.history_bucket(&item_kind, &catalog_id))
    }

    /// Courbe de prix d'une carte ou d'un scellé : la cote de chaque jour (ligne) et la moyenne
    /// des ventes réelles du jour (points), depuis l'historique publié chaque jour
    /// (`history_json`, facultatif) complété des cotes enregistrées sur le téléphone. Les prix
    /// américains (`us_history_json`, facultatif) restent à part : ce n'est pas le même marché.
    pub fn get_price_chart(
        &self,
        item_kind: String,
        catalog_id: String,
        history_json: Option<String>,
        us_history_json: Option<String>,
    ) -> Result<FfiPriceChart, FfiError> {
        use std::collections::BTreeMap;
        let kind = ItemKind::from_str_code(&item_kind).unwrap_or(ItemKind::Card);
        let db_err = |e: pricedex_db::DbError| FfiError::Database { msg: e.to_string() };
        let fr = self
            .db
            .price_history(kind, &catalog_id, CardLanguage::Fr, None)
            .map_err(db_err)?;
        let en = self
            .db
            .price_history(kind, &catalog_id, CardLanguage::En, None)
            .map_err(db_err)?;
        let published = |json: &Option<String>| {
            json.as_deref()
                .and_then(|j| serde_json::from_str::<pricedex_db::market::HistoryFile>(j).ok())
                .map(|h| h.points(&catalog_id))
                .unwrap_or_default()
        };
        let remote = published(&history_json);
        let eur = |q: &PriceQuote| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur);

        #[derive(Default, Clone, Copy)]
        struct Day {
            price: Option<i64>,
            sales: Option<i64>,
            estimated: bool,
        }
        let mut days: BTreeMap<chrono::NaiveDate, Day> = BTreeMap::new();
        let mut current: Option<&PriceQuote> = None;
        let mut low: Option<&PriceQuote> = None;
        for q in &fr {
            let day = days.entry(q.recorded_at.date_naive()).or_default();
            match q.source {
                PriceSource::CardmarketTrend | PriceSource::CardmarketEstimate => {
                    day.price = Some(eur(q));
                    day.estimated = q.source == PriceSource::CardmarketEstimate;
                    current = Some(q);
                }
                PriceSource::CardmarketAverage if day.price.is_none() => {
                    day.price = Some(eur(q));
                    day.estimated = true;
                }
                PriceSource::CardmarketFloorNm => low = Some(q),
                _ => {}
            }
        }
        // L'historique publié fait foi pour les jours qu'il couvre.
        for p in &remote {
            let day = days.entry(p.day).or_default();
            if let Some(t) = p.trend_cents {
                // Même valeur que l'estimation relevée par le téléphone : reste une estimation.
                day.estimated &= day.price == Some(t);
                day.price = Some(t);
            }
            if p.sales_cents.is_some() {
                day.sales = p.sales_cents;
            }
        }
        days.retain(|_, d| d.price.is_some() || d.sales.is_some());

        let usd_latest = en
            .iter()
            .rev()
            .find(|q| q.source == PriceSource::TcgPlayerMarket);
        let mut source = if current.is_some() || !days.is_empty() {
            "cardmarket"
        } else {
            "none"
        };
        // Prix américains : archives, relevés du téléphone et historique publié.
        let mut us_days: BTreeMap<chrono::NaiveDate, Day> = BTreeMap::new();
        for q in en.iter().filter(|q| q.source == PriceSource::TcgPlayerMarket) {
            us_days.entry(q.recorded_at.date_naive()).or_default().price = Some(eur(q));
        }
        for p in published(&us_history_json).iter().chain(&remote) {
            if let Some(u) = p.usd_cents {
                us_days.entry(p.day).or_default().price =
                    Some(self.fx.convert_minor(u, Currency::Usd, Currency::Eur));
            }
        }
        // Sans cote Cardmarket, ils font la courbe.
        if source == "none" && !us_days.is_empty() {
            days = std::mem::take(&mut us_days);
            source = "tcgplayer";
        }

        let epoch = chrono::NaiveDate::from_ymd_opt(1970, 1, 1).expect("date valide");
        let chart_points = |days: &BTreeMap<chrono::NaiveDate, Day>| -> Vec<FfiChartPoint> {
            days.iter()
                .map(|(d, v)| FfiChartPoint {
                    day: d.format("%Y-%m-%d").to_string(),
                    epoch_day: (*d - epoch).num_days(),
                    price_cents: v.price,
                    sales_cents: v.sales,
                    estimated: v.estimated,
                })
                .collect()
        };
        let points = chart_points(&days);

        let mut current_cents = match source {
            "cardmarket" => current.map(eur),
            "tcgplayer" => usd_latest.map(eur),
            _ => None,
        }
        .or_else(|| points.iter().rev().find_map(|p| p.price_cents));
        let recorded_at_iso = match source {
            "cardmarket" => current.map(|q| q.recorded_at.to_rfc3339()),
            "tcgplayer" => usd_latest.map(|q| q.recorded_at.to_rfc3339()),
            _ => None,
        };
        if current_cents.is_none() && kind == ItemKind::Sealed {
            current_cents = self
                .db
                .get_sealed_product(&catalog_id)
                .map_err(db_err)?
                .and_then(|p| p.catalog_value_cents());
            if current_cents.is_some() {
                source = "catalog";
            }
        }
        Ok(FfiPriceChart {
            points,
            current_cents,
            low_cents: low.map(eur),
            usd_market_eur_cents: usd_latest.map(eur).filter(|_| source == "cardmarket"),
            source: source.to_string(),
            recorded_at_iso,
            us_points: chart_points(&us_days),
        })
    }

    /// Liens vers la fiche du produit sur Cardmarket (exacte quand on la connaît) et TCGplayer.
    pub fn market_links(&self, item_kind: String, catalog_id: String) -> FfiMarketLinks {
        use pricedex_db::market::{cardmarket_link, sealed_tcgplayer_id, tcgplayer_link};
        let kind = ItemKind::from_str_code(&item_kind).unwrap_or(ItemKind::Card);
        let refs = self.db.market_refs(&catalog_id).unwrap_or_default();
        let (game, name_en) = match kind {
            ItemKind::Card => self
                .db
                .get_card_by_id(&catalog_id)
                .ok()
                .flatten()
                .map(|c| (c.game, c.name_en)),
            ItemKind::Sealed => self
                .db
                .get_sealed_product(&catalog_id)
                .ok()
                .flatten()
                .map(|p| (p.game, p.name_en.replace("(JP)", "").trim().to_string())),
        }
        .unwrap_or((TcgGame::Pokemon, String::new()));
        let cm = cardmarket_link(game, &refs, &name_en);
        let tcgplayer_id = refs.tcgplayer_product_id.or(match kind {
            ItemKind::Sealed => sealed_tcgplayer_id(&catalog_id),
            ItemKind::Card => None,
        });
        FfiMarketLinks {
            cardmarket_url: cm.url,
            // Une carte sans fiche exacte s'ouvre sur une recherche par son nom.
            cardmarket_exact: cm.exact && (kind == ItemKind::Sealed || refs.cardmarket_path.is_some()),
            tcgplayer_url: tcgplayer_id.map(tcgplayer_link),
        }
    }

    /// Tendances du marché (`trends.json` publié chaque jour), avec nom et image de chaque produit.
    pub fn parse_trends(&self, json: String) -> Result<Vec<FfiTrendGroup>, FfiError> {
        let file: pricedex_db::market::TrendsFile =
            serde_json::from_str(&json).map_err(|e| FfiError::InvalidArgument {
                msg: format!("tendances illisibles : {e}"),
            })?;
        let mut set_names: HashMap<String, String> = HashMap::new();
        let mut resolve = |t: &pricedex_db::market::TrendItem| -> Option<FfiTrendItem> {
            let from_history = t.basis == pricedex_db::market::TrendBasis::History;
            if let Ok(Some(c)) = self.db.get_card_by_id(&t.catalog_id) {
                let set_name = match set_names.get(&c.set_id) {
                    Some(n) => n.clone(),
                    None => {
                        let n = self
                            .db
                            .get_set(&c.set_id)
                            .ok()
                            .flatten()
                            .map(|s| self.shown(s.name_fr, &s.name_en))
                            .unwrap_or_default();
                        set_names.insert(c.set_id.clone(), n.clone());
                        n
                    }
                };
                return Some(FfiTrendItem {
                    item_kind: "card".into(),
                    image_url: self.image_shown(&c.id, c.image_url),
                    catalog_id: c.id,
                    name: self.shown(c.name_fr, &c.name_en),
                    subtitle: [set_name, c.number]
                        .into_iter()
                        .filter(|s| !s.is_empty())
                        .collect::<Vec<_>>()
                        .join(" · "),
                    sealed_category: None,
                    from_cents: t.from,
                    to_cents: t.to,
                    delta_percent: t.pct,
                    from_history,
                });
            }
            let p = self.db.get_sealed_product(&t.catalog_id).ok().flatten()?;
            Some(FfiTrendItem {
                item_kind: "sealed".into(),
                name: self.sealed_name(&p),
                catalog_id: p.id,
                subtitle: String::new(),
                image_url: None,
                sealed_category: Some(p.category.as_str().to_string()),
                from_cents: t.from,
                to_cents: t.to,
                delta_percent: t.pct,
                from_history,
            })
        };
        Ok(file
            .groups
            .iter()
            .map(|g| FfiTrendGroup {
                family: g.family.as_str().to_string(),
                window_days: g.window_days,
                risers: g.risers.iter().filter_map(&mut resolve).collect(),
                fallers: g.fallers.iter().filter_map(&mut resolve).collect(),
            })
            .collect())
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
                out.push(FfiWishlistItem {
                    card: self.card_with_price(c)?,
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
        let totals = self.set_totals();
        let mut out = Vec::new();
        for (card_id, qty) in dups {
            if let Ok(Some(c)) = self.db.get_card_by_id(&card_id) {
                let quote = self
                    .db
                    .latest_card_quote(&c.id, c.default_finish)
                    .ok()
                    .flatten();
                let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
                out.push(FfiBinderSlot {
                    rarity_tier: self.rarity_tier_of(&c, &totals),
                    image_url: self.image_shown(&c.id, c.image_url),
                    card_id: c.id,
                    number: c.number,
                    name: self.shown(c.name_fr, &c.name_en),
                    rarity: self.rarity_shown(&c.rarity),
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
                    name: self.shown(s.name_fr, &s.name_en),
                    name_en: s.name_en,
                    image_url: self.image_shown(&s.representative_card_id, s.image_url),
                    representative_card_id: s.representative_card_id,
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
        let page = image::load_from_memory(&image_bytes).map_err(|e| FfiError::Vision { msg: e.to_string() })?;
        let matches = self
            .with_scan_index(|index, visual| pricedex_vision::scan_binder_page_3x3(&page, visual, index))?
            .map_err(|e| FfiError::Vision { msg: e.to_string() })?;
        Ok(matches
            .into_iter()
            .map(|m| FfiBinderPageMatch {
                slot_index: m.slot_index,
                name: self.shown_by_id(&m.card_id, m.name_fr),
                card_id: m.card_id,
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
        self.to_ffi_sets(sets)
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

        cards.into_iter().map(|c| self.card_with_price(c)).collect()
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
        let totals = self.set_totals();
        let mut out = Vec::with_capacity(cards.len());
        for c in cards {
            let owned = owned_by_card.get(&c.id).copied().unwrap_or(0);
            let quote = self
                .db
                .latest_card_quote(&c.id, c.default_finish)
                .ok()
                .flatten();
            let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            out.push(FfiBinderSlot {
                rarity_tier: self.rarity_tier_of(&c, &totals),
                image_url: self.image_shown(&c.id, c.image_url),
                card_id: c.id,
                number: c.number,
                name: self.shown(c.name_fr, &c.name_en),
                rarity: self.rarity_shown(&c.rarity),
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
        let pts = portfolio_history(&self.db, days, &self.fx)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(pts
            .into_iter()
            .map(|p| FfiPortfolioPoint {
                date_label: p.date_label,
                epoch_day: p.epoch_day,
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
                .map(|c| format!("{} ({})", self.shown(c.name_fr.clone(), &c.name_en), c.number))
                .unwrap_or_else(|| a.catalog_id.clone());
            let finish = card
                .as_ref()
                .map(|c| c.default_finish)
                .unwrap_or(CardFinish::Normal);
            let quote = self
                .db
                .latest_shown_quote(ItemKind::Card, &a.catalog_id, a.language, finish)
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
        let totals = self.set_totals();
        let mut out = Vec::with_capacity(rows.len());
        for (c, qty) in rows {
            let quote = self
                .db
                .latest_card_quote(&c.id, c.default_finish)
                .ok()
                .flatten();
            let price_eur = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
            out.push(FfiBinderSlot {
                rarity_tier: self.rarity_tier_of(&c, &totals),
                image_url: self.image_shown(&c.id, c.image_url),
                card_id: c.id,
                number: c.number,
                name: self.shown(c.name_fr, &c.name_en),
                rarity: self.rarity_shown(&c.rarity),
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

fn liquidity_label(tier: LiquidityTier, english: bool) -> &'static str {
    match tier {
        LiquidityTier::High if english => "Sells very fast",
        LiquidityTier::High => "Très liquide",
        LiquidityTier::Medium if english => "Sells easily",
        LiquidityTier::Medium => "Liquide",
        LiquidityTier::Low if english => "Sells slowly",
        LiquidityTier::Low => "Peu liquide",
        LiquidityTier::Illiquid if english => "Rare / hard to sell",
        LiquidityTier::Illiquid => "Rare / Illiquide",
        // Volume de ventes inconnu : les apps n'affichent pas de libellé vide.
        LiquidityTier::Unknown => "",
    }
}

fn session_to_ffi_balance(session: &TradeSession, english: bool) -> FfiTradeBalance {
    let b = session.compute_balance();
    let verdict = match b.verdict {
        FairnessVerdict::Balanced if english => "Balanced (±5%)",
        FairnessVerdict::Balanced => "Équilibré (±5%)",
        FairnessVerdict::FavorsMine if english => "In your favour",
        FairnessVerdict::FavorsMine => "À ton avantage",
        FairnessVerdict::FavorsPartner if english => "In your partner's favour",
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

/// Même conclusion que `GradingRoiEstimate::verdict`, en anglais.
fn english_roi_verdict(roi: &pricedex_pricing::GradingRoiEstimate) -> String {
    let eur = |cents: i64| cents as f64 / 100.0;
    let company = roi.company.as_str();
    if roi.raw_value_cents <= 0 {
        "No price for this card: no way to tell whether grading would pay off.".into()
    } else if roi.recommended {
        format!("Worth it: expected net gain of €{:.2} with {company}", eur(roi.expected_value_cents))
    } else if roi.net_profit_if_10_cents > 0 {
        format!(
            "Risky: only pays off with a {company} 10 (+€{:.2}), likely loss with a 9 (€{:.2})",
            eur(roi.net_profit_if_10_cents),
            eur(roi.net_profit_if_9_cents)
        )
    } else {
        "Not worth grading: better to keep or sell the card raw.".into()
    }
}

/// Extensions Wizards imprimées aussi en 1re édition.
const FIRST_EDITION_SETS: [&str; 10] =
    ["base1", "base2", "base3", "base5", "gym1", "gym2", "neo1", "neo2", "neo3", "neo4"];

/// Versions probables d'une carte tant que le flux n'a pas donné la liste exacte.
fn usual_versions(card: &Card) -> Vec<CardFinish> {
    let Some(set) = card.set_id.strip_prefix("pkmn-").filter(|s| !s.starts_with("jp-")) else {
        return Vec::new();
    };
    if FIRST_EDITION_SETS.contains(&set) {
        vec![CardFinish::FirstEdition]
    } else if matches!(card.default_finish, CardFinish::Normal | CardFinish::Holo) {
        vec![CardFinish::ReverseHolo]
    } else {
        Vec::new()
    }
}

/// Libellé d'une finition pour la fiche carte.
fn finish_label(finish: CardFinish, english: bool) -> &'static str {
    match finish {
        CardFinish::AltArt if english => "Alt. art",
        CardFinish::SecretRare if english => "Secret rare",
        CardFinish::FirstEdition if english => "1st edition",
        CardFinish::StampedPromo if english => "Stamped promo",
        CardFinish::EnergySymbol if english => "Energy symbol",
        CardFinish::FriendBall if english => "Friend Ball",
        CardFinish::QuickBall if english => "Quick Ball",
        CardFinish::DuskBall if english => "Dusk Ball",
        CardFinish::Normal => "Normal",
        CardFinish::ReverseHolo => "Reverse",
        CardFinish::PokeBall => "Poké Ball",
        CardFinish::MasterBall => "Master Ball",
        CardFinish::EnergySymbol => "Symbole Énergie",
        CardFinish::FriendBall => "Copain Ball",
        CardFinish::LoveBall => "Love Ball",
        CardFinish::QuickBall => "Rapide Ball",
        CardFinish::DuskBall => "Sombre Ball",
        CardFinish::TeamRocket => "Team Rocket",
        CardFinish::Holo => "Holo",
        CardFinish::FullArt => "Full Art",
        CardFinish::AltArt => "Illustration alt.",
        CardFinish::SecretRare => "Secrète",
        CardFinish::FirstEdition => "1re édition",
        CardFinish::StampedPromo => "Promo tamponnée",
    }
}

impl PriceDexEngine {
    /// Fichier d'historique d'un produit : son extension, ou un groupe pour un scellé.
    fn history_bucket(&self, item_kind: &str, catalog_id: &str) -> String {
        let kind = ItemKind::from_str_code(item_kind).unwrap_or(ItemKind::Card);
        let set_id = match kind {
            ItemKind::Card => self.db.get_card_by_id(catalog_id).ok().flatten().map(|c| c.set_id),
            ItemKind::Sealed => None,
        };
        pricedex_db::market::history_bucket(kind, catalog_id, set_id.as_deref())
    }

    fn english(&self) -> bool {
        self.english.load(Ordering::Relaxed)
    }

    /// Nom à afficher dans la langue de l'app.
    fn shown(&self, name_fr: String, name_en: &str) -> String {
        if self.english() && !name_en.trim().is_empty() {
            name_en.to_string()
        } else {
            name_fr
        }
    }

    /// Image à montrer dans la langue de l'app : celle du catalogue est française chaque fois qu'elle existe.
    fn image_shown(&self, card_id: &str, image_url: Option<String>) -> Option<String> {
        self.english().then(|| card_image_in(card_id, CardLanguage::En, image_url.as_deref())).flatten().or(image_url)
    }

    fn rarity_shown(&self, rarity: &str) -> String {
        pricedex_domain::rarity_label(rarity, self.english())
    }

    /// Comme [`Self::shown`], quand seul le nom français est connu.
    fn shown_by_id(&self, card_id: &str, name_fr: String) -> String {
        if !self.english() {
            return name_fr;
        }
        match self.db.get_card_by_id(card_id) {
            Ok(Some(card)) => self.shown(name_fr, &card.name_en),
            _ => name_fr,
        }
    }

    fn to_ffi_alert(&self, hit: pricedex_pricing::TriggeredAlert) -> FfiTriggeredAlert {
        let card = self.db.get_card_by_id(&hit.alert.catalog_id).ok().flatten();
        FfiTriggeredAlert {
            card_name: card
                .map(|c| format!("{} ({})", self.shown(c.name_fr, &c.name_en), c.number))
                .unwrap_or_else(|| hit.alert.catalog_id.clone()),
            alert_id: hit.alert.id,
            catalog_id: hit.alert.catalog_id,
            direction: hit.alert.direction.as_str().to_string(),
            threshold_cents: hit.alert.threshold_cents,
            current_price_cents: hit.current_price_cents,
            currency: hit.currency.as_str().to_string(),
        }
    }

    /// Carte du catalogue avec sa cote NM en euros (référence française, finition par défaut).
    fn card_with_price(&self, c: Card) -> Result<FfiCard, FfiError> {
        let quote = self
            .db
            .latest_card_quote(&c.id, c.default_finish)
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let (price_eur, sales_30d) = match &quote {
            Some(q) => (Some(self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur)), q.sales_30d),
            None => (None, 0),
        };
        Ok(FfiCard {
            price_confidence: self.price_confidence(&c.id, quote.map(|q| q.recorded_at)),
            image_url: self.image_shown(&c.id, c.image_url),
            id: c.id,
            game: c.game.as_str().to_string(),
            set_id: c.set_id,
            number: c.number,
            name: self.shown(c.name_fr, &c.name_en),
            name_en: c.name_en,
            name_jp: c.name_jp,
            rarity: self.rarity_shown(&c.rarity),
            illustrator: c.illustrator,
            pokedex_number: c.pokedex_number,
            market_price_eur_cents: price_eur,
            sales_30d,
        })
    }

    /// Extensions avec date de sortie et logo (déduit de l'adresse d'une image de carte TCGdex).
    fn to_ffi_sets(&self, sets: Vec<pricedex_domain::CardSet>) -> Result<Vec<FfiCardSet>, FfiError> {
        let samples = self
            .db
            .sample_image_url_by_set()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let twins = self
            .db
            .japanese_set_twins()
            .map_err(|e| FfiError::Database { msg: e.to_string() })?;
        Ok(sets
            .into_iter()
            .map(|s| FfiCardSet {
                logo_url: set_logos::logo_for(&s.id)
                    .or_else(|| set_logos::asian_logo(&s.id, twins.get(&s.id), &s.series))
                    .map(str::to_string)
                    .or_else(|| samples.get(&s.id).and_then(|url| set_logo_url(url, &s.id))),
                release_date: s.release_date.map(|d| d.to_string()),
                id: s.id,
                game: s.game.as_str().to_string(),
                code: s.code,
                name: self.shown(s.name_fr, &s.name_en),
                name_en: s.name_en,
                series: s.series,
                total_cards: s.total_cards,
            })
            .collect())
    }

    fn to_ffi_candidates(&self, matches: Vec<pricedex_vision::ScanCandidate>) -> Vec<FfiScanCandidate> {
        matches
            .into_iter()
            .map(|m| {
                let card = self.db.get_card_by_id(&m.card_id).ok().flatten();
                let set = card.as_ref().and_then(|c| self.db.get_set(&c.set_id).ok().flatten());
                let catalog_image = card.and_then(|c| c.image_url);
                let printed = m.language.and_then(|l| card_image_in(&m.card_id, l, catalog_image.as_deref()));
                FfiScanCandidate {
                    name: self.shown_by_id(&m.card_id, m.name_fr),
                    image_url: printed.or_else(|| self.image_shown(&m.card_id, catalog_image)),
                    card_id: m.card_id,
                    number: m.number,
                    confidence: m.confidence,
                    matched_by_ocr: m.matched_by_ocr,
                    language: m.language.map(|l| l.as_str().to_string()),
                    set_name: set.map(|s| self.shown(s.name_fr, &s.name_en)).unwrap_or_default(),
                }
            })
            .collect()
    }

    /// Construit l'index de reconnaissance au premier scan puis le réutilise.
    fn with_scan_index<T>(&self, f: impl FnOnce(&ScanIndex, &VisualIndex) -> T) -> Result<T, FfiError> {
        let mut idx_guard = self.scan_index.lock().map_err(|_| FfiError::Database {
            msg: "scan index mutex poisoned".into(),
        })?;
        // Les deux index vont ensemble : le premier désigne ses cartes par leur place dans le second.
        let visual = self.visual_index()?;
        if idx_guard.is_none() {
            let mut cards = self
                .db
                .list_all_cards(250_000)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            let sets_vec = self
                .db
                .list_sets(None)
                .map_err(|e| FfiError::Database { msg: e.to_string() })?;
            // Les cartes du jeu mobile Pokémon Pocket n'existent pas en vrai.
            let digital: HashSet<&str> =
                sets_vec.iter().filter(|s| s.series.contains("Pokémon Pocket")).map(|s| s.id.as_str()).collect();
            cards.retain(|c| !digital.contains(c.set_id.as_str()));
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
            *idx_guard = Some(ScanIndex::build(&cards, &set_meta, &visual));
        }
        Ok(f(idx_guard.as_ref().expect("scan index initialized"), &visual))
    }

    fn visual_index(&self) -> Result<Arc<VisualIndex>, FfiError> {
        let poisoned = |_| FfiError::Database { msg: "visual index mutex poisoned".into() };
        let mut guard = self.visual.lock().map_err(poisoned)?;
        if let Some(index) = guard.as_ref() {
            return Ok(index.clone());
        }
        let added = self.db.card_vectors().map_err(|e| FfiError::Database { msg: e.to_string() })?;
        let index = Arc::new(VisualIndex::embedded().extended(added));
        *guard = Some(index.clone());
        Ok(index)
    }

    /// À appeler quand le catalogue change : les deux index seront reconstruits au prochain scan.
    fn forget_scan_index(&self) {
        if let (Ok(mut scan), Ok(mut visual)) = (self.scan_index.lock(), self.visual.lock()) {
            *scan = None;
            *visual = None;
        }
        if let Ok(mut sealed) = self.sealed.lock() {
            *sealed = None;
        }
    }
}

fn jpeg_of(image: &image::DynamicImage) -> Result<Vec<u8>, FfiError> {
    let mut jpeg = Vec::new();
    image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 90)
        .encode_image(&image.to_rgb8())
        .map_err(|e| FfiError::Vision { msg: e.to_string() })?;
    Ok(jpeg)
}

/// Taille de la carte redressée : celle qu'elle a dans la photo, entre 630 et 1260 px de large.
fn straight_card_size(q: &CardQuad) -> (u32, u32) {
    let side = |a: Point2f, b: Point2f| (a.x - b.x).hypot(a.y - b.y);
    let seen = side(q.top_left, q.top_right).max(side(q.bottom_left, q.bottom_right));
    let width = (seen.round() as u32).clamp(630, 1260);
    (width, (width as f32 * 88.0 / 63.0).round() as u32)
}

fn to_ffi_quad(q: &CardQuad) -> FfiCardQuad {
    FfiCardQuad {
        tl_x: q.top_left.x,
        tl_y: q.top_left.y,
        tr_x: q.top_right.x,
        tr_y: q.top_right.y,
        br_x: q.bottom_right.x,
        br_y: q.bottom_right.y,
        bl_x: q.bottom_left.x,
        bl_y: q.bottom_left.y,
    }
}

/// Logo TCGdex d'une extension, à partir de l'image d'une de ses cartes :
/// `https://assets.tcgdex.net/fr/sv/sv03.5/001/high.webp` → `https://assets.tcgdex.net/fr/sv/sv03.5/logo.webp`.
///
/// Seulement si l'image vient bien de cette extension (certaines extensions spéciales
/// réutilisent les images d'une autre) ; pas de logo japonais chez TCGdex.
fn set_logo_url(card_image_url: &str, set_id: &str) -> Option<String> {
    let path = card_image_url.strip_prefix("https://assets.tcgdex.net/")?;
    if path.starts_with("ja/") {
        return None;
    }
    let without_file = card_image_url.rsplit_once('/')?.0;
    let (set_base, _number) = without_file.rsplit_once('/')?;
    let set_segment = set_base.rsplit('/').next()?;
    let expected = set_id.strip_prefix("pkmn-").unwrap_or(set_id);
    if !set_segment.eq_ignore_ascii_case(expected) {
        return None;
    }
    Some(format!("{set_base}/logo.webp"))
}

impl PriceDexEngine {
    /// Total imprimé de chaque extension, pour repérer les secrètes.
    fn set_totals(&self) -> HashMap<String, u32> {
        self.db
            .list_sets(None)
            .map(|sets| sets.into_iter().map(|s| (s.id, s.total_cards)).collect())
            .unwrap_or_default()
    }

    fn rarity_tier_of(&self, card: &Card, totals: &HashMap<String, u32>) -> u8 {
        pricedex_domain::rarity_tier(
            &card.rarity,
            &card.number,
            totals.get(&card.set_id).copied().unwrap_or(0),
        )
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn set_logo_url_is_derived_from_a_card_image() {
        assert_eq!(
            super::set_logo_url("https://assets.tcgdex.net/fr/sv/sv03.5/001/high.webp", "pkmn-sv03.5").as_deref(),
            Some("https://assets.tcgdex.net/fr/sv/sv03.5/logo.webp")
        );
        assert_eq!(super::set_logo_url("https://example.com/a/b.png", "pkmn-sv03.5"), None);
        // McDonald's 2019 réutilise les images de « Duo de choc » : pas son logo.
        assert_eq!(super::set_logo_url("https://assets.tcgdex.net/en/sm/sm10/67/high.webp", "pkmn-2019sm-fr"), None);
        assert_eq!(super::set_logo_url("https://assets.tcgdex.net/ja/SV/SV2a/001/high.webp", "pkmn-jp-SV2a"), None);
    }

    use super::*;

    #[test]
    fn every_listed_set_has_a_logo() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let sets = engine.list_sets().unwrap();
        assert!(!sets.is_empty());
        for set in sets {
            assert!(set.logo_url.is_some(), "{} sans logo", set.id);
        }
    }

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
            .identify_card(vec![], Some("Dracaufeu ex 199/165".to_string()), 3)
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

        // La fiche donne la même valeur et la même plus-value que l'accueil, exemplaire par exemplaire.
        let copies = engine.get_card_detail("pkmn-sv3pt5-199".into()).unwrap().owned_copies;
        assert_eq!(copies.len(), 1);
        assert_eq!(copies[0].value_cents, Some(19800));
        assert_eq!(copies[0].gain_cents, Some(4800));
        assert_eq!(copies[0].graded_label, None);
        assert!(!copies[0].finish_label.is_empty());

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
        let items = engine.list_trade_items(trade.session_id.clone()).unwrap();
        assert_eq!(items.len(), 1);
        assert_eq!(items[0].side, "mine");
        let qr = engine.get_trade_qr_uri(trade.session_id.clone()).unwrap();
        // Chez l'autre, ce que je donne arrive dans « Je reçois ».
        let imported = engine.import_trade_qr_uri(qr).unwrap();
        assert_eq!(imported.my_total_cents, 0);
        assert_eq!(imported.partner_total_cents, 19800);
        let cleared = engine
            .remove_trade_item(trade.session_id, items[0].item_id.clone())
            .unwrap();
        assert_eq!(cleared.my_total_cents, 0);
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
        let _ = engine.identify_card(vec![], Some("[HEADER]\nPikachu\n[FOOTER]\n58/102".into()), 3).unwrap();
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
            let res = engine.identify_card(vec![], Some(ocr.to_string()), 3).unwrap();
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
                res.iter().map(|c| (&c.card_id, &c.name, &c.number, c.confidence)).collect::<Vec<_>>()
            );
        }

        // Empty OCR + no image -> must return empty (zero false positives)
        let empty = engine.identify_card(vec![], Some("".into()), 3).unwrap();
        assert!(empty.is_empty());
        println!("Full catalog ScanIndex build={build_ms}ms, all 6 real-world cases PASSED!");
    }

    #[test]
    fn us_price_is_used_everywhere_when_cardmarket_has_none() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let feed = serde_json::json!({
            "version": 1,
            "generated_at": chrono::Utc::now().to_rfc3339(),
            "source": "test",
            "entries": [{ "i": "pkmn-base1-4", "u": 10800, "n": "Charizard [Fire Spin]" }]
        });
        engine.apply_price_feed_json(feed.to_string()).unwrap();

        let detail = engine.get_card_detail("pkmn-base1-4".into()).unwrap();
        assert_eq!(detail.price_source.as_deref(), Some("tcgplayer_market"));
        assert_eq!((detail.trend_eur_cents, detail.floor_eur_cents), (None, None));
        assert_eq!(detail.usd_market_cents, Some(10_800));
        assert_eq!(detail.card.market_price_eur_cents, Some(10_000));
        assert_eq!(detail.no_price_reason, None);
        let listed = engine.search_cards("Charizard".into(), 50).unwrap();
        let listed = listed.iter().find(|c| c.id == "pkmn-base1-4").unwrap();
        assert_eq!(listed.market_price_eur_cents, Some(10_000));

        let links = engine.market_links("card".into(), "pkmn-base1-4".into());
        assert!(!links.cardmarket_exact);
        assert!(links.cardmarket_url.ends_with("searchString=Charizard"));
    }

    #[test]
    fn only_printed_versions_are_offered_with_their_own_price() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let versions = |engine: &PriceDexEngine, id: &str| -> Vec<(String, Option<i64>, bool)> {
            let detail = engine.get_card_detail(id.into()).unwrap();
            detail.variant_prices.into_iter().map(|v| (v.finish, v.price_cents, v.us_market)).collect()
        };
        // Avant le premier flux : la 1re édition du Set de Base est proposée, sans prix inventé.
        let known: Vec<String> = versions(&engine, "pkmn-base1-4").into_iter().map(|v| v.0).collect();
        assert_eq!(known, ["holo", "first_edition"]);

        let feed = serde_json::json!({
            "version": 1,
            "generated_at": chrono::Utc::now().to_rfc3339(),
            "source": "test",
            "entries": [{
                "i": "pkmn-base1-4", "t": 30000,
                "x": { "first_edition": 108000, "reverse_holo": 0 }
            }]
        });
        engine.apply_price_feed_json(feed.to_string()).unwrap();
        assert_eq!(
            versions(&engine, "pkmn-base1-4"),
            [
                ("holo".to_string(), Some(30_000), false),
                ("reverse_holo".to_string(), None, false),
                ("first_edition".to_string(), Some(100_000), true),
            ]
        );

        // Un exemplaire en 1re édition vaut le prix de la 1re édition.
        engine
            .add_card_to_collection(FfiAddCardRequest {
                catalog_id: "pkmn-base1-4".into(),
                binder_id: None,
                language: "FR".into(),
                finish: "first_edition".into(),
                condition: "NM".into(),
                graded_company: None,
                graded_score: None,
                graded_cert: None,
                quantity: 1,
                purchase_price_cents: None,
                purchase_currency: "EUR".into(),
                notes: None,
            })
            .unwrap();
        let total = engine.get_portfolio_summary("EUR".into(), None).unwrap().total_market_value_cents;
        assert_eq!(total, 100_000);

        // Illustration alternative : une seule version.
        let alt = engine.get_card_detail("pkmn-sv3pt5-199".into()).unwrap();
        assert_eq!(versions(&engine, "pkmn-sv3pt5-199"), [("alt_art".into(), alt.card.market_price_eur_cents, false)]);
    }
    #[test]
    fn photo_scan_straightens_a_tilted_card_and_does_not_invent_a_name() {
        use image::{DynamicImage, Rgb, RgbImage};

        let engine = PriceDexEngine::open_in_memory().unwrap();

        // Carte de 252 × 352 avec une illustration bien marquée.
        let face = RgbImage::from_fn(252, 352, |x, y| {
            let border = x < 12 || y < 12 || x >= 240 || y >= 340;
            if border {
                Rgb([236, 206, 44])
            } else {
                let v = (((x as f32 * 0.07).sin() + (y as f32 * 0.045).cos()) * 60.0 + 120.0) as u8;
                Rgb([v, 255 - v, (x / 2) as u8])
            }
        });

        // Photo 900 × 1200 : la carte inclinée de 9° sur un fond de bois sombre.
        let ang = 9f32.to_radians();
        let (cx, cy, scale) = (450f32, 610f32, 1.55f32);
        let photo = RgbImage::from_fn(900, 1200, |x, y| {
            let dx = x as f32 - cx;
            let dy = y as f32 - cy;
            let u = (dx * ang.cos() + dy * ang.sin()) / scale + 126.0;
            let v = (-dx * ang.sin() + dy * ang.cos()) / scale + 176.0;
            if (0.0..252.0).contains(&u) && (0.0..352.0).contains(&v) {
                *face.get_pixel(u as u32, v as u32)
            } else {
                let g = (((x + 3 * y) % 17) * 3) as u8;
                Rgb([60 + g, 40 + g / 2, 30])
            }
        });
        let mut jpeg = Vec::new();
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut jpeg, 90)
            .encode_image(&DynamicImage::ImageRgb8(photo))
            .unwrap();

        let located = engine.locate_card_in_photo(jpeg, false).unwrap();
        assert!(located.detected);
        assert!(!located.visual_signature.is_empty());
        let decoded = image::load_from_memory(&located.card_jpeg).unwrap();
        assert_eq!((decoded.width(), decoded.height()), (630, 880));
        // Coin haut-gauche de la carte dans la photo, à 5 % de sa largeur près.
        let expected = (cx - (126.0 * ang.cos() - 176.0 * ang.sin()) * scale, cy - (126.0 * ang.sin() + 176.0 * ang.cos()) * scale);
        let gap = (located.quad.tl_x - expected.0).hypot(located.quad.tl_y - expected.1);
        assert!(gap < 0.05 * 252.0 * scale, "{gap}");

        // Cette carte n'existe pas : aucun nom plutôt qu'un nom inventé.
        assert!(engine.identify_card(located.visual_signature, None, 3).unwrap().is_empty());

        // Aperçu caméra : plan Y en orientation capteur (90°), avec du rembourrage de ligne.
        let gray = image::imageops::rotate270(&image::load_from_memory(&located.card_jpeg).unwrap().to_luma8());
        let (w, h) = gray.dimensions();
        let stride = w + 32;
        let mut plane = vec![0u8; (stride * h) as usize];
        for y in 0..h {
            for x in 0..w {
                plane[(y * stride + x) as usize] = gray.get_pixel(x, y)[0];
            }
        }
        let frame = engine.detect_card_in_frame(w, h, stride, plane, 90);
        if let Some(f) = frame {
            assert_eq!((f.frame_width, f.frame_height), (h, w));
        }
    }


    #[test]
    fn price_chart_merges_published_history_with_local_quotes() {
        use pricedex_db::feed::{PriceFeed, PriceFeedEntry};
        use pricedex_db::market::{
            compute_trends, DayValue, HistoryFile, TrendCandidate, TrendFamily,
        };

        let engine = PriceDexEngine::open_in_memory().unwrap();
        // Une minute plus tard que les cotes d'exemple du catalogue de départ.
        let now = Utc::now() + chrono::Duration::minutes(1);
        engine
            .db
            .apply_price_feed(&PriceFeed {
                version: 1,
                generated_at: now,
                source: "test".into(),
                language: None,
            accuracy: None,
                entries: vec![PriceFeedEntry {
                    catalog_id: "pkmn-base1-4".into(),
                    cm_trend: Some(30_000),
                    cm_low: Some(25_000),
                    cm_avg30: Some(28_000),
                    tp_market_usd: Some(54_000),
                    cm_path: Some("Base-Set/Charizard-V2-BS4".into()),
                    tcgplayer_id: Some(42_382),
                    ..Default::default()
                }],
            })
            .unwrap();

        // Historique publié : deux jours passés, avec la moyenne des ventes du jour.
        let mut history = HistoryFile::new();
        for (ago, trend, sales) in [(3, 29_000, 29_500), (2, 29_400, 31_000)] {
            history.record_day(
                (now - chrono::Duration::days(ago)).date_naive(),
                &[DayValue {
                    catalog_id: "pkmn-base1-4".into(),
                    trend_cents: Some(trend),
                    sales_cents: Some(sales),
                    usd_cents: None,
                }],
            );
        }
        let json = serde_json::to_string(&history).unwrap();
        let chart = engine
            .get_price_chart("card".into(), "pkmn-base1-4".into(), Some(json), None)
            .unwrap();
        assert_eq!(chart.source, "cardmarket");
        assert_eq!(chart.current_cents, Some(30_000));
        assert_eq!(chart.low_cents, Some(25_000));
        assert_eq!(chart.usd_market_eur_cents, Some(50_000));
        // J-30 (amorce), J-3, J-2, aujourd'hui.
        assert_eq!(chart.points.len(), 4);
        assert!(chart.points[0].estimated);
        assert_eq!(chart.points[1].sales_cents, Some(29_500));
        assert!(!chart.points[3].estimated);
        assert_eq!(chart.points.last().unwrap().price_cents, Some(30_000));
        assert!(chart.points.windows(2).all(|w| w[0].epoch_day < w[1].epoch_day));
        assert_eq!(
            engine.price_history_path("card".into(), "pkmn-base1-4".into()),
            "history/pkmn-base1.json"
        );
        assert_eq!(engine.us_history_path("card".into(), "pkmn-base1-4".into()), "us/pkmn-base1.json");

        // Archives américaines : à part de la cote Cardmarket, ou à sa place quand il n'y en a pas.
        let mut archives = HistoryFile::new();
        for (ago, usd) in [(14, 10_800), (7, 21_600)] {
            let value = |id: &str| DayValue {
                catalog_id: id.into(),
                trend_cents: None,
                sales_cents: None,
                usd_cents: Some(usd),
            };
            archives.record_day(
                (now - chrono::Duration::days(ago)).date_naive(),
                &[value("pkmn-base1-4"), value("pkmn-base1-sans-cote")],
            );
        }
        let us_json = serde_json::to_string(&archives).unwrap();
        let prices = |points: &[FfiChartPoint]| points.iter().map(|p| p.price_cents.unwrap()).collect::<Vec<_>>();
        let chart = engine
            .get_price_chart("card".into(), "pkmn-base1-4".into(), None, Some(us_json.clone()))
            .unwrap();
        assert_eq!(prices(&chart.us_points)[..2], [10_000, 20_000]);
        // Le relevé du téléphone termine la courbe.
        assert_eq!(chart.us_points.last().unwrap().price_cents, Some(50_000));
        assert!(chart.points.iter().all(|p| p.price_cents != Some(10_000)));
        let alone = engine
            .get_price_chart("card".into(), "pkmn-base1-sans-cote".into(), None, Some(us_json))
            .unwrap();
        assert_eq!((alone.source.as_str(), alone.us_points.len()), ("tcgplayer", 0));
        assert_eq!(prices(&alone.points), [10_000, 20_000]);

        let links = engine.market_links("card".into(), "pkmn-base1-4".into());
        assert!(links.cardmarket_exact);
        assert_eq!(
            links.cardmarket_url,
            "https://www.cardmarket.com/fr/Pokemon/Products/Singles/Base-Set/Charizard-V2-BS4"
        );
        assert_eq!(
            links.tcgplayer_url.as_deref(),
            Some("https://www.tcgplayer.com/product/42382")
        );

        let trends = compute_trends(
            &[TrendCandidate {
                catalog_id: "pkmn-base1-4".into(),
                family: TrendFamily::Cards,
                history: vec![
                    ((now - chrono::Duration::days(7)).date_naive(), 20_000),
                    (now.date_naive(), 30_000),
                ],
                avg7: None,
                avg30: None,
                ..Default::default()
            }],
            now,
            10,
        );
        let groups = engine
            .parse_trends(serde_json::to_string(&trends).unwrap())
            .unwrap();
        let cards7 = groups
            .iter()
            .find(|g| g.family == "cards" && g.window_days == 7)
            .unwrap();
        assert_eq!(cards7.risers[0].catalog_id, "pkmn-base1-4");
        assert!(cards7.risers[0].from_history);
        assert!(!cards7.risers[0].name.is_empty());
    }


    #[test]
    fn cards_received_in_a_trade_keep_their_finish_and_value() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let card = engine.db.get_card_by_id("pkmn-sv3pt5-199").unwrap().unwrap();
        assert_ne!(card.default_finish, CardFinish::Normal);
        let session = engine.create_trade_session("USD".into()).unwrap();
        engine
            .add_trade_item(
                session.session_id.clone(),
                "partner".into(),
                card.id.clone(),
                card.name_fr.clone(),
                20_000,
                1,
            )
            .unwrap();
        engine.complete_trade_session(session.session_id).unwrap();

        let received = engine.db.list_entries_for_card(&card.id).unwrap();
        assert_eq!(received.len(), 1);
        assert_eq!(received[0].finish, card.default_finish);
        assert_eq!(received[0].purchase_currency, Currency::Usd);
        let summary = engine.get_portfolio_summary("EUR".into(), None).unwrap();
        assert!(summary.total_market_value_cents > 0);
    }


    #[test]
    fn a_photo_shows_the_label_above_the_card_and_never_invents_a_box() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let table = image::RgbImage::from_fn(600, 800, |x, y| image::Rgb([(80 + (x * 5 + y * 3) % 40) as u8, 90, 70]));
        let jpeg = jpeg_of(&image::DynamicImage::ImageRgb8(table)).unwrap();
        // Rien à l'image : le cadre central sert de repli, l'étiquette serait au-dessus.
        let located = engine.locate_card_in_photo(jpeg.clone(), false).unwrap();
        assert!(!located.detected);
        assert!(located.label_jpeg.is_none_or(|l| image::load_from_memory(&l).is_ok()));
        assert!(engine.locate_card_in_photo(jpeg.clone(), true).unwrap().label_jpeg.is_none());
        assert!(engine.identify_sealed(jpeg, "Liste de courses".into(), 6).unwrap().is_empty());

        let label = engine.read_slab_label("2023 POKEMON MEW\nGEM MT\n10\nPSA\n91234567".into()).unwrap();
        assert_eq!((label.company.as_str(), label.grade, label.cert_number.as_deref()), ("PSA", Some(10.0), Some("91234567")));
    }

    #[test]
    fn an_imported_file_is_previewed_then_added_with_the_chosen_card() {
        let engine = PriceDexEngine::open_in_memory().unwrap();
        let file = "Nom;Extension;Numéro;Quantité;Version;Grade\n\
                    Dracaufeu ex;151;199/165;2;Alt Art;\n\
                    Dracaufeu ex;;;1;;PSA 10\n\
                    Carte inconnue;151;999;1;;\n";
        let rows = engine.read_collection_file(file.as_bytes().to_vec()).unwrap();
        assert_eq!(engine.get_portfolio_summary("EUR".into(), None).unwrap().entries.len(), 0);
        let quality: Vec<_> = rows.iter().map(|r| r.quality).collect();
        assert_eq!(quality, [FfiImportMatch::Sure, FfiImportMatch::Check, FfiImportMatch::NotFound]);
        let sure = rows[0].item.as_ref().unwrap();
        assert_eq!(sure.catalog_id, "pkmn-sv3pt5-199");
        assert!(sure.origin.ends_with("151, 199/165"));
        assert_eq!(sure.details, "Illustration alt., FR, NM");
        assert!(rows[1].item.as_ref().unwrap().details.ends_with("FR, PSA 10"));

        let mut kept = rows.clone();
        kept[1].item = rows[0].item.clone();
        assert_eq!(engine.import_collection_rows(kept).unwrap(), 2);
        let entries = engine.get_portfolio_summary("EUR".into(), None).unwrap().entries;
        assert_eq!(entries.iter().map(|e| e.quantity).sum::<u32>(), 3);
        assert!(engine.read_collection_file(b"pas une liste".to_vec()).is_err());
    }
}
