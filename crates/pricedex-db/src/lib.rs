pub mod catalog_update;
pub mod collection_import;
pub mod csv_io;
pub mod features;
pub mod backup;
pub mod feed;
pub mod market;
pub mod multitcg;
pub mod schema;
pub mod seed;

use std::collections::HashMap;
use std::path::Path;
use std::sync::{Arc, Mutex};

use chrono::{DateTime, NaiveDate, Utc};
use pricedex_domain::{
    all_foreign_names, AlertDirection, Binder, BinderMode, BinderProgress, Card, CardCondition, CardFinish,
    CardLanguage, CardSet, CollectionEntry, Currency, GradedInfo, GradingCompany, ItemKind,
    PriceAlert, PriceQuote, PriceSource, SealedCategory, SealedProduct, SyncEntry, TcgGame,
};
use rusqlite::{params, Connection, OptionalExtension};
use thiserror::Error;

#[derive(Debug, Error)]
pub enum DbError {
    #[error("sqlite error: {0}")]
    Sqlite(#[from] rusqlite::Error),
    #[error("csv error: {0}")]
    Csv(String),
    #[error("invalid stored data: {0}")]
    CorruptData(String),
    #[error("mutex poisoned")]
    LockPoisoned,
}

impl From<csv::Error> for DbError {
    fn from(value: csv::Error) -> Self {
        Self::Csv(value.to_string())
    }
}

/// Thread-safe handle to the offline-first PriceDex SQLite database.
#[derive(Clone)]
pub struct PriceDexDb {
    conn: Arc<Mutex<Connection>>,
}

impl PriceDexDb {
    pub fn open_file<P: AsRef<Path>>(path: P) -> Result<Self, DbError> {
        let conn = Connection::open(path)?;
        conn.busy_timeout(std::time::Duration::from_secs(5))?;
        conn.pragma_update(None, "journal_mode", "WAL")?;
        conn.pragma_update(None, "synchronous", "NORMAL")?;
        Self::init(conn)
    }

    pub fn open_in_memory() -> Result<Self, DbError> {
        let conn = Connection::open_in_memory()?;
        Self::init(conn)
    }

    fn init(conn: Connection) -> Result<Self, DbError> {
        conn.execute_batch(schema::MIGRATION_V1)?;
        // Migration idempotente v0.6.0 : frais réels (port / commissions) sur ventes
        let _ = conn.execute(
            "ALTER TABLE sold_entries ADD COLUMN fees_cents INTEGER NOT NULL DEFAULT 0",
            [],
        );
        // Migration idempotente v0.13.0 : devise de l'échange (les anciens étaient tous en euros).
        let _ = conn.execute(
            "ALTER TABLE trade_history ADD COLUMN currency TEXT NOT NULL DEFAULT 'EUR'",
            [],
        );
        // Migration idempotente v0.14.0 : alerte déjà signalée pour le franchissement en cours.
        let _ = conn.execute(
            "ALTER TABLE price_alerts ADD COLUMN notified INTEGER NOT NULL DEFAULT 0",
            [],
        );
        // Migration idempotente v0.14.0 : versions imprimées d'une carte.
        let _ = conn.execute("ALTER TABLE market_refs ADD COLUMN versions TEXT", []);
        // Migration idempotente v0.14.1 : adresse d'une carte sur Cardmarket.
        let _ = conn.execute("ALTER TABLE market_refs ADD COLUMN cm_path TEXT", []);
        conn.execute(
            "INSERT OR IGNORE INTO schema_meta(key, value) VALUES ('schema_version', '1')",
            [],
        )?;
        Ok(Self {
            conn: Arc::new(Mutex::new(conn)),
        })
    }

    fn lock(&self) -> Result<std::sync::MutexGuard<'_, Connection>, DbError> {
        self.conn.lock().map_err(|_| DbError::LockPoisoned)
    }

