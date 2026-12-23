//! Cartes coréennes et chinoises, ajoutées à la demande (`packs.json`, `pack-kr.json`…).
//!
//! Ces cartes ont leurs propres fiches. Livrées à tout le monde, elles alourdiraient l'app et noieraient les
//! recherches de ceux qui n'en ont pas : l'utilisateur ajoute la langue qu'il collectionne. Celle dont sa
//! collection a besoin (sauvegarde restaurée, autre appareil) revient d'elle-même.

use std::collections::HashMap;

use pricedex_domain::{language_prefix, CardLanguage};
use rusqlite::{params, Connection, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::catalog_update::{put_cards, put_sealed, put_sets, rebuild_search, CardUpdate, SealedUpdate, SetUpdate, USER_REFS};
use crate::{DbError, PriceDexDb};

pub const LANGUAGE_PACK_VERSION: u32 = 1;

/// Langues dont les cartes s'ajoutent à la demande.
pub const PACK_LANGUAGES: [CardLanguage; 3] = [CardLanguage::Kr, CardLanguage::Tw, CardLanguage::Zh];

/// Toutes les cartes d'une langue, dans le format des mises à jour du catalogue.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct LanguagePack {
    #[serde(rename = "v")]
    pub version: u32,
    pub language: String,
    /// Change dès que le contenu change.
    pub revision: String,
    pub sets: Vec<SetUpdate>,
    pub cards: Vec<CardUpdate>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub sealed: Vec<SealedUpdate>,
}

/// Ce qu'on peut ajouter (`packs.json`), lu avant de télécharger quoi que ce soit.
#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct PackIndex {
    #[serde(rename = "v")]
    pub version: u32,
    pub packs: Vec<PackInfo>,
}

#[derive(Debug, Clone, Default, PartialEq, Serialize, Deserialize)]
pub struct PackInfo {
    pub language: String,
    pub revision: String,
    /// Nom du fichier à télécharger, à côté de `packs.json`.
    pub file: String,
    /// Fichier des cotes propres à ces cartes, pour une langue qui en a.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub prices: Option<String>,
    pub sets: u32,
    pub cards: u32,
    #[serde(default)]
    pub sealed: u32,
}

fn revision_key(language: CardLanguage) -> String {
    format!("language_pack_{}", language.as_str())
}

/// « pkmn-kr- » → « pkmn-kr-% ». Les fiches d'une langue commencent toutes ainsi, extensions et scellés compris.
fn like(language: CardLanguage) -> Result<String, DbError> {
    language_prefix(language)
        .filter(|_| PACK_LANGUAGES.contains(&language))
        .map(|prefix| format!("{prefix}%"))
        .ok_or_else(|| DbError::CorruptData(format!("pas de cartes à part pour la langue {}", language.as_str())))
}

/// Relie chaque extension à la japonaise dont elle reprend au moins la moitié des cartes : l'app lui emprunte son logo.
fn link_sets(conn: &Connection, like: &str) -> Result<(), DbError> {
    conn.execute("DELETE FROM set_twins WHERE set_id LIKE ?1", params![like])?;
    conn.execute(
        "INSERT INTO set_twins (set_id, twin_id) \
         SELECT set_id, twin_set FROM ( \
             SELECT c.set_id, j.set_id AS twin_set, COUNT(*) AS shared, \
                    ROW_NUMBER() OVER (PARTITION BY c.set_id ORDER BY COUNT(*) DESC, j.set_id) AS place \
             FROM card_twins t JOIN cards c ON c.id = t.card_id JOIN cards j ON j.id = t.twin_id \
             WHERE t.card_id LIKE ?1 GROUP BY c.set_id, j.set_id) AS best \
         WHERE place = 1 AND shared * 2 >= (SELECT COUNT(*) FROM cards WHERE cards.set_id = best.set_id)",
        params![like],
    )?;
    Ok(())
}

