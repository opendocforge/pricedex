//! Mise à jour du catalogue sans nouvelle version de l'app (`catalog-update.json`).
//!
//! Le catalogue livré avec l'app est figé à la compilation. Ce fichier, publié chaque jour sur la
//! branche `price-feed`, contient tout ce qui a changé depuis : nouvelles extensions et cartes
//! (avec leur empreinte pour le scanner), noms et raretés corrigés, nouveaux scellés, et cartes qui
//! figuraient deux fois. Il est cumulatif : seul le dernier compte.

use std::collections::{BTreeMap, HashMap};

use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::{DbError, PriceDexDb};

pub const CATALOG_UPDATE_VERSION: u32 = 1;
pub(crate) const REVISION_KEY: &str = "catalog_revision";

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct CatalogUpdate {
    #[serde(rename = "v")]
    pub version: u32,
    /// Change dès que le contenu change ; l'app ne télécharge rien tant qu'elle a la même.
    pub revision: String,
    #[serde(default)]
    pub sets: Vec<SetUpdate>,
    #[serde(default)]
    pub cards: Vec<CardUpdate>,
    /// Rareté → cartes dont le catalogue livré ne la connaît pas.
    #[serde(default)]
    pub rarities: BTreeMap<String, Vec<String>>,
    #[serde(default)]
    pub sealed: Vec<SealedUpdate>,
    /// Extensions en double : identifiant retiré → identifiant gardé.
    #[serde(default)]
    pub merged_sets: BTreeMap<String, String>,
    /// Cartes en double : identifiant retiré → identifiant gardé.
    #[serde(default)]
    pub merged_cards: BTreeMap<String, String>,
    /// Scellés retirés : ceux qui étaient des cartes à l'unité, et ceux que Cardmarket seul avait avant
    /// TCGplayer. Identifiant retiré → carte ou scellé qui le remplace.
    #[serde(default, skip_serializing_if = "BTreeMap::is_empty")]
    pub moved_sealed: BTreeMap<String, String>,
}

/// Extension nouvelle ou corrigée, toujours complète.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct SetUpdate {
    #[serde(rename = "i")]
    pub id: String,
    #[serde(rename = "c")]
    pub code: String,
    #[serde(rename = "f")]
    pub name_fr: String,
    #[serde(rename = "e")]
    pub name_en: String,
    #[serde(rename = "s")]
    pub series: String,
    #[serde(rename = "t")]
    pub total_cards: u32,
    #[serde(rename = "d", default, skip_serializing_if = "Option::is_none")]
    pub release_date: Option<String>,
}

/// Carte nouvelle (tous les champs utiles) ou corrigée (seulement ce qui change).
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct CardUpdate {
    #[serde(rename = "i")]
    pub id: String,
    #[serde(rename = "s", default, skip_serializing_if = "Option::is_none")]
    pub set_id: Option<String>,
    #[serde(rename = "n", default, skip_serializing_if = "Option::is_none")]
    pub number: Option<String>,
    #[serde(rename = "f", default, skip_serializing_if = "Option::is_none")]
    pub name_fr: Option<String>,
    #[serde(rename = "e", default, skip_serializing_if = "Option::is_none")]
    pub name_en: Option<String>,
    #[serde(rename = "j", default, skip_serializing_if = "Option::is_none")]
    pub name_jp: Option<String>,
    #[serde(rename = "r", default, skip_serializing_if = "Option::is_none")]
    pub rarity: Option<String>,
    #[serde(rename = "a", default, skip_serializing_if = "Option::is_none")]
    pub illustrator: Option<String>,
    #[serde(rename = "d", default, skip_serializing_if = "Option::is_none")]
    pub pokedex_number: Option<u32>,
    #[serde(rename = "h", default, skip_serializing_if = "Option::is_none")]
    pub finish: Option<String>,
    #[serde(rename = "u", default, skip_serializing_if = "Option::is_none")]
    pub image_url: Option<String>,
    #[serde(rename = "v", default, skip_serializing_if = "Option::is_none")]
    pub visual_hash: Option<String>,
    /// Empreinte de l'illustration pour le scanner (64 octets, en hexadécimal).
    #[serde(rename = "g", default, skip_serializing_if = "Option::is_none")]
    pub signature: Option<String>,
    /// Carte japonaise de même dessin (cartes coréennes et chinoises).
    #[serde(rename = "w", default, skip_serializing_if = "Option::is_none")]
    pub twin: Option<String>,
}