    pub fn upsert_set(&self, set: &CardSet) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute(
            r#"
            INSERT INTO card_sets (id, game, code, name_fr, name_en, series, total_cards, release_date)
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
            ON CONFLICT(id) DO UPDATE SET
                game = excluded.game,
                code = excluded.code,
                name_fr = excluded.name_fr,
                name_en = excluded.name_en,
                series = excluded.series,
                total_cards = excluded.total_cards,
                release_date = excluded.release_date
            "#,
            params![
                set.id,
                set.game.as_str(),
                set.code,
                set.name_fr,
                set.name_en,
                set.series,
                set.total_cards,
                set.release_date.map(|d| d.to_string()),
            ],
        )?;
        Ok(())
    }

    pub fn get_set(&self, set_id: &str) -> Result<Option<CardSet>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
             FROM card_sets WHERE id = ?1",
            params![set_id],
            row_to_set,
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_sets(&self, game: Option<TcgGame>) -> Result<Vec<CardSet>, DbError> {
        self.list_sets_filtered(game.as_ref().map(TcgGame::as_str))
    }

    /// Lists sets filtered by game code: `"pokemon"` (International FR/EN only), `"pokemon_jp"`
    /// (Japanese Pokémon sets only), `"one_piece"`, `"lorcana"`, or `None` (all sets, Intl first).
    pub fn list_sets_filtered(&self, filter: Option<&str>) -> Result<Vec<CardSet>, DbError> {
        let conn = self.lock()?;
        let mut results = Vec::new();
        let sql = match filter {
            Some("pokemon") => {
                "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
                 FROM card_sets \
                 WHERE game = 'pokemon' AND id NOT LIKE 'pkmn-jp-%' \
                 ORDER BY COALESCE(release_date, '') DESC, name_fr ASC"
            }
            Some("pokemon_jp") => {
                "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
                 FROM card_sets \
                 WHERE game = 'pokemon' AND id LIKE 'pkmn-jp-%' \
                 ORDER BY COALESCE(release_date, '') DESC, name_fr ASC"
            }
            Some("one_piece") => {
                "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
                 FROM card_sets \
                 WHERE game = 'one_piece' \
                 ORDER BY COALESCE(release_date, '') DESC, name_fr ASC"
            }
            Some("lorcana") => {
                "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
                 FROM card_sets \
                 WHERE game = 'lorcana' \
                 ORDER BY COALESCE(release_date, '') DESC, name_fr ASC"
            }
            _ => {
                "SELECT id, game, code, name_fr, name_en, series, total_cards, release_date \
                 FROM card_sets \
                 ORDER BY CASE WHEN id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END, \
                          COALESCE(release_date, '') DESC, name_fr ASC"
            }
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = stmt.query_map([], row_to_set)?;
        for row in rows {
            results.push(row?);
        }
        Ok(results)
    }

    pub fn upsert_card(&self, card: &Card) -> Result<(), DbError> {
        let conn = self.lock()?;
        let hash_hex = card.visual_hash.map(|h| format!("{h:016x}"));
        conn.execute(
            r#"
            INSERT INTO cards (
                id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                illustrator, pokedex_number, default_finish, image_url, visual_hash
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13)
            ON CONFLICT(id) DO UPDATE SET
                game = excluded.game,
                set_id = excluded.set_id,
                number = excluded.number,
                name_fr = excluded.name_fr,
                name_en = excluded.name_en,
                name_jp = COALESCE(excluded.name_jp, cards.name_jp),
                rarity = excluded.rarity,
                illustrator = COALESCE(excluded.illustrator, cards.illustrator),
                pokedex_number = COALESCE(excluded.pokedex_number, cards.pokedex_number),
                default_finish = excluded.default_finish,
                image_url = COALESCE(excluded.image_url, cards.image_url),
                visual_hash = COALESCE(excluded.visual_hash, cards.visual_hash)
            "#,
            params![
                card.id,
                card.game.as_str(),
                card.set_id,
                card.number,
                card.name_fr,
                card.name_en,
                card.name_jp,
                card.rarity,
                card.illustrator,
                card.pokedex_number,
                card.default_finish.as_str(),
                card.image_url,
                hash_hex,
            ],
        )?;

        let set_code: String = conn
            .query_row(
                "SELECT code FROM card_sets WHERE id = ?1",
                params![card.set_id],
                |r| r.get(0),
            )
            .optional()?
            .unwrap_or_default();

        conn.execute("DELETE FROM cards_fts WHERE card_id = ?1", params![card.id])?;
        conn.execute(
            r#"
            INSERT INTO cards_fts (card_id, name_fr, name_en, name_jp, number, set_code, illustrator, rarity)
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
            "#,
            params![
                card.id,
                card.name_fr,
                card.name_en,
                card.name_jp.as_deref().unwrap_or(""),
                card.number,
                set_code,
                card.illustrator.as_deref().unwrap_or(""),
                card.rarity,
            ],
        )?;
        Ok(())
    }

    /// Carte du catalogue. L'identifiant d'une fiche en double, retirée depuis, mène à celle qui la
    /// remplace.
    pub fn get_card(&self, card_id: &str) -> Result<Option<Card>, DbError> {
        if let Some(card) = self.find_card(card_id)? {
            return Ok(Some(card));
        }
        match self.merged_into(card_id)? {
            Some(kept) => self.find_card(&kept),
            None => Ok(None),
        }
    }

    fn find_card(&self, card_id: &str) -> Result<Option<Card>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards WHERE id = ?1
            "#,
            params![card_id],
            row_to_card,
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Cartes (empreinte visuelle connue) qui partagent le nom anglais ou le numéro de Pokédex de
    /// `card` : les candidates pour « la même illustration dans une autre langue ».
    pub fn cards_sharing_name_or_dex(&self, card: &Card) -> Result<Vec<Card>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE id <> ?1
              AND visual_hash IS NOT NULL
              AND (lower(name_en) = lower(?2) OR (?3 IS NOT NULL AND pokedex_number = ?3))
            "#,
        )?;
        let rows = stmt.query_map(params![card.id, card.name_en, card.pokedex_number], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Adresse d'une image de carte pour chaque extension (sert à retrouver le logo de l'extension).
    pub fn sample_image_url_by_set(&self) -> Result<HashMap<String, String>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            "SELECT set_id, MIN(image_url) FROM cards WHERE image_url != '' GROUP BY set_id",
        )?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, String>(1)?)))?;
        rows.collect::<Result<HashMap<_, _>, _>>().map_err(DbError::from)
    }

    /// Instant offline full-text search across FR/EN/JP names, card numbers, set codes, and illustrators.
    pub fn search_cards(&self, query: &str, limit: usize) -> Result<Vec<Card>, DbError> {
        self.search_cards_by_game(query, None, limit)
    }

    /// Game-filtered offline search with safe FTS5 prefix matching, `LIKE` fallback, and
    /// value-prioritized default browsing when `query` is empty.
    pub fn search_cards_by_game(
        &self,
        query: &str,
        game: Option<TcgGame>,
        limit: usize,
    ) -> Result<Vec<Card>, DbError> {
        self.search_cards_filtered(query, game.as_ref().map(TcgGame::as_str), limit)
    }

    /// Extended offline search supporting `"pokemon"` (Intl FR/EN only), `"pokemon_jp"`
    /// (Japanese Pokémon only), `"one_piece"`, `"lorcana"`, or `None` (all games, Intl first).
    pub fn search_cards_filtered(
        &self,
        query: &str,
        filter: Option<&str>,
        limit: usize,
    ) -> Result<Vec<Card>, DbError> {
        let conn = self.lock()?;
        let trimmed = query.trim();
        let limit_i64 = limit.max(1) as i64;
        let filter_clause = match filter {
            Some("pokemon") => "c.game = 'pokemon' AND c.set_id NOT LIKE 'pkmn-jp-%'",
            Some("pokemon_jp") => "c.game = 'pokemon' AND c.set_id LIKE 'pkmn-jp-%'",
            Some("one_piece") => "c.game = 'one_piece'",
            Some("lorcana") => "c.game = 'lorcana'",
            _ => "1=1",
        };

        if trimmed.is_empty() {
            let sql = format!(
                r#"
                SELECT c.id, c.game, c.set_id, c.number, c.name_fr, c.name_en, c.name_jp, c.rarity,
                       c.illustrator, c.pokedex_number, c.default_finish, c.image_url, c.visual_hash
                FROM cards c
                LEFT JOIN (
                    SELECT catalog_id, MAX(price_cents) AS best_eur
                    FROM price_quotes
                    WHERE item_kind = 'card' AND currency = 'EUR'
                    GROUP BY catalog_id
                ) pq ON pq.catalog_id = c.id
                WHERE {filter_clause}
                ORDER BY
                    CASE WHEN c.image_url IS NOT NULL AND c.image_url != '' THEN 0 ELSE 1 END,
                    CASE WHEN c.set_id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END,
                    COALESCE(pq.best_eur, 0) DESC,
                    c.set_id DESC,
                    CAST(c.number AS INTEGER),
                    c.number
                LIMIT ?1
                "#
            );
            let mut stmt = conn.prepare(&sql)?;
            let rows = stmt.query_map(params![limit_i64], row_to_card)?;
            return rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from);
        }

        // Build safe FTS5 prefix tokens (strip FTS operators/quotes so punctuation never errors).
        let tokens: Vec<String> = trimmed
            .split_whitespace()
            .map(|tok| tok.replace(['"', '*', '^', '(', ')'], ""))
            .filter(|tok| !tok.is_empty())
            .map(|tok| format!("\"{tok}\"*"))
            .collect();

        // Rien sous ce nom en français, anglais ou japonais : peut-être « Glurak » ou « Poción ».
        for fts_query in std::iter::once(tokens.join(" ")).chain(foreign_name_query(trimmed)) {
            if tokens.is_empty() {
                break;
            }
            let sql = format!(
                r#"
                SELECT c.id, c.game, c.set_id, c.number, c.name_fr, c.name_en, c.name_jp, c.rarity,
                       c.illustrator, c.pokedex_number, c.default_finish, c.image_url, c.visual_hash
                FROM cards_fts f
                JOIN cards c ON c.id = f.card_id
                WHERE cards_fts MATCH ?1
                  AND ({filter_clause})
                ORDER BY
                    CASE WHEN c.image_url IS NOT NULL AND c.image_url != '' THEN 0 ELSE 1 END,
                    CASE WHEN c.set_id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END,
                    bm25(cards_fts)
                LIMIT ?2
                "#
            );
            let mut stmt = conn.prepare(&sql)?;
            if let Ok(rows) = stmt.query_map(params![fts_query, limit_i64], row_to_card) {
                let collected: Vec<Card> = rows.collect::<Result<Vec<_>, _>>()?;
                if !collected.is_empty() {
                    return Ok(collected);
                }
            };
        }

        // Fallback substring search (e.g. partial card number "199/165", middle of a name, JP kana, etc.)
        let like_pat = format!("%{trimmed}%");
        let sql = format!(
            r#"
            SELECT c.id, c.game, c.set_id, c.number, c.name_fr, c.name_en, c.name_jp, c.rarity,
                   c.illustrator, c.pokedex_number, c.default_finish, c.image_url, c.visual_hash
            FROM cards c
            WHERE ({filter_clause})
              AND (
                  c.name_fr LIKE ?1 COLLATE NOCASE
                  OR c.name_en LIKE ?1 COLLATE NOCASE
                  OR COALESCE(c.name_jp, '') LIKE ?1 COLLATE NOCASE
                  OR c.number LIKE ?1 COLLATE NOCASE
                  OR c.set_id LIKE ?1 COLLATE NOCASE
                  OR COALESCE(c.illustrator, '') LIKE ?1 COLLATE NOCASE
              )
            ORDER BY
                CASE WHEN c.image_url IS NOT NULL AND c.image_url != '' THEN 0 ELSE 1 END,
                CASE WHEN c.set_id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END,
                c.set_id DESC,
                CAST(c.number AS INTEGER)
            LIMIT ?2
            "#
        );
        let mut stmt = conn.prepare(&sql)?;
        let rows = stmt.query_map(params![like_pat, limit_i64], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn list_cards_with_visual_hashes(&self) -> Result<Vec<(Card, u64)>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE visual_hash IS NOT NULL
            "#,
        )?;
        let rows = stmt.query_map([], row_to_card)?;
        let mut out = Vec::new();
        for card in rows {
            let c = card?;
            if let Some(h) = c.visual_hash {
                out.push((c, h));
            }
        }
        Ok(out)
    }

    pub fn upsert_sealed_product(&self, product: &SealedProduct) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute(
            r#"
            INSERT INTO sealed_products (
                id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
            ON CONFLICT(id) DO UPDATE SET
                game = excluded.game,
                set_id = excluded.set_id,
                name_fr = excluded.name_fr,
                name_en = excluded.name_en,
                category = excluded.category,
                ean_barcode = excluded.ean_barcode,
                language = excluded.language,
                msrp_eur_cents = excluded.msrp_eur_cents
            "#,
            params![
                product.id,
                product.game.as_str(),
                product.set_id,
                product.name_fr,
                product.name_en,
                product.category.as_str(),
                product.ean_barcode,
                product.language.as_str(),
                product.msrp_eur_cents,
            ],
        )?;
        Ok(())
    }

    pub fn find_sealed_by_ean(&self, ean: &str) -> Result<Option<SealedProduct>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            r#"
            SELECT id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
            FROM sealed_products
            WHERE ean_barcode = ?1
            "#,
            params![ean.trim()],
            row_to_sealed,
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_sealed_products(&self) -> Result<Vec<SealedProduct>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
            FROM sealed_products
            ORDER BY COALESCE(msrp_eur_cents, 0) DESC, name_fr ASC
            "#,
        )?;
        let rows = stmt.query_map([], row_to_sealed)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn get_sealed_product(&self, sealed_id: &str) -> Result<Option<SealedProduct>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            r#"
            SELECT id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
            FROM sealed_products
            WHERE id = ?1
            "#,
            params![sealed_id],
            row_to_sealed,
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Returns the latest EUR price quote per sealed product ID in a single query.
    pub fn list_latest_sealed_prices_eur(&self) -> Result<std::collections::HashMap<String, i64>, DbError> {
        self.list_latest_sealed_prices(Currency::Eur)
    }

    /// Dernière cote de chaque scellé dans une devise (EUR : Cardmarket ; USD : TCGplayer).
    /// Le prix plancher, relevé juste avant la cote du jour, ne la remplace pas.
    pub fn list_latest_sealed_prices(
        &self,
        currency: Currency,
    ) -> Result<std::collections::HashMap<String, i64>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT catalog_id, price_cents
            FROM price_quotes
            WHERE item_kind = 'sealed' AND currency = ?1 AND source != 'cardmarket_floor_nm'
            ORDER BY recorded_at ASC
            "#,
        )?;
        let mut map = std::collections::HashMap::new();
        let rows = stmt.query_map(params![currency.as_str()], |r| {
            Ok((r.get::<_, String>(0)?, r.get::<_, i64>(1)?))
        })?;
        for row in rows {
            let (id, cents) = row?;
            if cents > 0 {
                map.insert(id, cents);
            }
        }
        Ok(map)
    }

    pub fn upsert_binder(&self, binder: &Binder) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute(
            r#"
            INSERT INTO binders (id, name, game, language, mode, target_set_id, target_illustrator, created_at)
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
            ON CONFLICT(id) DO UPDATE SET
                name = excluded.name,
                game = excluded.game,
                language = excluded.language,
                mode = excluded.mode,
                target_set_id = excluded.target_set_id,
                target_illustrator = excluded.target_illustrator
            "#,
            params![
                binder.id,
                binder.name,
                binder.game.as_str(),
                binder.language.as_str(),
                binder.mode.as_str(),
                binder.target_set_id,
                binder.target_illustrator,
                binder.created_at.to_rfc3339(),
            ],
        )?;
        Ok(())
    }

    pub fn list_binders(&self) -> Result<Vec<Binder>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            "SELECT id, name, game, language, mode, target_set_id, target_illustrator, created_at FROM binders ORDER BY created_at ASC",
        )?;
        let rows = stmt.query_map([], row_to_binder)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn binder_progress(&self, binder_id: &str) -> Result<Option<BinderProgress>, DbError> {
        let conn = self.lock()?;
        let binder: Option<Binder> = conn
            .query_row(
                "SELECT id, name, game, language, mode, target_set_id, target_illustrator, created_at FROM binders WHERE id = ?1",
                params![binder_id],
                row_to_binder,
            )
            .optional()?;

        let Some(binder) = binder else {
            return Ok(None);
        };

        let owned_unique: u32 = conn.query_row(
            "SELECT COUNT(DISTINCT catalog_id) FROM collection_entries WHERE binder_id = ?1 AND item_kind = 'card'",
            params![binder.id],
            |r| r.get(0),
        )?;

        let total_target: u32 = match (binder.mode, binder.target_set_id.as_deref(), binder.target_illustrator.as_deref()) {
            (BinderMode::MasterSet, Some(set_id), _) => conn
                .query_row(
                    "SELECT total_cards FROM card_sets WHERE id = ?1",
                    params![set_id],
                    |r| r.get(0),
                )
                .optional()?
                .unwrap_or(owned_unique),
            (BinderMode::Illustrator, _, Some(artist)) => conn.query_row(
                "SELECT COUNT(*) FROM cards WHERE illustrator = ?1",
                params![artist],
                |r| r.get(0),
            )?,
            (BinderMode::Pokedex, _, _) => 1025,
            _ => owned_unique,
        };

        let completion_percent = if total_target == 0 {
            0.0
        } else {
            ((owned_unique as f32 / total_target as f32) * 100.0).min(100.0)
        };

        Ok(Some(BinderProgress {
            binder_id: binder.id,
            owned_unique,
            total_target,
            completion_percent,
        }))
    }

    pub fn upsert_collection_entry(&self, entry: &CollectionEntry) -> Result<(), DbError> {
        write_collection_entry(&*self.lock()?, entry)
    }

    /// Enregistre plusieurs exemplaires d'un coup : tous, ou aucun si l'un d'eux échoue.
    pub fn upsert_collection_entries(&self, entries: &[CollectionEntry]) -> Result<(), DbError> {
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        for entry in entries {
            write_collection_entry(&tx, entry)?;
        }
        tx.commit()?;
        Ok(())
    }

    /// Anciens identifiants de fiches fusionnées -> fiche gardée.
    pub(crate) fn catalog_aliases(&self) -> Result<HashMap<String, String>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare("SELECT old_id, new_id FROM catalog_aliases")?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect::<Result<_, _>>().map_err(DbError::from)
    }

    /// Article du catalogue par numéro de produit ; `column` : `cm_product_id` ou `tcgplayer_id`.
    /// Un numéro 0 veut dire « ancien lien faux, le vrai est inconnu ».
    pub(crate) fn catalog_ids_by_product(&self, column: &'static str) -> Result<HashMap<i64, String>, DbError> {
        let conn = self.lock()?;
        let mut stmt =
            conn.prepare(&format!("SELECT {column}, catalog_id FROM market_refs WHERE {column} > 0"))?;
        let rows = stmt.query_map([], |r| Ok((r.get(0)?, r.get(1)?)))?;
        rows.collect::<Result<_, _>>().map_err(DbError::from)
    }

    /// Supprime une entrée et garde sa pierre tombale, pour que la suppression se propage
    /// aux autres appareils lors de la synchronisation cloud.
    pub fn delete_collection_entry(&self, entry_id: &str) -> Result<bool, DbError> {
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        let Some(entry) = load_collection_entry(&tx, entry_id)? else {
            return Ok(false);
        };
        tx.execute(
            "DELETE FROM collection_entries WHERE id = ?1",
            params![entry_id],
        )?;
        record_tombstone(&tx, &entry, Utc::now())?;
        tx.commit()?;
        Ok(true)
    }

    pub fn list_collection_entries(
        &self,
        binder_id: Option<&str>,
    ) -> Result<Vec<CollectionEntry>, DbError> {
        let conn = self.lock()?;
        let sql = match binder_id {
            Some(_) => {
                r#"
                SELECT id, binder_id, item_kind, catalog_id, language, finish, condition,
                       graded_company, graded_score, graded_cert, quantity,
                       purchase_price_cents, purchase_currency, acquired_at, notes, created_at, updated_at
                FROM collection_entries
                WHERE binder_id = ?1
                ORDER BY updated_at DESC
                "#
            }
            None => {
                r#"
                SELECT id, binder_id, item_kind, catalog_id, language, finish, condition,
                       graded_company, graded_score, graded_cert, quantity,
                       purchase_price_cents, purchase_currency, acquired_at, notes, created_at, updated_at
                FROM collection_entries
                ORDER BY updated_at DESC
                "#
            }
        };
        let mut stmt = conn.prepare(sql)?;
        let rows = if let Some(bid) = binder_id {
            stmt.query_map(params![bid], row_to_collection_entry)?
        } else {
            stmt.query_map([], row_to_collection_entry)?
        };
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn insert_price_quote(&self, quote: &PriceQuote) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute(
            r#"
            INSERT INTO price_quotes (
                item_kind, catalog_id, language, finish, graded_key,
                source, price_cents, currency, sales_30d, recorded_at
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10)
            "#,
            params![
                quote.item_kind.as_str(),
                quote.catalog_id,
                quote.language.as_str(),
                quote.finish.as_str(),
                quote.graded_key,
                quote.source.as_str(),
                quote.price_cents,
                quote.currency.as_str(),
                quote.sales_30d,
                quote.recorded_at.to_rfc3339(),
            ],
        )?;
        Ok(())
    }

    /// Retrieves the latest quote matching item + language + finish + optional graded key.
    /// Falls back to any finish in the same language if no exact finish quote exists.
    pub fn latest_price_quote(
        &self,
        item_kind: ItemKind,
        catalog_id: &str,
        language: CardLanguage,
        finish: CardFinish,
        graded_key: Option<&str>,
    ) -> Result<Option<PriceQuote>, DbError> {
        let conn = self.lock()?;
        let exact: Option<PriceQuote> = conn
            .query_row(
                r#"
                SELECT item_kind, catalog_id, language, finish, graded_key,
                       source, price_cents, currency, sales_30d, recorded_at
                FROM price_quotes
                WHERE item_kind = ?1
                  AND catalog_id = ?2
                  AND language = ?3
                  AND finish = ?4
                  AND ((?5 IS NULL AND graded_key IS NULL) OR graded_key = ?5)
                ORDER BY recorded_at DESC
                LIMIT 1
                "#,
                params![
                    item_kind.as_str(),
                    catalog_id,
                    language.as_str(),
                    finish.as_str(),
                    graded_key,
                ],
                row_to_price_quote,
            )
            .optional()?;

        if exact.is_some() {
            return Ok(exact);
        }

        // Cote propre à cette finition (ex. la reverse d'une carte normale), venue du flux. À défaut de
        // Cardmarket, son prix américain : la cote d'une autre version serait fausse.
        if graded_key.is_none() {
            let by_finish: Option<PriceQuote> = conn
                .query_row(
                    r#"
                    SELECT item_kind, catalog_id, language, finish, graded_key,
                           source, price_cents, currency, sales_30d, recorded_at
                    FROM finish_quotes
                    WHERE item_kind = ?1 AND catalog_id = ?2 AND language IN (?3, 'EN') AND finish = ?4
                    ORDER BY language = ?3 DESC, recorded_at DESC
                    LIMIT 1
                    "#,
                    params![
                        item_kind.as_str(),
                        catalog_id,
                        language.as_str(),
                        finish.as_str()
                    ],
                    row_to_price_quote,
                )
                .optional()?;
            if by_finish.is_some() {
                return Ok(by_finish);
            }
        }

        // Fallback: same language and graded_key, any finish.
        conn.query_row(
            r#"
            SELECT item_kind, catalog_id, language, finish, graded_key,
                   source, price_cents, currency, sales_30d, recorded_at
            FROM price_quotes
            WHERE item_kind = ?1
              AND catalog_id = ?2
              AND language = ?3
              AND ((?4 IS NULL AND graded_key IS NULL) OR graded_key = ?4)
            ORDER BY recorded_at DESC
            LIMIT 1
            "#,
            params![
                item_kind.as_str(),
                catalog_id,
                language.as_str(),
                graded_key,
            ],
            row_to_price_quote,
        )
        .optional()
        .map_err(DbError::from)
    }

    /// Cote affichée d'une carte non gradée : Cardmarket, sinon le marché américain (TCGplayer), dans
    /// l'ordre de [`pricedex_domain::valuation_languages`].
    pub fn latest_card_quote(
        &self,
        catalog_id: &str,
        finish: CardFinish,
    ) -> Result<Option<PriceQuote>, DbError> {
        self.latest_shown_quote(ItemKind::Card, catalog_id, CardLanguage::Fr, finish)
    }

    /// Comme [`Self::latest_card_quote`], pour une carte ou un scellé, avec la cote propre à sa langue
    /// entre celle de Cardmarket et celle du marché américain.
    pub fn latest_shown_quote(
        &self,
        item_kind: ItemKind,
        catalog_id: &str,
        own_language: CardLanguage,
        finish: CardFinish,
    ) -> Result<Option<PriceQuote>, DbError> {
        for language in pricedex_domain::valuation_languages(own_language) {
            let quote = self.latest_price_quote(item_kind, catalog_id, language, finish, None)?;
            if quote.is_some() {
                return Ok(quote);
            }
        }
        Ok(None)
    }

    /// Relevés passés d'une cote, du plus ancien au plus récent. Vide pour celle d'une version à part
    /// (reverse, 1re édition…) : `finish_quotes` ne garde que la dernière.
    pub fn quote_points(&self, quote: &PriceQuote) -> Result<Vec<PriceQuote>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare_cached(
            r#"
            SELECT item_kind, catalog_id, language, finish, graded_key,
                   source, price_cents, currency, sales_30d, recorded_at
            FROM price_quotes
            WHERE item_kind = ?1 AND catalog_id = ?2 AND language = ?3
              AND ((?4 IS NULL AND graded_key IS NULL) OR graded_key = ?4)
            ORDER BY recorded_at
            "#,
        )?;
        let rows = stmt.query_map(
            params![quote.item_kind.as_str(), quote.catalog_id, quote.language.as_str(), quote.graded_key],
            row_to_price_quote,
        )?;
        let points: Vec<PriceQuote> = rows.collect::<Result<_, _>>()?;
        Ok(if points.iter().any(|p| p.finish == quote.finish) { points } else { Vec::new() })
    }

    /// Vrai si la cote est celle d'une version à part : l'historique de la carte ne la concerne pas.
    pub fn is_version_quote(&self, quote: &PriceQuote) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare_cached(
            "SELECT 1 FROM price_quotes WHERE item_kind = ?1 AND catalog_id = ?2 AND language = ?3 \
             AND finish = ?4 LIMIT 1",
        )?;
        let known = stmt.exists(params![
            quote.item_kind.as_str(),
            quote.catalog_id,
            quote.language.as_str(),
            quote.finish.as_str()
        ])?;
        Ok(!known)
    }

    /// Cotes des finitions autres que celle du catalogue (une par finition et par source).
    pub fn finish_quotes(
        &self,
        item_kind: ItemKind,
        catalog_id: &str,
        language: CardLanguage,
    ) -> Result<Vec<PriceQuote>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT item_kind, catalog_id, language, finish, graded_key,
                   source, price_cents, currency, sales_30d, recorded_at
            FROM finish_quotes
            WHERE item_kind = ?1 AND catalog_id = ?2 AND language = ?3
            ORDER BY finish, recorded_at DESC
            "#,
        )?;
        let rows = stmt.query_map(
            params![item_kind.as_str(), catalog_id, language.as_str()],
            row_to_price_quote,
        )?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn price_history(
        &self,
        item_kind: ItemKind,
        catalog_id: &str,
        language: CardLanguage,
        graded_key: Option<&str>,
    ) -> Result<Vec<PriceQuote>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT item_kind, catalog_id, language, finish, graded_key,
                   source, price_cents, currency, sales_30d, recorded_at
            FROM price_quotes
            WHERE item_kind = ?1
              AND catalog_id = ?2
              AND language = ?3
              AND ((?4 IS NULL AND graded_key IS NULL) OR graded_key = ?4)
            ORDER BY recorded_at ASC
            "#,
        )?;
        let rows = stmt.query_map(
            params![item_kind.as_str(), catalog_id, language.as_str(), graded_key],
            row_to_price_quote,
        )?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn upsert_price_alert(&self, alert: &PriceAlert) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute(
            r#"
            INSERT INTO price_alerts (
                id, item_kind, catalog_id, language, direction,
                threshold_cents, currency, active, created_at
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9)
            ON CONFLICT(id) DO UPDATE SET
                direction = excluded.direction,
                threshold_cents = excluded.threshold_cents,
                currency = excluded.currency,
                active = excluded.active,
                notified = 0
            "#,
            params![
                alert.id,
                alert.item_kind.as_str(),
                alert.catalog_id,
                alert.language.as_str(),
                alert.direction.as_str(),
                alert.threshold_cents,
                alert.currency.as_str(),
                if alert.active { 1 } else { 0 },
                alert.created_at.to_rfc3339(),
            ],
        )?;
        Ok(())
    }

    pub fn list_active_alerts(&self) -> Result<Vec<PriceAlert>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, item_kind, catalog_id, language, direction,
                   threshold_cents, currency, active, created_at
            FROM price_alerts
            WHERE active = 1
            ORDER BY created_at DESC
            "#,
        )?;
        let rows = stmt.query_map([], row_to_price_alert)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Note si l'alerte a déjà été signalée. Rend `true` si l'état vient de changer.
    pub fn set_alert_notified(&self, alert_id: &str, notified: bool) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let n = conn.execute(
            "UPDATE price_alerts SET notified = ?2 WHERE id = ?1 AND notified <> ?2",
            params![alert_id, i64::from(notified)],
        )?;
        Ok(n > 0)
    }

    pub fn delete_price_alert(&self, alert_id: &str) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let affected = conn.execute("DELETE FROM price_alerts WHERE id = ?1", params![alert_id])?;
        Ok(affected > 0)
    }

    pub fn rename_binder(&self, binder_id: &str, new_name: &str) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let affected = conn.execute(
            "UPDATE binders SET name = ?2 WHERE id = ?1",
            params![binder_id, new_name.trim()],
        )?;
        Ok(affected > 0)
    }

    pub fn assign_entry_to_binder(
        &self,
        entry_id: &str,
        binder_id: Option<&str>,
    ) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let affected = conn.execute(
            "UPDATE collection_entries SET binder_id = ?2, updated_at = ?3 WHERE id = ?1",
            params![entry_id, binder_id, Utc::now().to_rfc3339()],
        )?;
        Ok(affected > 0)
    }

    pub fn list_cards_in_set(&self, set_id: &str) -> Result<Vec<Card>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE set_id = ?1
            ORDER BY CASE WHEN CAST(number AS INTEGER) > 0 THEN 0 ELSE 1 END, CAST(number AS INTEGER), number,
                     pokedex_number IS NULL, pokedex_number, id
            "#,
        )?;
        let rows = stmt.query_map(params![set_id], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn list_all_cards(&self, limit: usize) -> Result<Vec<Card>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            LIMIT ?1
            "#,
        )?;
        let rows = stmt.query_map(params![limit.max(1) as i64], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Merges an external offline SQLite catalog snapshot (e.g., generated by `pricedex-importer`)
    /// inside a single fast SQLite `ATTACH DATABASE` transaction without altering the user's
    /// personal collection, binders, or price history.
    pub fn merge_catalog_from_path<P: AsRef<Path>>(&self, snapshot_path: P) -> Result<usize, DbError> {
        let path_str = snapshot_path.as_ref().to_string_lossy().to_string();
        let mut conn = self.lock()?;
        conn.execute("ATTACH DATABASE ?1 AS snap", params![path_str])?;

        let merge_result: Result<usize, DbError> = (|| {
            let tx = conn.transaction()?;

            tx.execute(
                r#"
                INSERT INTO main.card_sets (id, game, code, name_fr, name_en, series, total_cards, release_date)
                SELECT id, game, code, name_fr, name_en, series, total_cards, release_date
                FROM snap.card_sets
                WHERE true
                ON CONFLICT(id) DO UPDATE SET
                    game = excluded.game,
                    code = excluded.code,
                    name_fr = excluded.name_fr,
                    name_en = excluded.name_en,
                    series = excluded.series,
                    total_cards = excluded.total_cards,
                    release_date = excluded.release_date
                "#,
                [],
            )?;

            tx.execute(
                r#"
                INSERT INTO main.cards (
                    id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                    illustrator, pokedex_number, default_finish, image_url, visual_hash
                )
                SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                       illustrator, pokedex_number, default_finish, image_url, visual_hash
                FROM snap.cards
                WHERE true
                ON CONFLICT(id) DO UPDATE SET
                    game = excluded.game,
                    set_id = excluded.set_id,
                    number = excluded.number,
                    name_fr = excluded.name_fr,
                    name_en = excluded.name_en,
                    name_jp = COALESCE(excluded.name_jp, cards.name_jp),
                    rarity = excluded.rarity,
                    illustrator = COALESCE(excluded.illustrator, cards.illustrator),
                    pokedex_number = COALESCE(excluded.pokedex_number, cards.pokedex_number),
                    default_finish = excluded.default_finish,
                    image_url = COALESCE(excluded.image_url, cards.image_url),
                    visual_hash = COALESCE(excluded.visual_hash, cards.visual_hash)
                "#,
                [],
            )?;

            tx.execute(
                r#"
                INSERT INTO main.sealed_products (
                    id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
                )
                SELECT id, game, set_id, name_fr, name_en, category, ean_barcode, language, msrp_eur_cents
                FROM snap.sealed_products
                WHERE true
                ON CONFLICT(id) DO UPDATE SET
                    game = excluded.game,
                    set_id = excluded.set_id,
                    name_fr = excluded.name_fr,
                    name_en = excluded.name_en,
                    category = excluded.category,
                    ean_barcode = COALESCE(excluded.ean_barcode, sealed_products.ean_barcode),
                    language = excluded.language,
                    msrp_eur_cents = COALESCE(excluded.msrp_eur_cents, sealed_products.msrp_eur_cents)
                "#,
                [],
            )?;

            let count: i64 =
                tx.query_row("SELECT COUNT(*) FROM snap.cards", [], |r| r.get(0))?;
            // Le catalogue livré peut être plus ancien que la dernière mise à jour reçue : ses
            // doubles repartent aussitôt, et ses corrections seront reprises au prochain
            // téléchargement (révision oubliée).
            catalog_update::drop_merged_cards(&tx)?;
            tx.execute("DELETE FROM schema_meta WHERE key = ?1", params![catalog_update::REVISION_KEY])?;
            catalog_update::rebuild_search(&tx)?;
            tx.commit()?;
            Ok(count.max(0) as usize)
        })();

        let _ = conn.execute("DETACH DATABASE snap", []);
        merge_result
    }

    /// Exports collection entries, plus the tombstones of deleted or sold ones, as JSON for
    /// cloud synchronization (a JSON array of [`SyncEntry`]).
    pub fn export_sync_entries_json(&self) -> Result<String, DbError> {
        let mut out: Vec<SyncEntry> = self
            .list_collection_entries(None)?
            .into_iter()
            .map(|entry| SyncEntry {
                entry,
                deleted: false,
            })
            .collect();
        out.extend(self.list_tombstones()?.into_values());
        serde_json::to_string(&out).map_err(|e| DbError::CorruptData(e.to_string()))
    }

    /// Tombstones of deleted or sold entries, by entry id. Each one's `updated_at` is its
    /// deletion date.
    fn list_tombstones(&self) -> Result<std::collections::HashMap<String, SyncEntry>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare("SELECT payload FROM collection_tombstones")?;
        let payloads = stmt
            .query_map([], |r| r.get::<_, String>(0))?
            .collect::<Result<Vec<_>, _>>()?;
        payloads
            .into_iter()
            .map(|p| {
                let entry: CollectionEntry =
                    serde_json::from_str(&p).map_err(|e| DbError::CorruptData(e.to_string()))?;
                Ok((
                    entry.id.clone(),
                    SyncEntry {
                        entry,
                        deleted: true,
                    },
                ))
            })
            .collect()
    }

    /// Merges remote entries and tombstones using Last-Write-Wins (by `updated_at`, which is
    /// the deletion date for a tombstone). Returns how many local entries were added,
    /// changed or deleted. Accepts the old format (plain entries, no `deleted` field).
    pub fn merge_sync_entries_json(&self, json: &str) -> Result<usize, DbError> {
        let incoming: Vec<SyncEntry> =
            serde_json::from_str(json).map_err(|e| DbError::CorruptData(e.to_string()))?;
        let mut live: std::collections::HashMap<String, DateTime<Utc>> = self
            .list_collection_entries(None)?
            .into_iter()
            .map(|e| (e.id, e.updated_at))
            .collect();
        let mut tombstones: std::collections::HashMap<String, DateTime<Utc>> = self
            .list_tombstones()?
            .into_iter()
            .map(|(id, t)| (id, t.entry.updated_at))
            .collect();

        let mut merged = 0usize;
        for SyncEntry { entry, deleted } in incoming {
            let newer_than_live = live.get(&entry.id).is_none_or(|&ts| entry.updated_at > ts);
            let newer_than_tombstone = tombstones
                .get(&entry.id)
                .is_none_or(|&ts| entry.updated_at > ts);
            if !newer_than_live || !newer_than_tombstone {
                continue;
            }
            if deleted {
                let was_live = live.remove(&entry.id).is_some();
                let mut conn = self.lock()?;
                let tx = conn.transaction()?;
                tx.execute(
                    "DELETE FROM collection_entries WHERE id = ?1",
                    params![entry.id],
                )?;
                record_tombstone(&tx, &entry, entry.updated_at)?;
                tx.commit()?;
                tombstones.insert(entry.id.clone(), entry.updated_at);
                if was_live {
                    merged += 1;
                }
            } else {
                self.upsert_collection_entry(&entry)?;
                tombstones.remove(&entry.id);
                live.insert(entry.id.clone(), entry.updated_at);
                merged += 1;
            }
        }
        // Un autre appareil peut encore désigner une fiche en double retirée depuis.
        catalog_update::follow_merged_cards(&*self.lock()?)?;
        Ok(merged)
    }
}