/// Retire les fiches d'une langue que l'utilisateur ne suit pas, et que `kept` ne garde pas non plus.
fn drop_unfollowed(conn: &Connection, like: &str, kept: Option<&LanguagePack>) -> Result<(), DbError> {
    conn.execute_batch(
        "CREATE TEMP TABLE IF NOT EXISTS pack_kept (id TEXT PRIMARY KEY); DELETE FROM temp.pack_kept;",
    )?;
    {
        let mut keep = conn.prepare("INSERT OR IGNORE INTO temp.pack_kept (id) VALUES (?1)")?;
        for id in kept.iter().flat_map(|p| {
            let cards = p.cards.iter().map(|c| &c.id);
            cards.chain(p.sealed.iter().map(|s| &s.id)).chain(p.sets.iter().map(|s| &s.id))
        }) {
            keep.execute(params![id])?;
        }
    }
    for table in USER_REFS {
        conn.execute(&format!("INSERT OR IGNORE INTO temp.pack_kept SELECT catalog_id FROM {table}"), [])?;
    }
    for (table, id) in [
        ("cards", "id"),
        ("sealed_products", "id"),
        ("card_twins", "card_id"),
        ("price_quotes", "catalog_id"),
        ("finish_quotes", "catalog_id"),
        ("market_refs", "catalog_id"),
    ] {
        conn.execute(
            &format!("DELETE FROM {table} WHERE {id} LIKE ?1 AND {id} NOT IN (SELECT id FROM temp.pack_kept)"),
            params![like],
        )?;
    }
    conn.execute(
        "DELETE FROM card_sets WHERE id LIKE ?1 AND id NOT IN (SELECT id FROM temp.pack_kept) \
         AND id NOT IN (SELECT set_id FROM cards) \
         AND id NOT IN (SELECT set_id FROM sealed_products WHERE set_id IS NOT NULL) \
         AND id NOT IN (SELECT target_set_id FROM binders WHERE target_set_id IS NOT NULL)",
        params![like],
    )?;
    conn.execute("DELETE FROM temp.pack_kept", [])?;
    Ok(())
}