impl CardUpdate {
    /// Assez de champs pour créer la carte si elle est absente.
    pub fn is_complete(&self) -> bool {
        self.set_id.is_some() && self.number.is_some() && self.name_fr.is_some() && self.name_en.is_some()
    }
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct SealedUpdate {
    #[serde(rename = "i")]
    pub id: String,
    #[serde(rename = "s", default, skip_serializing_if = "Option::is_none")]
    pub set_id: Option<String>,
    #[serde(rename = "f")]
    pub name_fr: String,
    #[serde(rename = "e")]
    pub name_en: String,
    #[serde(rename = "c")]
    pub category: String,
    #[serde(rename = "b", default, skip_serializing_if = "Option::is_none")]
    pub ean_barcode: Option<String>,
    #[serde(rename = "l")]
    pub language: String,
}

/// Ce que l'application d'une mise à jour a changé.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct CatalogUpdateStats {
    pub cards_added: usize,
    pub cards_changed: usize,
    pub cards_merged: usize,
    pub sealed_added: usize,
}

/// Tables de l'utilisateur qui désignent une carte ou un scellé.
pub(crate) const USER_REFS: &[&str] = &["collection_entries", "wishlist_items", "price_alerts", "sold_entries"];

/// Fait suivre la collection, les souhaits, les alertes et les ventes vers la fiche gardée quand la
/// leur a été fusionnée (sauvegarde ou autre appareil resté à l'ancien catalogue).
pub(crate) fn follow_merged_cards(conn: &Connection) -> Result<usize, DbError> {
    let mut moved = 0;
    for table in USER_REFS {
        // OR IGNORE : la même carte déjà souhaitée sous ses deux fiches n'en garde qu'une.
        moved += conn.execute(
            &format!(
                "UPDATE OR IGNORE {table} SET catalog_id = \
                 (SELECT new_id FROM catalog_aliases WHERE old_id = catalog_id) \
                 WHERE catalog_id IN (SELECT old_id FROM catalog_aliases)"
            ),
            [],
        )?;
    }
    // Un scellé devenu carte change aussi de nature ; un scellé remplacé par un autre, non.
    for table in ["collection_entries", "price_alerts", "sold_entries"] {
        conn.execute(
            &format!(
                "UPDATE {table} SET item_kind = 'card' WHERE item_kind = 'sealed' \
                 AND catalog_id IN (SELECT a.new_id FROM catalog_aliases a JOIN cards c ON c.id = a.new_id)"
            ),
            [],
        )?;
    }
    conn.execute(
        "DELETE FROM wishlist_items WHERE catalog_id IN (SELECT old_id FROM catalog_aliases)",
        [],
    )?;
    conn.execute(
        "UPDATE binders SET target_set_id = (SELECT new_id FROM catalog_aliases WHERE old_id = target_set_id) \
         WHERE target_set_id IN (SELECT old_id FROM catalog_aliases)",
        [],
    )?;
    Ok(moved)
}