/// Reads one collection entry by id, on an already locked connection or transaction.
pub(crate) fn load_collection_entry(
    conn: &Connection,
    entry_id: &str,
) -> Result<Option<CollectionEntry>, DbError> {
    conn.query_row(
        r#"
        SELECT id, binder_id, item_kind, catalog_id, language, finish, condition,
               graded_company, graded_score, graded_cert, quantity,
               purchase_price_cents, purchase_currency, acquired_at, notes, created_at, updated_at
        FROM collection_entries
        WHERE id = ?1
        "#,
        params![entry_id],
        row_to_collection_entry,
    )
    .optional()
    .map_err(DbError::from)
}

/// Stores the tombstone of a deleted or sold entry, dated `deleted_at` (which becomes its
/// `updated_at` for Last-Write-Wins).
pub(crate) fn record_tombstone(
    conn: &Connection,
    entry: &CollectionEntry,
    deleted_at: DateTime<Utc>,
) -> Result<(), DbError> {
    let mut tombstone = entry.clone();
    tombstone.updated_at = deleted_at;
    let payload =
        serde_json::to_string(&tombstone).map_err(|e| DbError::CorruptData(e.to_string()))?;
    conn.execute(
        "INSERT INTO collection_tombstones (id, deleted_at, payload) VALUES (?1, ?2, ?3) \
         ON CONFLICT(id) DO UPDATE SET deleted_at = excluded.deleted_at, payload = excluded.payload",
        params![entry.id, deleted_at.to_rfc3339(), payload],
    )?;
    Ok(())
}

