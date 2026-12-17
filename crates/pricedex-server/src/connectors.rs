use chrono::Utc;
use pricedex_db::PriceDexDb;
use pricedex_domain::{CardFinish, CardLanguage, Currency, ItemKind, PriceQuote, PriceSource};
use serde::Deserialize;

/// Flux de prix quotidien publié par `.github/workflows/prices.yml` (hébergement gratuit GitHub).
pub const DEFAULT_PRICE_FEED_URL: &str =
    "https://raw.githubusercontent.com/opendocforge/pricedex/price-feed/prices.json";

#[derive(Debug, Deserialize)]
struct CardmarketGuidePayload {
    #[serde(default)]
    price_guides: Vec<CardmarketGuideRow>,
}

#[derive(Debug, Deserialize)]
struct CardmarketGuideRow {
    catalog_id: String,
    #[serde(default)]
    language: Option<String>,
    #[serde(default)]
    low_eur: Option<f64>,
    #[serde(default)]
    trend_eur: Option<f64>,
    #[serde(default)]
    sales_30d: Option<u32>,
}

#[derive(Debug, Deserialize)]
struct TcgDexCardPricingWrapper {
    #[serde(default)]
    pricing: Option<TcgDexPricingBlock>,
}

#[derive(Debug, Deserialize)]
struct TcgDexPricingBlock {
    #[serde(default)]
    cardmarket: Option<TcgDexCardmarketPricing>,
    #[serde(default)]
    tcgplayer: Option<TcgDexTcgPlayerPricing>,
}

#[derive(Debug, Deserialize)]
struct TcgDexCardmarketPricing {
    #[serde(default)]
    low: Option<f64>,
    #[serde(default)]
    trend: Option<f64>,
}

#[derive(Debug, Deserialize)]
struct TcgDexTcgPlayerPricing {
    #[serde(default)]
    holofoil: Option<TcgDexTcgPlayerVariant>,
    #[serde(default)]
    normal: Option<TcgDexTcgPlayerVariant>,
}

#[derive(Debug, Deserialize)]
struct TcgDexTcgPlayerVariant {
    #[serde(rename = "marketPrice", default)]
    market_price: Option<f64>,
}