/// Retire les fiches en double connues, après avoir fait suivre ce qui les désignait.
pub(crate) fn drop_merged_cards(conn: &Connection) -> Result<usize, DbError> {
    follow_merged_cards(conn)?;
    // La fiche gardée n'a pas encore de cote : elle reprend celles de son double, historique compris.
    let orphans: Vec<(String, String)> = conn
        .prepare(
            "SELECT a.old_id, a.new_id FROM catalog_aliases a \
             WHERE EXISTS (SELECT 1 FROM price_quotes q WHERE q.item_kind = 'card' AND q.catalog_id = a.old_id) \
             AND NOT EXISTS (SELECT 1 FROM price_quotes q WHERE q.item_kind = 'card' AND q.catalog_id = a.new_id)",
        )?
        .query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?
        .collect::<Result<_, _>>()?;
    for (old, new) in orphans {
        conn.execute(
            "UPDATE price_quotes SET catalog_id = ?2 WHERE item_kind = 'card' AND catalog_id = ?1",
            params![old, new],
        )?;
    }
    conn.execute(
        "UPDATE card_twins SET twin_id = (SELECT new_id FROM catalog_aliases WHERE old_id = twin_id) \
         WHERE twin_id IN (SELECT old_id FROM catalog_aliases)",
        [],
    )?;
    for table in ["market_refs", "finish_quotes"] {
        conn.execute(
            &format!(
                "UPDATE OR IGNORE {table} SET catalog_id = \
                 (SELECT new_id FROM catalog_aliases WHERE old_id = catalog_id) \
                 WHERE catalog_id IN (SELECT old_id FROM catalog_aliases)"
            ),
            [],
        )?;
    }
    for table in ["price_quotes WHERE item_kind = 'card' AND", "finish_quotes WHERE item_kind = 'card' AND", "market_refs WHERE"] {
        conn.execute(&format!("DELETE FROM {table} catalog_id IN (SELECT old_id FROM catalog_aliases)"), [])?;
    }
    for table in ["price_quotes WHERE item_kind = 'sealed' AND catalog_id", "sealed_products WHERE id"] {
        conn.execute(&format!("DELETE FROM {table} IN (SELECT old_id FROM catalog_aliases)"), [])?;
    }
    let dropped = conn.execute("DELETE FROM cards WHERE id IN (SELECT old_id FROM catalog_aliases)", [])?;
    // Une carte restée dans l'extension retirée suit vers celle qui la remplace.
    conn.execute(
        "UPDATE cards SET set_id = (SELECT new_id FROM catalog_aliases WHERE old_id = set_id) \
         WHERE set_id IN (SELECT old_id FROM catalog_aliases)",
        [],
    )?;
    conn.execute(
        "UPDATE sealed_products SET set_id = (SELECT new_id FROM catalog_aliases WHERE old_id = set_id) \
         WHERE set_id IN (SELECT old_id FROM catalog_aliases)",
        [],
    )?;
    conn.execute("DELETE FROM card_sets WHERE id IN (SELECT old_id FROM catalog_aliases)", [])?;
    Ok(dropped)
}

/// Reconstruit l'index de recherche d'un coup en SQL (rapide même pour 60 000 cartes).
pub(crate) fn rebuild_search(conn: &Connection) -> Result<(), DbError> {
    conn.execute("DELETE FROM main.cards_fts", [])?;
    conn.execute(
        "INSERT INTO main.cards_fts (card_id, name_fr, name_en, name_jp, number, set_code, illustrator, rarity) \
         SELECT c.id, c.name_fr, c.name_en, COALESCE(c.name_jp, ''), c.number, \
                COALESCE(s.code, ''), COALESCE(c.illustrator, ''), c.rarity \
         FROM main.cards c LEFT JOIN main.card_sets s ON s.id = c.set_id",
        [],
    )?;
    Ok(())
}

/// Ajoute ou corrige des extensions.
pub(crate) fn put_sets(conn: &Connection, sets: &[SetUpdate]) -> Result<(), DbError> {
    let mut stmt = conn.prepare(
        "INSERT INTO card_sets (id, game, code, name_fr, name_en, series, total_cards, release_date) \
         VALUES (?1, 'pokemon', ?2, ?3, ?4, ?5, ?6, ?7) ON CONFLICT(id) DO UPDATE SET \
         code = excluded.code, name_fr = excluded.name_fr, name_en = excluded.name_en, \
         series = excluded.series, total_cards = excluded.total_cards, \
         release_date = COALESCE(excluded.release_date, release_date)",
    )?;
    for s in sets {
        stmt.execute(params![s.id, s.code, s.name_fr, s.name_en, s.series, s.total_cards, s.release_date])?;
    }
    Ok(())
}