fn parse_dt(s: String) -> DateTime<Utc> {
    DateTime::parse_from_rfc3339(&s)
        .map(|dt| dt.with_timezone(&Utc))
        .unwrap_or_else(|_| Utc::now())
}

fn row_to_set(row: &rusqlite::Row<'_>) -> rusqlite::Result<CardSet> {
    let game_str: String = row.get(1)?;
    let release_str: Option<String> = row.get(7)?;
    Ok(CardSet {
        id: row.get(0)?,
        game: TcgGame::from_str_code(&game_str).unwrap_or(TcgGame::Pokemon),
        code: row.get(2)?,
        name_fr: row.get(3)?,
        name_en: row.get(4)?,
        series: row.get(5)?,
        total_cards: row.get(6)?,
        release_date: release_str.and_then(|s| NaiveDate::parse_from_str(&s, "%Y-%m-%d").ok()),
    })
}

fn write_collection_entry(conn: &Connection, entry: &CollectionEntry) -> Result<(), DbError> {
    let (g_company, g_score, g_cert) = match &entry.graded {
        Some(g) => (
            Some(g.company.as_str().to_string()),
            Some(g.grade),
            g.cert_number.clone(),
        ),
        None => (None, None, None),
    };
    conn.execute(
        r#"
        INSERT INTO collection_entries (
            id, binder_id, item_kind, catalog_id, language, finish, condition,
            graded_company, graded_score, graded_cert, quantity,
            purchase_price_cents, purchase_currency, acquired_at, notes, created_at, updated_at
        )
        VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12, ?13, ?14, ?15, ?16, ?17)
        ON CONFLICT(id) DO UPDATE SET
            binder_id = excluded.binder_id,
            language = excluded.language,
            finish = excluded.finish,
            condition = excluded.condition,
            graded_company = excluded.graded_company,
            graded_score = excluded.graded_score,
            graded_cert = excluded.graded_cert,
            quantity = excluded.quantity,
            purchase_price_cents = excluded.purchase_price_cents,
            purchase_currency = excluded.purchase_currency,
            acquired_at = excluded.acquired_at,
            notes = excluded.notes,
            updated_at = excluded.updated_at
        "#,
        params![
            entry.id,
            entry.binder_id,
            entry.item_kind.as_str(),
            entry.catalog_id,
            entry.language.as_str(),
            entry.finish.as_str(),
            entry.condition.as_str(),
            g_company,
            g_score,
            g_cert,
            entry.quantity,
            entry.purchase_price_cents,
            entry.purchase_currency.as_str(),
            entry.acquired_at.map(|d| d.to_string()),
            entry.notes,
            entry.created_at.to_rfc3339(),
            entry.updated_at.to_rfc3339(),
        ],
    )?;
    // Une entrée de nouveau présente n'est plus supprimée.
    conn.execute(
        "DELETE FROM collection_tombstones WHERE id = ?1",
        params![entry.id],
    )?;
    Ok(())
}