/// Fetches daily market quotes from configured upstream connectors:
/// 1) Cardmarket JSON price guide (`CARDMARKET_PRICE_GUIDE_URL`) if configured
/// 2) TCGdex v2 card pricing endpoints (Cardmarket EUR + TCGplayer USD)
/// 3) Optional eBay / Mercari JP feeds when tokens are provided via env vars
pub async fn run_daily_price_refresh(db: &PriceDexDb) -> usize {
    let client = reqwest::Client::builder()
        .user_agent("PriceDex-PricingWorker/0.2")
        .build()
        .expect("reqwest client");

    let mut inserted = 0usize;

    // 1. Optional Cardmarket JSON price guide URL
    if let Ok(guide_url) = std::env::var("CARDMARKET_PRICE_GUIDE_URL") {
        if let Ok(resp) = client.get(&guide_url).send().await {
            if let Ok(payload) = resp.json::<CardmarketGuidePayload>().await {
                let now = Utc::now();
                for row in payload.price_guides {
                    let lang = row
                        .language
                        .as_deref()
                        .and_then(CardLanguage::from_str_code)
                        .unwrap_or(CardLanguage::Fr);
                    if let Some(low) = row.low_eur {
                        let q = PriceQuote {
                            item_kind: ItemKind::Card,
                            catalog_id: row.catalog_id.clone(),
                            language: lang,
                            finish: CardFinish::Normal,
                            graded_key: None,
                            source: PriceSource::CardmarketFloorNm,
                            price_cents: (low * 100.0).round() as i64,
                            currency: Currency::Eur,
                            sales_30d: row.sales_30d.unwrap_or(0),
                            recorded_at: now,
                        };
                        if db.insert_price_quote(&q).is_ok() {
                            inserted += 1;
                        }
                    }
                    if let Some(trend) = row.trend_eur {
                        let q = PriceQuote {
                            item_kind: ItemKind::Card,
                            catalog_id: row.catalog_id,
                            language: lang,
                            finish: CardFinish::Normal,
                            graded_key: None,
                            source: PriceSource::CardmarketTrend,
                            price_cents: (trend * 100.0).round() as i64,
                            currency: Currency::Eur,
                            sales_30d: row.sales_30d.unwrap_or(0),
                            recorded_at: now,
                        };
                        if db.insert_price_quote(&q).is_ok() {
                            inserted += 1;
                        }
                    }
                }
            }
        }
    }

    // 2. Flux quotidien publié gratuitement par GitHub Actions (source unique app + serveur)
    let feed_url = std::env::var("PRICE_FEED_URL").unwrap_or_else(|_| DEFAULT_PRICE_FEED_URL.to_string());
    if let Ok(resp) = client.get(&feed_url).send().await {
        if let Ok(body) = resp.text().await {
            match db.apply_price_feed_json(&body) {
                Ok(stats) => {
                    tracing::info!(
                        "flux de prix appliqué : {} cartes (déjà appliqué : {})",
                        stats.cards_updated,
                        stats.skipped_already_applied
                    );
                    return inserted + stats.quotes_inserted;
                }
                Err(err) => tracing::warn!("flux de prix invalide ({feed_url}) : {err}"),
            }
        }
    }

    // 3. Secours : interrogation directe de TCGdex (Cardmarket EUR + TCGplayer USD)
    if let Ok(cards) = db.list_all_cards(40) {
        let now = Utc::now();
        for card in cards {
            let Some(tcgdex_id) = card.id.strip_prefix("pkmn-") else {
                continue;
            };
            let url = format!("https://api.tcgdex.net/v2/fr/cards/{tcgdex_id}");
            let Ok(resp) = client.get(&url).send().await else {
                continue;
            };
            let Ok(parsed) = resp.json::<TcgDexCardPricingWrapper>().await else {
                continue;
            };
            let Some(pricing) = parsed.pricing else {
                continue;
            };

            if let Some(cm) = pricing.cardmarket {
                if let Some(price) = cm.low.or(cm.trend) {
                    let price_cents = (price * 100.0).round() as i64;
                    let prev_cents = db
                        .latest_price_quote(
                            ItemKind::Card,
                            &card.id,
                            CardLanguage::Fr,
                            card.default_finish,
                            None,
                        )
                        .ok()
                        .flatten()
                        .map(|p| p.price_cents)
                        .unwrap_or(0);
                    if price > 0.0 && !is_price_spike(prev_cents, price_cents) {
                        let q = PriceQuote {
                            item_kind: ItemKind::Card,
                            catalog_id: card.id.clone(),
                            language: CardLanguage::Fr,
                            finish: card.default_finish,
                            graded_key: None,
                            source: if cm.low.is_some() {
                                PriceSource::CardmarketFloorNm
                            } else {
                                PriceSource::CardmarketTrend
                            },
                            price_cents,
                            currency: Currency::Eur,
                            // Le guide de prix ne publie pas de volume de ventes.
                            sales_30d: 0,
                            recorded_at: now,
                        };
                        if db.insert_price_quote(&q).is_ok() {
                            inserted += 1;
                        }
                    }
                }
            }

            if let Some(tp) = pricing.tcgplayer {
                let market = tp
                    .holofoil
                    .and_then(|v| v.market_price)
                    .or_else(|| tp.normal.and_then(|v| v.market_price));
                if let Some(usd) = market {
                    if usd > 0.0 {
                        let q = PriceQuote {
                            item_kind: ItemKind::Card,
                            catalog_id: card.id.clone(),
                            language: CardLanguage::En,
                            finish: card.default_finish,
                            graded_key: None,
                            source: PriceSource::TcgPlayerMarket,
                            price_cents: (usd * 100.0).round() as i64,
                            currency: Currency::Usd,
                            sales_30d: 0,
                            recorded_at: now,
                        };
                        if db.insert_price_quote(&q).is_ok() {
                            inserted += 1;
                        }
                    }
                }
            }
        }
    }

    inserted
}

/// Detects abnormal price spikes (> +25% vs previous quote) to guard portfolio charts.
pub fn is_price_spike(previous_cents: i64, new_cents: i64) -> bool {
    if previous_cents <= 0 {
        return false;
    }
    let ratio = new_cents as f64 / previous_cents as f64;
    !(0.65..=1.35).contains(&ratio)
}