/// Ajoute des cartes, ou corrige ce qui change sur celles qui existent. Renvoie (ajoutées, corrigées).
pub(crate) fn put_cards(conn: &Connection, cards: &[CardUpdate]) -> Result<(usize, usize), DbError> {
    let mut change = conn.prepare(
        "UPDATE cards SET set_id = COALESCE(?2, set_id), number = COALESCE(?3, number), \
         name_fr = COALESCE(?4, name_fr), name_en = COALESCE(?5, name_en), \
         name_jp = COALESCE(?6, name_jp), rarity = COALESCE(?7, rarity), \
         illustrator = COALESCE(?8, illustrator), pokedex_number = COALESCE(?9, pokedex_number), \
         default_finish = COALESCE(?10, default_finish), image_url = COALESCE(?11, image_url), \
         visual_hash = COALESCE(?12, visual_hash) WHERE id = ?1",
    )?;
    let mut add = conn.prepare(
        "INSERT INTO cards (id, game, set_id, number, name_fr, name_en, name_jp, rarity, illustrator, \
         pokedex_number, default_finish, image_url, visual_hash) \
         SELECT ?1, 'pokemon', ?2, ?3, ?4, ?5, ?6, COALESCE(?7, 'Inconnue'), ?8, ?9, \
         COALESCE(?10, 'normal'), ?11, ?12 WHERE EXISTS (SELECT 1 FROM card_sets WHERE id = ?2)",
    )?;
    let mut keep_vector = conn.prepare(
        "INSERT INTO card_vectors (card_id, vector) VALUES (?1, ?2) \
         ON CONFLICT(card_id) DO UPDATE SET vector = excluded.vector",
    )?;
    let (mut added, mut changed) = (0, 0);
    for c in cards {
        let cells = params![
            c.id, c.set_id, c.number, c.name_fr, c.name_en, c.name_jp, c.rarity, c.illustrator,
            c.pokedex_number, c.finish, c.image_url, c.visual_hash
        ];
        if change.execute(cells)? > 0 {
            changed += 1;
        } else if c.is_complete() {
            added += add.execute(cells)?;
        }
        if let Some(vector) = c.signature.as_deref().and_then(from_hex) {
            keep_vector.execute(params![c.id, vector])?;
        }
    }
    Ok((added, changed))
}

/// Ajoute ou corrige des scellés ; une extension inconnue les laisse sans extension.
pub(crate) fn put_sealed(conn: &Connection, sealed: &[SealedUpdate]) -> Result<usize, DbError> {
    let mut stmt = conn.prepare(
        "INSERT INTO sealed_products (id, game, set_id, name_fr, name_en, category, ean_barcode, language) \
         VALUES (?1, 'pokemon', (SELECT id FROM card_sets WHERE id = ?2), ?3, ?4, ?5, ?6, ?7) \
         ON CONFLICT(id) DO UPDATE SET name_fr = excluded.name_fr, name_en = excluded.name_en, \
         category = excluded.category, language = excluded.language, set_id = COALESCE(excluded.set_id, set_id), \
         ean_barcode = COALESCE(excluded.ean_barcode, ean_barcode)",
    )?;
    let mut added = 0;
    for s in sealed {
        added += stmt.execute(params![s.id, s.set_id, s.name_fr, s.name_en, s.category, s.ean_barcode, s.language])?;
    }
    Ok(added)
}

fn from_hex(text: &str) -> Option<Vec<u8>> {
    let (pairs, rest) = text.as_bytes().as_chunks::<2>();
    if !rest.is_empty() {
        return None;
    }
    pairs.iter().map(|pair| u8::from_str_radix(std::str::from_utf8(pair).ok()?, 16).ok()).collect()
}