/// Recherche plein texte où chaque mot peut aussi désigner une carte par son nom allemand, italien ou
/// espagnol : « glurak 4 » cherche « glurak » ou « Charizard », et « 4 ». `None` : aucun mot reconnu.
fn foreign_name_query(query: &str) -> Option<String> {
    /// Un mot courant (« energia ») désigne beaucoup de cartes : au-delà, la requête coûterait trop.
    const MOST: usize = 200;
    let query = collection_import::fold(query);
    let mut known = false;
    let words: Vec<String> = query
        .split(' ')
        .filter(|w| !w.is_empty())
        .map(|word| {
            let mut choices = vec![format!("\"{word}\"*")];
            if word.len() >= 3 && !word.bytes().all(|b| b.is_ascii_digit()) {
                let mut names: Vec<&str> = all_foreign_names()
                    .filter(|(_, name)| collection_import::fold(name).split(' ').any(|w| w.starts_with(word)))
                    .map(|(en, _)| en)
                    .collect();
                names.sort_by_key(|n| (n.len(), *n));
                names.dedup();
                // « Charizard » trouve déjà « Charizard ex » et « Dark Charizard ».
                let mut kept: Vec<&str> = Vec::new();
                for name in names {
                    let covered = |k: &&str| format!(" {name} ").contains(&format!(" {k} "));
                    if kept.len() < MOST && !kept.iter().any(covered) {
                        kept.push(name);
                    }
                }
                known |= !kept.is_empty();
                choices.extend(kept.iter().map(|n| format!("name_en : \"{}\"", n.replace('"', ""))));
            }
            format!("({})", choices.join(" OR "))
        })
        .collect();
    known.then(|| words.join(" AND "))
}

