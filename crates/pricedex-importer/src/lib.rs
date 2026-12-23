pub mod asian_cards;
pub mod card_match;
pub mod cardmarket_sealed;
pub mod cardmarket_versions;
pub mod catalog_builder;
pub mod chinese_cards;
pub mod download;
pub mod market_sources;
pub mod tcgplayer_cards;
pub mod versions;

use std::collections::HashMap;

use chrono::NaiveDate;
use pricedex_db::{DbError, PriceDexDb};
use pricedex_domain::{Card, CardFinish, CardSet, TcgGame};
use serde::Deserialize;
use thiserror::Error;

pub const TCGDEX_API_BASE: &str = "https://api.tcgdex.net/v2";

#[derive(Debug, Error)]
pub enum ImporterError {
    #[error("HTTP error: {0}")]
    Http(#[from] reqwest::Error),
    #[error("database error: {0}")]
    Db(#[from] DbError),
    #[error("JSON parse error: {0}")]
    Json(#[from] serde_json::Error),
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexSetBrief {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub card_count: Option<TcgDexCardCount>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexCardCount {
    #[serde(default)]
    pub official: u32,
    #[serde(default)]
    pub total: u32,
}

#[derive(Debug, Clone, Deserialize)]
pub struct TcgDexSerieRef {
    #[serde(default)]
    pub name: String,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexSetDetail {
    pub id: String,
    pub name: String,
    #[serde(default)]
    pub release_date: Option<String>,
    #[serde(default)]
    pub serie: Option<TcgDexSerieRef>,
    #[serde(default)]
    pub card_count: Option<TcgDexCardCount>,
    #[serde(default)]
    pub cards: Vec<TcgDexCardBrief>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexCardBrief {
    pub id: String,
    pub local_id: String,
    pub name: String,
    #[serde(default)]
    pub image: Option<String>,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexCardDetail {
    pub id: String,
    pub local_id: String,
    pub name: String,
    #[serde(default)]
    pub image: Option<String>,
    #[serde(default)]
    pub rarity: Option<String>,
    #[serde(default)]
    pub illustrator: Option<String>,
    #[serde(default)]
    pub dex_id: Vec<u32>,
    #[serde(default)]
    pub variants: Option<TcgDexVariants>,
}

#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgDexVariants {
    #[serde(default)]
    pub normal: bool,
    #[serde(default)]
    pub reverse: bool,
    #[serde(default)]
    pub holo: bool,
    #[serde(default)]
    pub first_edition: bool,
    #[serde(default)]
    pub w_promo: bool,
}

#[derive(Debug, Clone, Default)]
pub struct ImportStats {
    pub sets_imported: usize,
    pub cards_imported: usize,
    pub hashes_computed: usize,
}

/// Pure function that merges FR, EN, and JP TCGdex set details into PriceDex domain structs.
pub fn merge_tcgdex_set(
    fr: &TcgDexSetDetail,
    en: Option<&TcgDexSetDetail>,
    jp_names_by_local_id: &HashMap<String, String>,
    card_details_by_id: &HashMap<String, TcgDexCardDetail>,
) -> (CardSet, Vec<Card>) {
    let fr_total = fr
        .card_count
        .as_ref()
        .map(|c| c.total.max(c.official))
        .unwrap_or(fr.cards.len() as u32);
    let en_total = en
        .and_then(|e| e.card_count.as_ref())
        .map(|c| c.total.max(c.official))
        .unwrap_or_else(|| en.map(|e| e.cards.len() as u32).unwrap_or(0));
    let official_count = fr
        .card_count
        .as_ref()
        .map(|c| c.official)
        .filter(|&v| v > 0)
        .or_else(|| {
            en.and_then(|e| e.card_count.as_ref())
                .map(|c| c.official)
                .filter(|&v| v > 0)
        })
        .unwrap_or(fr_total.max(en_total));

    let set_id = format!("pkmn-{}", fr.id);

    let en_by_local_id: HashMap<&str, &TcgDexCardBrief> = en
        .map(|e| {
            e.cards
                .iter()
                .map(|c| (c.local_id.as_str(), c))
                .collect()
        })
        .unwrap_or_default();

    let mut seen_local_ids = std::collections::HashSet::with_capacity(fr.cards.len());
    let mut cards: Vec<Card> = fr
        .cards
        .iter()
        .map(|brief| {
            seen_local_ids.insert(brief.local_id.as_str());
            let detail = card_details_by_id.get(&brief.id);
            let name_en = en_by_local_id
                .get(brief.local_id.as_str())
                .map(|c| c.name.clone())
                .unwrap_or_else(|| brief.name.clone());
            let name_jp = jp_names_by_local_id.get(&brief.local_id).cloned();

            let rarity = detail
                .and_then(|d| d.rarity.clone())
                .filter(|r| !r.is_empty())
                .unwrap_or_else(|| "Inconnue".into());

            let default_finish = infer_default_finish(&rarity, detail.and_then(|d| d.variants.as_ref()));
            let image_url = brief
                .image
                .as_ref()
                .filter(|s| !s.is_empty())
                .or_else(|| {
                    en_by_local_id
                        .get(brief.local_id.as_str())
                        .and_then(|c| c.image.as_ref())
                        .filter(|s| !s.is_empty())
                })
                .or_else(|| {
                    detail
                        .and_then(|d| d.image.as_ref())
                        .filter(|s| !s.is_empty())
                })
                .map(|base| format!("{base}/high.webp"));

            Card {
                id: format!("pkmn-{}", brief.id),
                game: TcgGame::Pokemon,
                set_id: set_id.clone(),
                number: format!("{}/{official_count}", brief.local_id),
                name_fr: brief.name.clone(),
                name_en,
                name_jp,
                rarity,
                illustrator: detail.and_then(|d| d.illustrator.clone()),
                pokedex_number: detail.and_then(|d| d.dex_id.first().copied()),
                default_finish,
                image_url,
                visual_hash: None,
            }
        })
        .collect();

    // Include EN-only cards (e.g. promos / secret cards missing from TCGdex FR) so sets stay 100% complete.
    if let Some(en_set) = en {
        for brief in &en_set.cards {
            if seen_local_ids.contains(brief.local_id.as_str()) {
                continue;
            }
            let detail = card_details_by_id.get(&brief.id);
            let name_jp = jp_names_by_local_id.get(&brief.local_id).cloned();
            let rarity = detail
                .and_then(|d| d.rarity.clone())
                .filter(|r| !r.is_empty())
                .unwrap_or_else(|| "Promo".into());
            let default_finish =
                infer_default_finish(&rarity, detail.and_then(|d| d.variants.as_ref()));
            let image_url = brief
                .image
                .as_ref()
                .filter(|s| !s.is_empty())
                .or_else(|| detail.and_then(|d| d.image.as_ref()).filter(|s| !s.is_empty()))
                .map(|base| format!("{base}/high.webp"));
            cards.push(Card {
                id: format!("pkmn-{}", brief.id),
                game: TcgGame::Pokemon,
                set_id: set_id.clone(),
                number: format!("{}/{official_count}", brief.local_id),
                name_fr: brief.name.clone(),
                name_en: brief.name.clone(),
                name_jp,
                rarity,
                illustrator: detail.and_then(|d| d.illustrator.clone()),
                pokedex_number: detail.and_then(|d| d.dex_id.first().copied()),
                default_finish,
                image_url,
                visual_hash: None,
            });
        }
    }

    let total_cards = fr_total.max(en_total).max(cards.len() as u32);
    let card_set = CardSet {
        id: set_id,
        game: TcgGame::Pokemon,
        code: fr.id.to_ascii_uppercase(),
        name_fr: fr.name.clone(),
        name_en: en.map(|e| e.name.clone()).unwrap_or_else(|| fr.name.clone()),
        series: fr
            .serie
            .as_ref()
            .map(|s| s.name.clone())
            .filter(|s| !s.is_empty())
            .unwrap_or_else(|| "Pokémon TCG".into()),
        total_cards,
        release_date: fr
            .release_date
            .as_deref()
            .and_then(|d| NaiveDate::parse_from_str(d, "%Y-%m-%d").ok()),
    };

    (card_set, cards)
}

fn infer_default_finish(rarity: &str, variants: Option<&TcgDexVariants>) -> CardFinish {
    let r = rarity.to_ascii_lowercase();
    if r.contains("special illustration") || r.contains("alt") || r.contains("hyper") {
        return CardFinish::AltArt;
    }
    if r.contains("secret") || r.contains("gold") {
        return CardFinish::SecretRare;
    }
    if r.contains("illustration") || r.contains("full art") || r.contains("ultra") {
        return CardFinish::FullArt;
    }
    if let Some(v) = variants {
        if v.w_promo {
            return CardFinish::StampedPromo;
        }
        if v.holo && !v.normal {
            return CardFinish::Holo;
        }
    }
    if r.contains("holo") {
        CardFinish::Holo
    } else {
        CardFinish::Normal
    }
}

pub struct TcgDexClient {
    http: reqwest::Client,
    base_url: String,
}

impl Default for TcgDexClient {
    fn default() -> Self {
        Self::new(TCGDEX_API_BASE.to_string())
    }
}

impl TcgDexClient {
    pub fn new(base_url: String) -> Self {
        let http = reqwest::Client::builder()
            .user_agent("PriceDex-Importer/0.1 (Rust offline catalog builder)")
            .build()
            .expect("failed to build reqwest client");
        Self { http, base_url }
    }

    pub async fn list_sets(&self, lang: &str) -> Result<Vec<TcgDexSetBrief>, ImporterError> {
        let url = format!("{}/{}/sets", self.base_url, lang);
        Ok(self.http.get(&url).send().await?.error_for_status()?.json().await?)
    }

    pub async fn get_set(&self, lang: &str, set_id: &str) -> Result<TcgDexSetDetail, ImporterError> {
        let url = format!("{}/{}/sets/{}", self.base_url, lang, set_id);
        Ok(self.http.get(&url).send().await?.error_for_status()?.json().await?)
    }

    pub async fn get_card(&self, lang: &str, card_id: &str) -> Result<TcgDexCardDetail, ImporterError> {
        let url = format!("{}/{}/cards/{}", self.base_url, lang, card_id);
        Ok(self.http.get(&url).send().await?.error_for_status()?.json().await?)
    }

    pub async fn download_image_bytes(&self, url: &str) -> Result<Vec<u8>, ImporterError> {
        let bytes = self.http.get(url).send().await?.error_for_status()?.bytes().await?;
        Ok(bytes.to_vec())
    }

    /// Imports a single Pokémon TCG set in FR + EN (+ optional JP fallback), writing into `db`.
    pub async fn import_set_into_db(
        &self,
        db: &PriceDexDb,
        set_id: &str,
        fetch_card_details: bool,
        compute_visual_hashes: bool,
    ) -> Result<ImportStats, ImporterError> {
        let fr_set = self.get_set("fr", set_id).await?;
        let en_set = self.get_set("en", set_id).await.ok();
        let jp_set = self.get_set("ja", set_id).await.ok();

        let jp_names_by_local_id: HashMap<String, String> = jp_set
            .map(|j| {
                j.cards
                    .into_iter()
                    .map(|c| (c.local_id, c.name))
                    .collect()
            })
            .unwrap_or_default();

        let mut details_map = HashMap::new();
        if fetch_card_details {
            let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(16));
            let mut set = tokio::task::JoinSet::new();
            for brief in &fr_set.cards {
                let http = self.http.clone();
                let url = format!("{}/fr/cards/{}", self.base_url, brief.id);
                let id = brief.id.clone();
                let sem = sem.clone();
                set.spawn(async move {
                    let _permit = sem.acquire_owned().await.ok()?;
                    let resp = http.get(&url).send().await.ok()?;
                    if !resp.status().is_success() {
                        return None;
                    }
                    let detail = resp.json::<TcgDexCardDetail>().await.ok()?;
                    Some((id, detail))
                });
            }
            while let Some(res) = set.join_next().await {
                if let Ok(Some((id, detail))) = res {
                    details_map.insert(id, detail);
                }
            }
        }

        let (card_set, mut cards) = merge_tcgdex_set(
            &fr_set,
            en_set.as_ref(),
            &jp_names_by_local_id,
            &details_map,
        );

        db.upsert_set(&card_set)?;

        let mut stats = ImportStats {
            sets_imported: 1,
            cards_imported: 0,
            hashes_computed: 0,
        };

        if compute_visual_hashes {
            let sem = std::sync::Arc::new(tokio::sync::Semaphore::new(16));
            let mut set = tokio::task::JoinSet::new();
            for (idx, card) in cards.iter().enumerate() {
                let Some(url) = card.image_url.clone() else {
                    continue;
                };
                // low.webp donne le même dHash 9×8 en 10× moins de bande passante.
                let fast_url = url.replace("/high.webp", "/low.webp");
                let http = self.http.clone();
                let sem = sem.clone();
                set.spawn(async move {
                    let _permit = sem.acquire_owned().await.ok()?;
                    let resp = http.get(&fast_url).send().await.ok()?;
                    if !resp.status().is_success() {
                        return None;
                    }
                    let bytes = resp.bytes().await.ok()?;
                    let hash = pricedex_vision::compute_dhash_from_flat_bytes(&bytes).ok()?;
                    Some((idx, hash))
                });
            }
            while let Some(res) = set.join_next().await {
                if let Ok(Some((idx, hash))) = res {
                    cards[idx].visual_hash = Some(hash);
                    stats.hashes_computed += 1;
                }
            }
        }

        for card in &cards {
            db.upsert_card(card)?;
            stats.cards_imported += 1;
        }

        Ok(stats)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn merges_fr_en_jp_tcgdex_payloads_into_sqlite() {
        let fr_json = r#"{
            "id": "sv03.5",
            "name": "151",
            "releaseDate": "2023-09-22",
            "serie": { "name": "Écarlate et Violet" },
            "cardCount": { "official": 165, "total": 207 },
            "cards": [
                { "id": "sv03.5-199", "localId": "199", "name": "Dracaufeu ex", "image": "https://assets.tcgdex.net/fr/sv/sv03.5/199" }
            ]
        }"#;
        let en_json = r#"{
            "id": "sv03.5",
            "name": "Scarlet & Violet—151",
            "cardCount": { "official": 165, "total": 207 },
            "cards": [
                { "id": "sv03.5-199", "localId": "199", "name": "Charizard ex", "image": "https://assets.tcgdex.net/en/sv/sv03.5/199" },
                { "id": "sv03.5-208", "localId": "208", "name": "Mew ex Promo", "image": "https://assets.tcgdex.net/en/sv/sv03.5/208" }
            ]
        }"#;
        let detail_json = r#"{
            "id": "sv03.5-199",
            "localId": "199",
            "name": "Dracaufeu ex",
            "rarity": "Special Illustration Rare",
            "illustrator": "miki kudo",
            "dexId": [6],
            "variants": { "holo": true, "normal": false }
        }"#;

        let fr: TcgDexSetDetail = serde_json::from_str(fr_json).unwrap();
        let en: TcgDexSetDetail = serde_json::from_str(en_json).unwrap();
        let detail: TcgDexCardDetail = serde_json::from_str(detail_json).unwrap();

        let mut jp = HashMap::new();
        jp.insert("199".to_string(), "リザードンex".to_string());
        let mut details = HashMap::new();
        details.insert(detail.id.clone(), detail);

        let (set, cards) = merge_tcgdex_set(&fr, Some(&en), &jp, &details);
        assert_eq!(set.id, "pkmn-sv03.5");
        assert_eq!(set.name_en, "Scarlet & Violet—151");
        assert_eq!(cards.len(), 2);
        assert_eq!(cards[0].name_fr, "Dracaufeu ex");
        assert_eq!(cards[0].name_en, "Charizard ex");
        assert_eq!(cards[0].name_jp.as_deref(), Some("リザードンex"));
        assert_eq!(cards[0].number, "199/165");
        assert_eq!(cards[0].default_finish, CardFinish::AltArt);
        assert_eq!(cards[0].pokedex_number, Some(6));
        assert_eq!(cards[1].id, "pkmn-sv03.5-208");
        assert_eq!(cards[1].name_en, "Mew ex Promo");

        let db = PriceDexDb::open_in_memory().unwrap();
        db.upsert_set(&set).unwrap();
        for c in &cards {
            db.upsert_card(c).unwrap();
        }
        let found = db.search_cards("リザードンex", 5).unwrap();
        assert_eq!(found.len(), 1);
        assert_eq!(found[0].id, "pkmn-sv03.5-199");
    }
}