pub fn to_hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

impl PriceDexDb {
    /// Révision de la dernière mise à jour appliquée, si le catalogue en a reçu une.
    pub fn catalog_revision(&self) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        conn.query_row("SELECT value FROM schema_meta WHERE key = ?1", params![REVISION_KEY], |r| r.get(0))
            .optional()
            .map_err(DbError::from)
    }

    pub fn apply_catalog_update_json(&self, json: &str) -> Result<CatalogUpdateStats, DbError> {
        let update: CatalogUpdate = serde_json::from_str(json).map_err(|e| DbError::CorruptData(e.to_string()))?;
        self.apply_catalog_update(&update)
    }

    /// Applique une mise à jour dans une transaction unique : tout ou rien.
    pub fn apply_catalog_update(&self, update: &CatalogUpdate) -> Result<CatalogUpdateStats, DbError> {
        if update.version > CATALOG_UPDATE_VERSION {
            return Err(DbError::CorruptData(format!(
                "mise à jour du catalogue prévue pour une version plus récente de l'app ({})",
                update.version
            )));
        }
        if self.catalog_revision()?.as_deref() == Some(update.revision.as_str()) {
            return Ok(CatalogUpdateStats::default());
        }
        let mut stats = CatalogUpdateStats::default();
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        {
            put_sets(&tx, &update.sets)?;
            (stats.cards_added, stats.cards_changed) = put_cards(&tx, &update.cards)?;
            let mut rarity_stmt = tx.prepare("UPDATE cards SET rarity = ?2 WHERE id = ?1")?;
            for (rarity, cards) in &update.rarities {
                for id in cards {
                    stats.cards_changed += rarity_stmt.execute(params![id, rarity])?;
                }
            }
            stats.sealed_added = put_sealed(&tx, &update.sealed)?;

            tx.execute("DELETE FROM catalog_aliases", [])?;
            let mut alias = tx.prepare("INSERT OR REPLACE INTO catalog_aliases (old_id, new_id) VALUES (?1, ?2)")?;
            // Un double n'est retiré que si la fiche gardée existe bien : jamais de carte perdue.
            let mut kept_card = tx.prepare("SELECT 1 FROM cards WHERE id = ?1")?;
            let mut kept_sealed = tx.prepare("SELECT 1 FROM sealed_products WHERE id = ?1")?;
            let mut kept_set = tx.prepare("SELECT 1 FROM card_sets WHERE id = ?1")?;
            for (old, new) in &update.merged_cards {
                if old != new && kept_card.exists(params![new])? {
                    alias.execute(params![old, new])?;
                }
            }
            for (old, new) in &update.moved_sealed {
                if old != new && (kept_card.exists(params![new])? || kept_sealed.exists(params![new])?) {
                    alias.execute(params![old, new])?;
                }
            }
            for (old, new) in &update.merged_sets {
                if old != new && kept_set.exists(params![new])? {
                    alias.execute(params![old, new])?;
                }
            }
        }
        stats.cards_merged = drop_merged_cards(&tx)?;
        rebuild_search(&tx)?;
        tx.execute(
            "INSERT INTO schema_meta (key, value) VALUES (?1, ?2) \
             ON CONFLICT(key) DO UPDATE SET value = excluded.value",
            params![REVISION_KEY, update.revision],
        )?;
        tx.execute(
            "INSERT OR REPLACE INTO schema_meta (key, value) VALUES (?1, '1')",
            params![crate::feed::NEW_CARDS_KEY],
        )?;
        tx.commit()?;
        Ok(stats)
    }

    /// Fiche gardée d'une carte fusionnée (identifiant venu d'un appareil à l'ancien catalogue).
    pub(crate) fn merged_into(&self, id: &str) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        conn.query_row("SELECT new_id FROM catalog_aliases WHERE old_id = ?1", params![id], |r| r.get(0))
            .optional()
            .map_err(DbError::from)
    }

    /// Empreintes visuelles reçues avec les mises à jour, à ajouter à l'index du scanner.
    pub fn card_vectors(&self) -> Result<HashMap<String, Vec<u8>>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare("SELECT card_id, vector FROM card_vectors")?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect::<Result<_, _>>().map_err(DbError::from)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use pricedex_domain::{
        Card, CardCondition, CardFinish, CardLanguage, CardSet, CollectionEntry, Currency, ItemKind, SealedCategory,
        SealedProduct, TcgGame,
    };

    fn set(id: &str, name: &str) -> CardSet {
        CardSet {
            id: id.into(),
            game: TcgGame::Pokemon,
            code: "ADV1".into(),
            name_fr: name.into(),
            name_en: name.into(),
            series: "Japon".into(),
            total_cards: 2,
            release_date: None,
        }
    }

    fn card(id: &str, set_id: &str, name: &str) -> Card {
        Card {
            id: id.into(),
            game: TcgGame::Pokemon,
            set_id: set_id.into(),
            number: "1/55".into(),
            name_fr: name.into(),
            name_en: name.into(),
            name_jp: None,
            rarity: "Inconnue".into(),
            illustrator: None,
            pokedex_number: None,
            default_finish: CardFinish::Normal,
            image_url: None,
            visual_hash: None,
        }
    }

    fn owned(id: &str, catalog_id: &str) -> CollectionEntry {
        let now = Utc::now();
        CollectionEntry {
            id: id.into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: catalog_id.into(),
            language: CardLanguage::Jp,
            finish: CardFinish::Normal,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: None,
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        }
    }

    fn catalog() -> PriceDexDb {
        let db = PriceDexDb::open_in_memory().unwrap();
        db.upsert_set(&set("jp-ADV1", "拡張パック")).unwrap();
        db.upsert_set(&set("jp-tcg1", "ADV Expansion Pack")).unwrap();
        db.upsert_card(&card("jp-ADV1-1", "jp-ADV1", "ドガース")).unwrap();
        db.upsert_card(&card("jp-tcg-10", "jp-tcg1", "Koffing")).unwrap();
        db.upsert_card(&card("jp-tcg-11", "jp-tcg1", "Weezing")).unwrap();
        db
    }

    fn update() -> CatalogUpdate {
        CatalogUpdate {
            version: 1,
            revision: "r1".into(),
            sets: vec![SetUpdate {
                id: "jp-M9".into(),
                code: "M9".into(),
                name_fr: "Nouvelle".into(),
                name_en: "New".into(),
                series: "Japon".into(),
                total_cards: 1,
                release_date: Some("2027-01-15".into()),
            }],
            cards: vec![
                CardUpdate {
                    id: "jp-ADV1-1".into(),
                    name_fr: Some("Smogo".into()),
                    name_en: Some("Koffing".into()),
                    ..Default::default()
                },
                CardUpdate {
                    id: "jp-M9-1".into(),
                    set_id: Some("jp-M9".into()),
                    number: Some("1/80".into()),
                    name_fr: Some("Feunnec".into()),
                    name_en: Some("Fennekin".into()),
                    signature: Some("7f00".into()),
                    ..Default::default()
                },
                // Correction d'une carte inconnue de ce catalogue : ignorée.
                CardUpdate { id: "absente".into(), name_fr: Some("?".into()), ..Default::default() },
            ],
            rarities: BTreeMap::from([("Rare".into(), vec!["jp-ADV1-1".into()])]),
            sealed: vec![SealedUpdate {
                id: "jp-sealed-1".into(),
                set_id: Some("jp-M9".into()),
                name_fr: "Display".into(),
                name_en: "Booster Box".into(),
                category: "booster_box".into(),
                ean_barcode: None,
                language: "JP".into(),
            }],
            merged_sets: BTreeMap::from([("jp-tcg1".into(), "jp-ADV1".into())]),
            merged_cards: BTreeMap::from([
                ("jp-tcg-10".into(), "jp-ADV1-1".into()),
                ("jp-tcg-99".into(), "fiche-inconnue".into()),
            ]),
            moved_sealed: BTreeMap::from([("jp-sealed-7".into(), "jp-M9-1".into())]),
        }
    }

    #[test]
    fn a_new_set_a_merge_and_a_correction_reach_the_phone() {
        let db = catalog();
        db.upsert_collection_entry(&owned("e1", "jp-tcg-10")).unwrap();
        db.toggle_wishlist("jp-tcg-10", CardLanguage::Jp, None).unwrap();
        db.toggle_wishlist("jp-ADV1-1", CardLanguage::Jp, None).unwrap();

        let stats = db.apply_catalog_update(&update()).unwrap();
        assert_eq!((stats.cards_added, stats.cards_merged, stats.sealed_added), (1, 1, 1));
        assert_eq!(db.catalog_revision().unwrap().as_deref(), Some("r1"));

        // L'exemplaire et le souhait suivent la fiche gardée, le double n'existe plus.
        assert_eq!(db.list_collection_entries(None).unwrap()[0].catalog_id, "jp-ADV1-1");
        assert_eq!(db.list_wishlist().unwrap().len(), 1);
        let kept = db.get_card("jp-tcg-10").unwrap().expect("l'ancien identifiant mène à la fiche gardée");
        assert_eq!((kept.id.as_str(), kept.name_fr.as_str(), kept.rarity.as_str()), ("jp-ADV1-1", "Smogo", "Rare"));
        // La carte sans équivalent n'est pas perdue : elle change d'extension.
        assert_eq!(db.get_card("jp-tcg-11").unwrap().unwrap().set_id, "jp-ADV1");
        assert!(db.list_sets(None).unwrap().iter().all(|s| s.id != "jp-tcg1"));
        // Nouvelle carte : cherchable et reconnue par le scanner.
        assert_eq!(db.search_cards("Feunnec", 5).unwrap().len(), 1);
        assert_eq!(db.card_vectors().unwrap()["jp-M9-1"], vec![0x7f, 0]);

        // Deuxième téléchargement identique : rien à faire.
        assert_eq!(db.apply_catalog_update(&update()).unwrap(), CatalogUpdateStats::default());
    }

    #[test]
    fn an_old_catalog_or_an_old_device_cannot_bring_the_double_back() {
        let old = catalog();
        old.upsert_collection_entry(&owned("e1", "jp-tcg-10")).unwrap();
        let from_other_phone = old.export_sync_entries_json().unwrap();
        let backup = old.export_user_backup().unwrap();

        let db = catalog();
        db.apply_catalog_update(&update()).unwrap();
        db.merge_sync_entries_json(&from_other_phone).unwrap();
        assert_eq!(db.list_collection_entries(None).unwrap()[0].catalog_id, "jp-ADV1-1");

        let restored = catalog();
        restored.apply_catalog_update(&update()).unwrap();
        restored.restore_user_backup(&backup).unwrap();
        assert_eq!(restored.list_collection_entries(None).unwrap()[0].catalog_id, "jp-ADV1-1");

        // Nouvelle version de l'app : son catalogue livré contient encore les doubles.
        let path = std::env::temp_dir().join(format!("pepite-catalogue-{}.db", std::process::id()));
        let snapshot = PriceDexDb::open_file(&path).unwrap();
        for s in [set("jp-ADV1", "拡張パック"), set("jp-tcg1", "ADV Expansion Pack")] {
            snapshot.upsert_set(&s).unwrap();
        }
        snapshot.upsert_card(&card("jp-ADV1-1", "jp-ADV1", "ドガース")).unwrap();
        snapshot.upsert_card(&card("jp-tcg-10", "jp-tcg1", "Koffing")).unwrap();
        drop(snapshot);
        db.merge_catalog_from_path(&path).unwrap();
        for ext in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{ext}", path.display()));
        }
        assert!(db.list_sets(None).unwrap().iter().all(|s| s.id != "jp-tcg1"));
        // Les corrections de noms sont à reprendre : la révision est oubliée.
        assert_eq!(db.catalog_revision().unwrap(), None);
    }

    #[test]
    fn a_card_filed_among_sealed_products_becomes_a_card() {
        let with_misfiled = || {
            let db = catalog();
            let sealed = SealedProduct {
                id: "jp-sealed-7".into(),
                game: TcgGame::Pokemon,
                set_id: None,
                name_fr: "Feunnec".into(),
                name_en: "Fennekin".into(),
                category: SealedCategory::Tin,
                ean_barcode: None,
                language: CardLanguage::Jp,
                msrp_eur_cents: None,
            };
            db.upsert_sealed_product(&sealed).unwrap();
            db
        };
        let old = with_misfiled();
        old.upsert_collection_entry(&CollectionEntry { item_kind: ItemKind::Sealed, ..owned("e1", "jp-sealed-7") }).unwrap();
        let backup = old.export_user_backup().unwrap();
        old.apply_catalog_update(&update()).unwrap();

        let restored = with_misfiled();
        restored.apply_catalog_update(&update()).unwrap();
        restored.restore_user_backup(&backup).unwrap();
        for db in [old, restored] {
            let entry = db.list_collection_entries(None).unwrap().remove(0);
            assert_eq!((entry.catalog_id.as_str(), entry.item_kind), ("jp-M9-1", ItemKind::Card));
            assert!(db.list_sealed_products().unwrap().iter().all(|s| s.id != "jp-sealed-7"));
        }
    }

    #[test]
    fn a_sealed_replaced_by_its_twin_stays_a_sealed() {
        let db = catalog();
        let add = |id: &str, name: &str| SealedUpdate {
            id: id.into(),
            set_id: None,
            name_fr: name.into(),
            name_en: name.into(),
            category: "tin".into(),
            ean_barcode: None,
            language: "FR".into(),
        };
        let first = CatalogUpdate { sealed: vec![add("sealed-cm5", "Oddish Tin")], ..update() };
        db.apply_catalog_update(&first).unwrap();
        db.upsert_collection_entry(&CollectionEntry { item_kind: ItemKind::Sealed, ..owned("e1", "sealed-cm5") }).unwrap();

        // Le lendemain : la vraie fiche est arrivée, et une langue mal devinée est corrigée.
        let japanese = SealedUpdate { language: "JP".into(), ..add("sealed-77", "Oddish Tin") };
        let next = CatalogUpdate {
            revision: "r2".into(),
            sealed: vec![japanese],
            moved_sealed: BTreeMap::from([("sealed-cm5".into(), "sealed-77".into())]),
            ..update()
        };
        db.apply_catalog_update(&next).unwrap();
        let entry = db.list_collection_entries(None).unwrap().remove(0);
        assert_eq!((entry.catalog_id.as_str(), entry.item_kind), ("sealed-77", ItemKind::Sealed));
        let sealed = db.list_sealed_products().unwrap();
        assert!(sealed.iter().all(|s| s.id != "sealed-cm5"));

        let french = CatalogUpdate { revision: "r3".into(), sealed: vec![add("sealed-77", "Oddish Tin")], ..update() };
        db.apply_catalog_update(&french).unwrap();
        let kept = db.list_sealed_products().unwrap().into_iter().find(|s| s.id == "sealed-77").unwrap();
        assert_eq!(kept.language, CardLanguage::Fr);
    }

    #[test]
    fn a_format_from_the_future_changes_nothing() {
        let db = catalog();
        let next = CatalogUpdate { version: CATALOG_UPDATE_VERSION + 1, ..update() };
        assert!(db.apply_catalog_update(&next).is_err());
        assert_eq!(db.get_card("jp-ADV1-1").unwrap().unwrap().name_fr, "ドガース");
    }
}