pub(crate) fn row_to_card(row: &rusqlite::Row<'_>) -> rusqlite::Result<Card> {
    let game_str: String = row.get(1)?;
    let finish_str: String = row.get(10)?;
    let hash_str: Option<String> = row.get(12)?;
    let visual_hash = hash_str.and_then(|h| u64::from_str_radix(&h, 16).ok());
    Ok(Card {
        id: row.get(0)?,
        game: TcgGame::from_str_code(&game_str).unwrap_or(TcgGame::Pokemon),
        set_id: row.get(2)?,
        number: row.get(3)?,
        name_fr: row.get(4)?,
        name_en: row.get(5)?,
        name_jp: row.get(6)?,
        rarity: row.get(7)?,
        illustrator: row.get(8)?,
        pokedex_number: row.get(9)?,
        default_finish: CardFinish::from_str_code(&finish_str).unwrap_or(CardFinish::Normal),
        // Vide : le catalogue montrait l'image d'une autre carte et n'en connaît pas de bonne.
        image_url: row.get::<_, Option<String>>(11)?.filter(|url| !url.is_empty()),
        visual_hash,
    })
}

fn row_to_sealed(row: &rusqlite::Row<'_>) -> rusqlite::Result<SealedProduct> {
    let game_str: String = row.get(1)?;
    let cat_str: String = row.get(5)?;
    let lang_str: String = row.get(7)?;
    Ok(SealedProduct {
        id: row.get(0)?,
        game: TcgGame::from_str_code(&game_str).unwrap_or(TcgGame::Pokemon),
        set_id: row.get(2)?,
        name_fr: row.get(3)?,
        name_en: row.get(4)?,
        category: SealedCategory::from_str_code(&cat_str).unwrap_or(SealedCategory::CollectionBox),
        ean_barcode: row.get(6)?,
        language: CardLanguage::from_str_code(&lang_str).unwrap_or(CardLanguage::Fr),
        msrp_eur_cents: row.get(8)?,
    })
}