impl PriceDexDb {
    /// Révision des cartes de cette langue, si elles ont été ajoutées.
    pub fn language_pack_revision(&self, language: CardLanguage) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        conn.query_row("SELECT value FROM schema_meta WHERE key = ?1", params![revision_key(language)], |r| r.get(0))
            .optional()
            .map_err(DbError::from)
    }

    /// Ajoute ou met à jour les cartes d'une langue, dans une transaction unique. Renvoie leur nombre.
    pub fn apply_language_pack(&self, pack: &LanguagePack) -> Result<usize, DbError> {
        if pack.version > LANGUAGE_PACK_VERSION {
            return Err(DbError::CorruptData(format!(
                "cartes {} prévues pour une version plus récente de l'app ({})",
                pack.language, pack.version
            )));
        }
        let language = CardLanguage::from_str_code(&pack.language)
            .ok_or_else(|| DbError::CorruptData(format!("langue inconnue : {}", pack.language)))?;
        let like = like(language)?;
        let prefix = like.trim_end_matches('%');
        // Un fichier mal construit ne doit pas toucher aux autres cartes.
        let mut ids = pack.cards.iter().map(|c| &c.id).chain(pack.sets.iter().map(|s| &s.id));
        if pack.cards.is_empty() || ids.any(|id| !id.starts_with(prefix)) {
            return Err(DbError::CorruptData(format!("cartes {} inutilisables", pack.language)));
        }
        if self.language_pack_revision(language)?.as_deref() == Some(pack.revision.as_str()) {
            return Ok(pack.cards.len());
        }
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        put_sets(&tx, &pack.sets)?;
        put_cards(&tx, &pack.cards)?;
        put_sealed(&tx, &pack.sealed)?;
        {
            tx.execute("DELETE FROM card_twins WHERE card_id LIKE ?1", params![like])?;
            let mut link = tx.prepare("INSERT OR REPLACE INTO card_twins (card_id, twin_id) VALUES (?1, ?2)")?;
            for card in &pack.cards {
                if let Some(twin) = &card.twin {
                    link.execute(params![card.id, twin])?;
                }
            }
        }
        drop_unfollowed(&tx, &like, Some(pack))?;
        link_sets(&tx, &like)?;
        rebuild_search(&tx)?;
        tx.execute(
            "INSERT OR REPLACE INTO schema_meta (key, value) VALUES (?1, ?2)",
            params![revision_key(language), pack.revision],
        )?;
        // Ses cotes, si elle en a, sont à relire.
        tx.execute("DELETE FROM schema_meta WHERE key = ?1", params![crate::feed::stamp_key(Some(language.as_str()))])?;
        tx.commit()?;
        Ok(pack.cards.len())
    }

    pub fn apply_language_pack_json(&self, json: &str) -> Result<usize, DbError> {
        let pack: LanguagePack = serde_json::from_str(json).map_err(|e| DbError::CorruptData(e.to_string()))?;
        self.apply_language_pack(&pack)
    }

    /// Retire les cartes d'une langue, sauf celles que l'utilisateur possède, souhaite, suit ou a vendues.
    pub fn remove_language_pack(&self, language: CardLanguage) -> Result<(), DbError> {
        let like = like(language)?;
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        drop_unfollowed(&tx, &like, None)?;
        rebuild_search(&tx)?;
        tx.execute("DELETE FROM schema_meta WHERE key = ?1", params![revision_key(language)])?;
        tx.commit()?;
        Ok(())
    }

    /// Langues dont l'utilisateur a des cartes que le catalogue ne connaît pas encore.
    pub fn missing_pack_languages(&self) -> Result<Vec<CardLanguage>, DbError> {
        let conn = self.lock()?;
        let mut missing = Vec::new();
        for language in PACK_LANGUAGES {
            let like = like(language)?;
            for table in USER_REFS {
                let mut stmt = conn.prepare(&format!(
                    "SELECT 1 FROM {table} WHERE catalog_id LIKE ?1 AND catalog_id NOT IN (SELECT id FROM cards) \
                     AND catalog_id NOT IN (SELECT id FROM sealed_products) LIMIT 1"
                ))?;
                if stmt.exists(params![like])? {
                    missing.push(language);
                    break;
                }
            }
        }
        Ok(missing)
    }

    /// Carte japonaise de même dessin, pour une carte coréenne ou chinoise.
    pub fn japanese_twin(&self, card_id: &str) -> Result<Option<String>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            "SELECT t.twin_id FROM card_twins t JOIN cards c ON c.id = t.twin_id WHERE t.card_id = ?1",
            params![card_id],
            |r| r.get(0),
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Extension japonaise d'origine de chaque extension coréenne ou taïwanaise installée, quand il y en a une.
    pub fn japanese_set_twins(&self) -> Result<HashMap<String, String>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare("SELECT set_id, twin_id FROM set_twins")?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect::<Result<_, _>>().map_err(DbError::from)
    }

    /// Cartes coréennes et chinoises de même dessin que cette carte japonaise.
    pub fn asian_twins(&self, japanese_id: &str) -> Result<Vec<String>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            "SELECT t.card_id FROM card_twins t JOIN cards c ON c.id = t.card_id WHERE t.twin_id = ?1 ORDER BY t.card_id",
        )?;
        let rows = stmt.query_map(params![japanese_id], |r| r.get(0))?;
        rows.collect::<Result<_, _>>().map_err(DbError::from)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::Utc;
    use pricedex_domain::{CardCondition, CardFinish, CollectionEntry, Currency, ItemKind};

    fn card(id: &str, set: &str, name: &str, twin: Option<&str>) -> CardUpdate {
        CardUpdate {
            id: id.into(),
            set_id: Some(set.into()),
            number: Some("001/102".into()),
            name_fr: Some(name.into()),
            name_en: Some(name.into()),
            name_jp: Some("레디바".into()),
            twin: twin.map(Into::into),
            ..Default::default()
        }
    }

    fn set(id: &str) -> SetUpdate {
        SetUpdate { id: id.into(), code: "SV7".into(), name_fr: "Stellar Miracle".into(), name_en: "Stellar Miracle".into(), series: "Corée · SV".into(), total_cards: 2, release_date: None }
    }

    fn pack(revision: &str) -> LanguagePack {
        LanguagePack {
            version: 1,
            language: "KR".into(),
            revision: revision.into(),
            sets: vec![set("pkmn-kr-SV7"), set("pkmn-kr-SV8")],
            cards: vec![
                card("pkmn-kr-SV7-001", "pkmn-kr-SV7", "Coxy", Some("pkmn-jp-SV7-001")),
                card("pkmn-kr-SV7-002", "pkmn-kr-SV7", "Coxyclaque", None),
                card("pkmn-kr-SV8-001", "pkmn-kr-SV8", "Pikachu", None),
            ],
            sealed: Vec::new(),
        }
    }

    fn owned(catalog_id: &str) -> CollectionEntry {
        let now = Utc::now();
        CollectionEntry {
            id: format!("e-{catalog_id}"),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: catalog_id.into(),
            language: CardLanguage::Kr,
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
        let japanese = LanguagePack { cards: vec![card("pkmn-jp-SV7-001", "pkmn-jp-SV7", "Coxy", None)], ..Default::default() };
        let conn = db.lock().unwrap();
        put_sets(&conn, &[set("pkmn-jp-SV7")]).unwrap();
        put_cards(&conn, &japanese.cards).unwrap();
        drop(conn);
        db
    }

    #[test]
    fn a_language_is_added_searched_and_linked_to_its_japanese_twins() {
        let db = catalog();
        assert_eq!(db.apply_language_pack(&pack("r1")).unwrap(), 3);
        assert_eq!(db.language_pack_revision(CardLanguage::Kr).unwrap().as_deref(), Some("r1"));
        assert_eq!(db.japanese_twin("pkmn-kr-SV7-001").unwrap().as_deref(), Some("pkmn-jp-SV7-001"));
        assert_eq!(db.asian_twins("pkmn-jp-SV7-001").unwrap(), ["pkmn-kr-SV7-001"]);
        assert_eq!(db.japanese_set_twins().unwrap(), HashMap::from([("pkmn-kr-SV7".into(), "pkmn-jp-SV7".into())]));
        let found = db.search_cards("coxyclaque", 10).unwrap();
        assert_eq!(found.iter().map(|c| c.id.as_str()).collect::<Vec<_>>(), ["pkmn-kr-SV7-002"]);
    }

    #[test]
    fn removing_a_language_keeps_what_the_user_owns() {
        let db = catalog();
        db.apply_language_pack(&pack("r1")).unwrap();
        db.upsert_collection_entry(&owned("pkmn-kr-SV7-002")).unwrap();
        db.remove_language_pack(CardLanguage::Kr).unwrap();
        assert_eq!(db.language_pack_revision(CardLanguage::Kr).unwrap(), None);
        assert!(db.get_card_by_id("pkmn-kr-SV7-002").unwrap().is_some());
        assert!(db.get_card_by_id("pkmn-kr-SV7-001").unwrap().is_none());
        assert!(db.get_card_by_id("pkmn-jp-SV7-001").unwrap().is_some());
        let sets: Vec<String> = db.list_sets(None).unwrap().into_iter().map(|s| s.id).collect();
        assert_eq!(sets, ["pkmn-jp-SV7", "pkmn-kr-SV7"]);
        assert_eq!(db.missing_pack_languages().unwrap(), []);
    }

    #[test]
    fn a_new_revision_drops_the_cards_it_no_longer_has() {
        let db = catalog();
        db.apply_language_pack(&pack("r1")).unwrap();
        db.upsert_collection_entry(&owned("pkmn-kr-SV7-002")).unwrap();
        let mut next = pack("r2");
        next.cards.retain(|c| c.id == "pkmn-kr-SV7-001");
        next.sets.truncate(1);
        db.apply_language_pack(&next).unwrap();
        assert!(db.get_card_by_id("pkmn-kr-SV8-001").unwrap().is_none());
        assert!(db.get_card_by_id("pkmn-kr-SV7-002").unwrap().is_some(), "carte possédée");
        assert!(db.list_sets(None).unwrap().iter().all(|s| s.id != "pkmn-kr-SV8"));
    }

    #[test]
    fn a_restored_collection_asks_for_the_language_it_misses() {
        let db = catalog();
        db.upsert_collection_entry(&owned("pkmn-kr-SV7-002")).unwrap();
        assert_eq!(db.missing_pack_languages().unwrap(), [CardLanguage::Kr]);
        db.apply_language_pack(&pack("r1")).unwrap();
        assert_eq!(db.missing_pack_languages().unwrap(), []);
    }

    #[test]
    fn a_file_that_would_touch_other_cards_is_refused() {
        let db = catalog();
        let mut wrong = pack("r1");
        wrong.cards.push(card("pkmn-base1-4", "pkmn-base1", "Dracaufeu", None));
        assert!(db.apply_language_pack(&wrong).is_err());
        assert!(db.apply_language_pack(&LanguagePack { version: 9, ..pack("r1") }).is_err());
        assert!(db.apply_language_pack(&LanguagePack { language: "FR".into(), ..pack("r1") }).is_err());
        assert!(db.apply_language_pack(&LanguagePack { cards: Vec::new(), ..pack("r1") }).is_err());
        assert!(db.get_card_by_id("pkmn-kr-SV7-001").unwrap().is_none());
    }
}