fn row_to_binder(row: &rusqlite::Row<'_>) -> rusqlite::Result<Binder> {
    let game_str: String = row.get(2)?;
    let lang_str: String = row.get(3)?;
    let mode_str: String = row.get(4)?;
    let created_str: String = row.get(7)?;
    Ok(Binder {
        id: row.get(0)?,
        name: row.get(1)?,
        game: TcgGame::from_str_code(&game_str).unwrap_or(TcgGame::Pokemon),
        language: CardLanguage::from_str_code(&lang_str).unwrap_or(CardLanguage::Fr),
        mode: BinderMode::from_str_code(&mode_str).unwrap_or(BinderMode::Custom),
        target_set_id: row.get(5)?,
        target_illustrator: row.get(6)?,
        created_at: parse_dt(created_str),
    })
}

pub(crate) fn row_to_collection_entry(row: &rusqlite::Row<'_>) -> rusqlite::Result<CollectionEntry> {
    let kind_str: String = row.get(2)?;
    let lang_str: String = row.get(4)?;
    let finish_str: String = row.get(5)?;
    let cond_str: String = row.get(6)?;
    let g_company: Option<String> = row.get(7)?;
    let g_score: Option<f32> = row.get(8)?;
    let g_cert: Option<String> = row.get(9)?;
    let cur_str: String = row.get(12)?;
    let acq_str: Option<String> = row.get(13)?;
    let created_str: String = row.get(15)?;
    let updated_str: String = row.get(16)?;

    let graded = match (g_company, g_score) {
        (Some(c), Some(grade)) => GradingCompany::from_str_code(&c).map(|company| GradedInfo {
            company,
            grade,
            cert_number: g_cert,
        }),
        _ => None,
    };

    Ok(CollectionEntry {
        id: row.get(0)?,
        binder_id: row.get(1)?,
        item_kind: ItemKind::from_str_code(&kind_str).unwrap_or(ItemKind::Card),
        catalog_id: row.get(3)?,
        language: CardLanguage::from_str_code(&lang_str).unwrap_or(CardLanguage::Fr),
        finish: CardFinish::from_str_code(&finish_str).unwrap_or(CardFinish::Normal),
        condition: CardCondition::from_str_code(&cond_str).unwrap_or(CardCondition::NM),
        graded,
        quantity: row.get(10)?,
        purchase_price_cents: row.get(11)?,
        purchase_currency: Currency::from_str_code(&cur_str).unwrap_or(Currency::Eur),
        acquired_at: acq_str.and_then(|s| NaiveDate::parse_from_str(&s, "%Y-%m-%d").ok()),
        notes: row.get(14)?,
        created_at: parse_dt(created_str),
        updated_at: parse_dt(updated_str),
    })
}

fn row_to_price_quote(row: &rusqlite::Row<'_>) -> rusqlite::Result<PriceQuote> {
    let kind_str: String = row.get(0)?;
    let lang_str: String = row.get(2)?;
    let finish_str: String = row.get(3)?;
    let source_str: String = row.get(5)?;
    let cur_str: String = row.get(7)?;
    let recorded_str: String = row.get(9)?;
    Ok(PriceQuote {
        item_kind: ItemKind::from_str_code(&kind_str).unwrap_or(ItemKind::Card),
        catalog_id: row.get(1)?,
        language: CardLanguage::from_str_code(&lang_str).unwrap_or(CardLanguage::Fr),
        finish: CardFinish::from_str_code(&finish_str).unwrap_or(CardFinish::Normal),
        graded_key: row.get(4)?,
        source: PriceSource::from_str_code(&source_str).unwrap_or(PriceSource::CardmarketFloorNm),
        price_cents: row.get(6)?,
        currency: Currency::from_str_code(&cur_str).unwrap_or(Currency::Eur),
        sales_30d: row.get(8)?,
        recorded_at: parse_dt(recorded_str),
    })
}

fn row_to_price_alert(row: &rusqlite::Row<'_>) -> rusqlite::Result<PriceAlert> {
    let kind_str: String = row.get(1)?;
    let lang_str: String = row.get(3)?;
    let dir_str: String = row.get(4)?;
    let cur_str: String = row.get(6)?;
    let active_int: i64 = row.get(7)?;
    let created_str: String = row.get(8)?;
    Ok(PriceAlert {
        id: row.get(0)?,
        item_kind: ItemKind::from_str_code(&kind_str).unwrap_or(ItemKind::Card),
        catalog_id: row.get(2)?,
        language: CardLanguage::from_str_code(&lang_str).unwrap_or(CardLanguage::Fr),
        direction: AlertDirection::from_str_code(&dir_str).unwrap_or(AlertDirection::Above),
        threshold_cents: row.get(5)?,
        currency: Currency::from_str_code(&cur_str).unwrap_or(Currency::Eur),
        active: active_int != 0,
        created_at: parse_dt(created_str),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn seed_and_fts_search_work_offline() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();

        let dracaufeu = db.search_cards("Dracaufeu", 10).unwrap();
        assert_eq!(dracaufeu.len(), 2);

        let by_artist = db.search_cards("Mitsuhiro Arita", 10).unwrap();
        assert_eq!(by_artist.len(), 2);

        let by_number = db.search_cards("199/165", 10).unwrap();
        assert_eq!(by_number[0].id, "pkmn-sv3pt5-199");

        // Le catalogue n'a que les noms français et anglais : les autres mènent à la même carte.
        let mut german = db.search_cards("glurak ex", 10).unwrap();
        german.sort_by(|a, b| a.id.cmp(&b.id));
        let mut english = db.search_cards("charizard ex", 10).unwrap();
        english.sort_by(|a, b| a.id.cmp(&b.id));
        assert!(!german.is_empty() && german == english, "{german:?}");
        assert_eq!(db.search_cards("Glurak 199", 10).unwrap()[0].id, "pkmn-sv3pt5-199");
        assert!(db.search_cards("Glurak 999", 10).unwrap().is_empty());

        let sealed = db.find_sealed_by_ean("0820650556845").unwrap().unwrap();
        assert_eq!(sealed.id, "sealed-sv3pt5-etb-fr");
    }

    #[test]
    fn csv_roundtrip_preserves_collection() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();

        let now = Utc::now();
        db.upsert_collection_entry(&CollectionEntry {
            id: "entry-1".into(),
            binder_id: Some("binder-default-151-fr".into()),
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::NM,
            graded: None,
            quantity: 2,
            purchase_price_cents: Some(15000),
            purchase_currency: Currency::Eur,
            acquired_at: NaiveDate::from_ymd_opt(2025, 3, 10),
            notes: Some("Tiré en booster".into()),
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        let csv_out = db.export_collection_csv().unwrap();
        assert!(csv_out.contains("pkmn-sv3pt5-199"));

        let db2 = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db2).unwrap();
        let imported = db2.import_rows(&db2.read_collection_file(csv_out.as_bytes()).unwrap().rows).unwrap();
        assert_eq!(imported, 1);

        let items = db2.list_collection_entries(None).unwrap();
        assert_eq!(items[0].quantity, 2);
        assert_eq!(items[0].purchase_price_cents, Some(15000));
    }

    #[test]
    fn snapshot_merge_and_pokemon_jp_filters_work() {
        let snap_path = std::env::temp_dir().join("pricedex_test_snap_v090.db");
        let _ = std::fs::remove_file(&snap_path);
        let snap = PriceDexDb::open_file(&snap_path).unwrap();
        seed::seed_pokemon_starter_catalog(&snap).unwrap();
        snap.upsert_set(&CardSet {
            id: "pkmn-jp-SV2a".into(),
            game: TcgGame::Pokemon,
            code: "SV2A".into(),
            name_fr: "ポケモンカード151 (SV2a)".into(),
            name_en: "Pokemon Card 151 (SV2a)".into(),
            series: "Japon · Écarlate & Violet (SV)".into(),
            total_cards: 210,
            release_date: NaiveDate::from_ymd_opt(2023, 6, 16),
        })
        .unwrap();
        snap.upsert_card(&Card {
            id: "pkmn-jp-SV2a-201".into(),
            game: TcgGame::Pokemon,
            set_id: "pkmn-jp-SV2a".into(),
            number: "201/165".into(),
            name_fr: "Dracaufeu ex".into(),
            name_en: "Charizard ex".into(),
            name_jp: Some("リザードンex".into()),
            rarity: "SAR".into(),
            illustrator: Some("miki kudo".into()),
            pokedex_number: Some(6),
            default_finish: CardFinish::AltArt,
            image_url: Some("https://example.com/jp.webp".into()),
            visual_hash: None,
        })
        .unwrap();
        drop(snap);

        let user_db = PriceDexDb::open_in_memory().unwrap();
        let merged = user_db.merge_catalog_from_path(&snap_path).unwrap();
        assert!(merged >= 3);
        let _ = std::fs::remove_file(&snap_path);

        let intl_sets = user_db.list_sets_filtered(Some("pokemon")).unwrap();
        assert!(intl_sets.iter().all(|s| !s.id.starts_with("pkmn-jp-")));
        let jp_sets = user_db.list_sets_filtered(Some("pokemon_jp")).unwrap();
        assert_eq!(jp_sets.len(), 1);
        assert_eq!(jp_sets[0].id, "pkmn-jp-SV2a");

        let intl_cards = user_db
            .search_cards_filtered("Dracaufeu", Some("pokemon"), 50)
            .unwrap();
        assert!(intl_cards.iter().all(|c| !c.set_id.starts_with("pkmn-jp-")));
        let jp_cards = user_db
            .search_cards_filtered("Dracaufeu", Some("pokemon_jp"), 50)
            .unwrap();
        assert_eq!(jp_cards.len(), 1);
        assert_eq!(jp_cards[0].id, "pkmn-jp-SV2a-201");
    }

    fn sync_entry(id: &str, updated_at: DateTime<Utc>) -> CollectionEntry {
        CollectionEntry {
            id: id.into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: Some(15000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: updated_at,
            updated_at,
        }
    }

    fn exported(db: &PriceDexDb) -> Vec<SyncEntry> {
        serde_json::from_str(&db.export_sync_entries_json().unwrap()).unwrap()
    }

    fn payload(items: &[SyncEntry]) -> String {
        serde_json::to_string(items).unwrap()
    }

    #[test]
    fn deleted_entry_is_not_resurrected_by_an_older_copy() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();
        let added = Utc::now() - chrono::Duration::hours(1);
        db.upsert_collection_entry(&sync_entry("e1", added))
            .unwrap();
        // Copie du cloud faite avant la suppression.
        let cloud_copy = db.export_sync_entries_json().unwrap();

        assert!(db.delete_collection_entry("e1").unwrap());
        let export = exported(&db);
        assert_eq!(export.len(), 1);
        assert!(export[0].deleted);
        assert_eq!(export[0].entry.id, "e1");

        assert_eq!(db.merge_sync_entries_json(&cloud_copy).unwrap(), 0);
        assert!(db.list_collection_entries(None).unwrap().is_empty());
    }

    #[test]
    fn tombstone_from_another_device_removes_the_local_entry() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();
        let added = Utc::now() - chrono::Duration::hours(2);
        db.upsert_collection_entry(&sync_entry("e1", added))
            .unwrap();

        let deleted_at = added + chrono::Duration::hours(1);
        let remote = payload(&[SyncEntry {
            entry: sync_entry("e1", deleted_at),
            deleted: true,
        }]);
        assert_eq!(db.merge_sync_entries_json(&remote).unwrap(), 1);
        assert!(db.list_collection_entries(None).unwrap().is_empty());
        // La pierre tombale est relayée au prochain envoi.
        assert!(exported(&db).iter().all(|e| e.deleted));
        // Rejouer le même envoi ne change rien.
        assert_eq!(db.merge_sync_entries_json(&remote).unwrap(), 0);
    }

    #[test]
    fn newer_local_edit_beats_an_older_tombstone() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();
        let deleted_at = Utc::now() - chrono::Duration::hours(2);
        let edited = deleted_at + chrono::Duration::hours(1);
        db.upsert_collection_entry(&sync_entry("e1", edited))
            .unwrap();

        let remote = payload(&[SyncEntry {
            entry: sync_entry("e1", deleted_at),
            deleted: true,
        }]);
        assert_eq!(db.merge_sync_entries_json(&remote).unwrap(), 0);
        assert_eq!(db.list_collection_entries(None).unwrap().len(), 1);
    }

    #[test]
    fn adding_an_entry_again_clears_its_tombstone() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();
        let added = Utc::now() - chrono::Duration::hours(1);
        db.upsert_collection_entry(&sync_entry("e1", added))
            .unwrap();
        db.delete_collection_entry("e1").unwrap();
        assert!(!db.delete_collection_entry("e1").unwrap());

        db.upsert_collection_entry(&sync_entry("e1", Utc::now()))
            .unwrap();
        let export = exported(&db);
        assert_eq!(export.len(), 1);
        assert!(!export[0].deleted);
    }

    #[test]
    fn merge_accepts_entries_without_the_deleted_field() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed::seed_pokemon_starter_catalog(&db).unwrap();
        // Ancien format : un tableau de CollectionEntry, sans champ `deleted`.
        let old_format = serde_json::to_string(&[sync_entry("e1", Utc::now())]).unwrap();
        assert!(!old_format.contains("deleted"));
        assert_eq!(db.merge_sync_entries_json(&old_format).unwrap(), 1);
        assert_eq!(db.list_collection_entries(None).unwrap().len(), 1);
    }
}
