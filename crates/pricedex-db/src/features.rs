//! Fonctionnalités v0.4.0 : Wishlist, Ventes réalisées (P&L), Doublons, Pokédex,
//! historique de portefeuille réel, top variations et journal d'échanges.

use std::collections::{BTreeMap, HashMap};

use chrono::{Duration, NaiveDate, Utc};
use pricedex_domain::{Card, CardLanguage, CollectionEntry, Currency, ItemKind};
use rusqlite::{params, OptionalExtension};
use uuid::Uuid;

use crate::{record_tombstone, row_to_card, row_to_collection_entry, DbError, PriceDexDb};

#[derive(Debug, Clone)]
pub struct WishlistRecord {
    pub catalog_id: String,
    pub language: String,
    pub target_price_cents: Option<i64>,
    pub notes: Option<String>,
    pub created_at: String,
}

#[derive(Debug, Clone)]
pub struct SoldRecord {
    pub id: String,
    pub catalog_id: String,
    pub item_kind: String,
    pub display_name: String,
    pub language: String,
    pub finish: String,
    pub condition: String,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub sold_price_cents: i64,
    pub fees_cents: i64,
    pub realized_profit_cents: i64,
    pub currency: String,
    pub sold_at: String,
}

#[derive(Debug, Clone)]
pub struct PokedexSlotRecord {
    pub pokedex_number: u32,
    pub name_fr: String,
    pub name_en: String,
    pub representative_card_id: String,
    pub image_url: Option<String>,
    pub owned_quantity: u32,
    pub total_prints: u32,
}

#[derive(Debug, Clone)]
pub struct TradeHistoryRecord {
    pub id: String,
    pub room_code: String,
    pub my_total_cents: i64,
    pub partner_total_cents: i64,
    pub my_summary: String,
    pub partner_summary: String,
    pub completed_at: String,
    /// Devise des deux totaux (code ISO, « EUR » pour les échanges d'avant v0.13).
    pub currency: String,
}

#[derive(Debug, Clone)]
pub struct PortfolioHistoryPoint {
    pub date_label: String,
    /// Jours écoulés depuis le 1er janvier 1970.
    pub epoch_day: i64,
    pub market_value_cents: i64,
    pub invested_cents: i64,
}

/// Cotes d'un objet de la collection, une par jour relevé, de la plus ancienne à la plus récente.
#[derive(Debug, Clone)]
pub struct OwnedPriceSeries {
    pub item_kind: ItemKind,
    pub catalog_id: String,
    pub days: Vec<(NaiveDate, i64)>,
}

impl OwnedPriceSeries {
    /// Variation en pourcentage entre le premier et le dernier jour, et nombre de jours couverts.
    pub fn change(&self) -> Option<(f32, u32)> {
        let (first_day, first) = *self.days.first()?;
        let (last_day, last) = *self.days.last()?;
        let span = u32::try_from((last_day - first_day).num_days()).ok()?;
        if span == 0 || first <= 0 {
            return None;
        }
        Some(((last - first) as f32 / first as f32 * 100.0, span))
    }
}

#[derive(Debug, Clone)]
pub struct CardMoverRecord {
    pub card_id: String,
    pub name_fr: String,
    pub name_en: String,
    pub number: String,
    pub image_url: Option<String>,
    pub previous_cents: i64,
    pub current_cents: i64,
    pub delta_percent: f32,
}

/// Nom de l'espèce : le plus fréquent parmi ses cartes, sans ce qui ne décrit qu'une carte
/// (« Ectoplasma-ex », « Raichu d'Alola », « Flygon - 110/160 »).
fn species_name<'a>(card_names: impl Iterator<Item = &'a str>) -> Option<String> {
    let mut counts: HashMap<&str, usize> = HashMap::new();
    for name in card_names.map(without_card_details).filter(|name| !name.is_empty()) {
        *counts.entry(name).or_default() += 1;
    }
    counts.into_iter().max_by_key(|(name, n)| (*n, std::cmp::Reverse(*name))).map(|(name, _)| name.to_string())
}

fn without_card_details(name: &str) -> &str {
    const RANKS: [&str; 14] =
        ["ex", "EX", "GX", "V", "VMAX", "VSTAR", "V-UNION", "BREAK", "TURBO", "LV.X", "NIV.X", "G", "GL", "C"];
    const FORMS_BEFORE: [&str; 12] = [
        "Alolan ", "Galarian ", "Hisuian ", "Paldean ", "M ", "Mega ", "Méga-", "Méga ", "Single Strike ", "Rapid Strike ",
        "Bloodmoon ", "Teal Mask ",
    ];
    const FORMS_AFTER: [&str; 11] = [
        " d'Alola", " d’Alola", " de Galar", " de Hisui", " de Paldea", " obscur", " δ", " Poing Final", " Mille Poings",
        " Lune Vermeille", " Masque Turquoise",
    ];
    let mut name = name.split(" - ").next().unwrap_or(name).split(" (").next().unwrap_or(name).trim();
    loop {
        let before = name;
        for rank in RANKS {
            if let Some(rest) = name.strip_suffix(rank).filter(|r| r.ends_with([' ', '-'])) {
                name = rest.trim_end_matches([' ', '-']);
            }
        }
        for form in FORMS_AFTER {
            name = name.strip_suffix(form).unwrap_or(name);
        }
        for form in FORMS_BEFORE {
            name = name.strip_prefix(form).unwrap_or(name);
        }
        if name == before {
            return name;
        }
    }
}

impl PriceDexDb {
    pub fn get_card_by_id(&self, card_id: &str) -> Result<Option<Card>, DbError> {
        let conn = self.lock()?;
        conn.query_row(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE id = ?1
            "#,
            params![card_id],
            row_to_card,
        )
        .optional()
        .map_err(DbError::from)
    }

    pub fn list_entries_for_card(&self, card_id: &str) -> Result<Vec<CollectionEntry>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, binder_id, item_kind, catalog_id, language, finish, condition,
                   graded_company, graded_score, graded_cert, quantity,
                   purchase_price_cents, purchase_currency, acquired_at, notes,
                   created_at, updated_at
            FROM collection_entries
            WHERE item_kind = 'card' AND catalog_id = ?1
            ORDER BY updated_at DESC
            "#,
        )?;
        let rows = stmt.query_map(params![card_id], row_to_collection_entry)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Catalogue rows of every card present in the collection, in one query.
    pub fn list_owned_cards(&self) -> Result<Vec<Card>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE id IN (SELECT catalog_id FROM collection_entries WHERE item_kind = 'card')
            "#,
        )?;
        let rows = stmt.query_map([], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Number of distinct cards owned in each set, in one query (set id → count).
    /// Sets with no owned card are absent.
    pub fn owned_card_count_by_set(&self) -> Result<Vec<(String, u32)>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT c.set_id, COUNT(DISTINCT e.catalog_id)
            FROM collection_entries e
            JOIN cards c ON c.id = e.catalog_id
            WHERE e.item_kind = 'card'
            GROUP BY c.set_id
            "#,
        )?;
        let rows = stmt.query_map([], |row| {
            Ok((row.get::<_, String>(0)?, row.get::<_, u32>(1)?))
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Ajoute ou retire une carte de la Wishlist. Retourne `true` si présente après l'opération.
    pub fn toggle_wishlist(
        &self,
        catalog_id: &str,
        language: CardLanguage,
        target_price_cents: Option<i64>,
    ) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let lang = language.as_str();
        let exists: Option<i64> = conn
            .query_row(
                "SELECT 1 FROM wishlist_items WHERE catalog_id = ?1 AND language = ?2",
                params![catalog_id, lang],
                |r| r.get(0),
            )
            .optional()?;
        if exists.is_some() {
            conn.execute(
                "DELETE FROM wishlist_items WHERE catalog_id = ?1 AND language = ?2",
                params![catalog_id, lang],
            )?;
            Ok(false)
        } else {
            conn.execute(
                "INSERT INTO wishlist_items (catalog_id, language, target_price_cents, notes, created_at) \
                 VALUES (?1, ?2, ?3, NULL, ?4)",
                params![catalog_id, lang, target_price_cents, Utc::now().to_rfc3339()],
            )?;
            Ok(true)
        }
    }

    pub fn is_in_wishlist(&self, catalog_id: &str) -> Result<bool, DbError> {
        let conn = self.lock()?;
        let found: Option<i64> = conn
            .query_row(
                "SELECT 1 FROM wishlist_items WHERE catalog_id = ?1 LIMIT 1",
                params![catalog_id],
                |r| r.get(0),
            )
            .optional()?;
        Ok(found.is_some())
    }

    pub fn list_wishlist(&self) -> Result<Vec<WishlistRecord>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            "SELECT catalog_id, language, target_price_cents, notes, created_at \
             FROM wishlist_items ORDER BY created_at DESC",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(WishlistRecord {
                catalog_id: r.get(0)?,
                language: r.get(1)?,
                target_price_cents: r.get(2)?,
                notes: r.get(3)?,
                created_at: r.get(4)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Marque une entrée (ou 1 exemplaire) comme vendue, enregistre la plus-value réalisée.
    pub fn mark_entry_sold(
        &self,
        entry_id: &str,
        sold_price_cents: i64,
        currency: Currency,
    ) -> Result<SoldRecord, DbError> {
        self.mark_entry_sold_with_fees(entry_id, sold_price_cents, 0, currency)
    }

    /// Marque une entrée comme vendue en déduisant les frais réels (port, commissions Cardmarket/eBay/Vinted).
    pub fn mark_entry_sold_with_fees(
        &self,
        entry_id: &str,
        sold_price_cents: i64,
        fees_cents: i64,
        currency: Currency,
    ) -> Result<SoldRecord, DbError> {
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;

        let entry: CollectionEntry = tx
            .query_row(
                r#"
                SELECT id, binder_id, item_kind, catalog_id, language, finish, condition,
                       graded_company, graded_score, graded_cert, quantity,
                       purchase_price_cents, purchase_currency, acquired_at, notes,
                       created_at, updated_at
                FROM collection_entries
                WHERE id = ?1
                "#,
                params![entry_id],
                row_to_collection_entry,
            )
            .optional()?
            .ok_or_else(|| DbError::CorruptData(format!("entrée introuvable : {entry_id}")))?;

        let display_name: String = tx
            .query_row(
                "SELECT name_fr FROM cards WHERE id = ?1 \
                 UNION ALL SELECT name_fr FROM sealed_products WHERE id = ?1 LIMIT 1",
                params![entry.catalog_id],
                |r| r.get(0),
            )
            .optional()?
            .unwrap_or_else(|| entry.catalog_id.clone());

        if entry.quantity > 1 {
            tx.execute(
                "UPDATE collection_entries SET quantity = quantity - 1, updated_at = ?2 WHERE id = ?1",
                params![entry_id, Utc::now().to_rfc3339()],
            )?;
        } else {
            tx.execute("DELETE FROM collection_entries WHERE id = ?1", params![entry_id])?;
            // Sans pierre tombale, la carte vendue reviendrait à la synchronisation suivante.
            record_tombstone(&tx, &entry, Utc::now())?;
        }

        let sold_id = Uuid::new_v4().to_string();
        let now = Utc::now().to_rfc3339();
        let purchase = entry.purchase_price_cents;
        let fees = fees_cents.max(0);
        let profit = sold_price_cents - purchase.unwrap_or(0) - fees;

        tx.execute(
            r#"
            INSERT INTO sold_entries (
                id, catalog_id, item_kind, display_name, language, finish, condition,
                quantity, purchase_price_cents, sold_price_cents, fees_cents, currency, sold_at
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1, ?8, ?9, ?10, ?11, ?12)
            "#,
            params![
                sold_id,
                entry.catalog_id,
                entry.item_kind.as_str(),
                display_name,
                entry.language.as_str(),
                entry.finish.as_str(),
                entry.condition.as_str(),
                purchase,
                sold_price_cents,
                fees,
                currency.as_str(),
                now,
            ],
        )?;
        tx.commit()?;

        Ok(SoldRecord {
            id: sold_id,
            catalog_id: entry.catalog_id,
            item_kind: entry.item_kind.as_str().to_string(),
            display_name,
            language: entry.language.as_str().to_string(),
            finish: entry.finish.as_str().to_string(),
            condition: entry.condition.as_str().to_string(),
            quantity: 1,
            purchase_price_cents: purchase,
            sold_price_cents,
            fees_cents: fees,
            realized_profit_cents: profit,
            currency: currency.as_str().to_string(),
            sold_at: now,
        })
    }

    pub fn list_sold_entries(&self) -> Result<Vec<SoldRecord>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, catalog_id, item_kind, display_name, language, finish, condition,
                   quantity, purchase_price_cents, sold_price_cents, fees_cents, currency, sold_at
            FROM sold_entries
            ORDER BY sold_at DESC
            "#,
        )?;
        let rows = stmt.query_map([], |r| {
            let purchase: Option<i64> = r.get(8)?;
            let sold: i64 = r.get(9)?;
            let fees: i64 = r.get(10)?;
            let qty: u32 = r.get(7)?;
            Ok(SoldRecord {
                id: r.get(0)?,
                catalog_id: r.get(1)?,
                item_kind: r.get(2)?,
                display_name: r.get(3)?,
                language: r.get(4)?,
                finish: r.get(5)?,
                condition: r.get(6)?,
                quantity: qty,
                purchase_price_cents: purchase,
                sold_price_cents: sold,
                fees_cents: fees,
                realized_profit_cents: (sold - purchase.unwrap_or(0) - fees) * qty as i64,
                currency: r.get(11)?,
                sold_at: r.get(12)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn total_realized_profit_cents(&self) -> Result<i64, DbError> {
        let sold = self.list_sold_entries()?;
        Ok(sold.iter().map(|s| s.realized_profit_cents).sum())
    }

    /// Retourne les cartes possédées en double (quantité cumulée > 1).
    pub fn list_duplicate_card_ids(&self) -> Result<Vec<(String, u32)>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT catalog_id, SUM(quantity) as total_qty
            FROM collection_entries
            WHERE item_kind = 'card'
            GROUP BY catalog_id
            HAVING total_qty > 1
            ORDER BY total_qty DESC, catalog_id ASC
            "#,
        )?;
        let rows = stmt.query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, u32>(1)?)))?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Grille Pokédex National agrégée par `pokedex_number` (espèces uniques possédées / catalogue).
    pub fn get_pokedex_grid(&self) -> Result<(u32, Vec<PokedexSlotRecord>), DbError> {
        let conn = self.lock()?;
        let mut owned_stmt = conn.prepare(
            "SELECT catalog_id, SUM(quantity) FROM collection_entries WHERE item_kind = 'card' GROUP BY catalog_id",
        )?;
        let owned_map: HashMap<String, u32> = owned_stmt
            .query_map([], |r| Ok((r.get::<_, String>(0)?, r.get::<_, u32>(1)?)))?
            .collect::<Result<HashMap<_, _>, _>>()?;

        let mut card_stmt = conn.prepare(
            "SELECT id, name_fr, name_en, pokedex_number, NULLIF(image_url, '') \
             FROM cards WHERE pokedex_number IS NOT NULL AND pokedex_number > 0 \
             ORDER BY pokedex_number ASC, \
                      CASE WHEN set_id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END, \
                      CASE WHEN image_url IS NOT NULL AND image_url != '' THEN 0 ELSE 1 END, \
                      id ASC",
        )?;

        struct Print {
            id: String,
            name_fr: String,
            name_en: String,
            image_url: Option<String>,
        }
        let mut prints: BTreeMap<u32, Vec<Print>> = BTreeMap::new();
        let mut rows = card_stmt.query([])?;
        while let Some(r) = rows.next()? {
            let print = Print { id: r.get(0)?, name_fr: r.get(1)?, name_en: r.get(2)?, image_url: r.get(4)? };
            prints.entry(r.get(3)?).or_default().push(print);
        }

        let slots: Vec<PokedexSlotRecord> = prints
            .into_iter()
            .filter_map(|(pokedex_number, prints)| {
                let name_en = species_name(prints.iter().map(|p| p.name_en.as_str()))?;
                // Une carte non traduite porte son nom anglais : seules les autres donnent le nom français.
                // « Togepi, Mélo et Toudoudou » : l'espèce s'appelle pareil dans les deux langues.
                let translated = prints.iter().filter(|p| p.name_fr != p.name_en).map(|p| p.name_fr.as_str());
                let same_name = |fr: &String| {
                    fr.match_indices(&name_en).any(|(at, _)| !fr[at + name_en.len()..].starts_with(char::is_alphabetic))
                };
                let name_fr = species_name(translated).filter(|fr| !same_name(fr)).unwrap_or_else(|| name_en.clone());
                let owned = |p: &Print| owned_map.get(&p.id).copied().unwrap_or(0);
                // Une carte possédée, sinon une carte au nom de l'espèce, sinon la première.
                let shown = (prints.iter().find(|p| owned(p) > 0 && p.image_url.is_some()))
                    .or_else(|| prints.iter().find(|p| p.name_en == name_en && p.image_url.is_some()))
                    .or(prints.first())?;
                Some(PokedexSlotRecord {
                    pokedex_number,
                    name_fr,
                    name_en,
                    representative_card_id: shown.id.clone(),
                    image_url: shown.image_url.clone(),
                    owned_quantity: prints.iter().map(owned).sum(),
                    total_prints: prints.len() as u32,
                })
            })
            .collect();
        let owned_species = slots.iter().filter(|s| s.owned_quantity > 0).count() as u32;
        Ok((owned_species, slots))
    }

    pub fn record_trade_history(
        &self,
        room_code: &str,
        my_total_cents: i64,
        partner_total_cents: i64,
        my_summary: &str,
        partner_summary: &str,
        currency: &str,
    ) -> Result<TradeHistoryRecord, DbError> {
        let conn = self.lock()?;
        let id = Uuid::new_v4().to_string();
        let completed_at = Utc::now().to_rfc3339();
        conn.execute(
            r#"
            INSERT INTO trade_history (
                id, room_code, my_total_cents, partner_total_cents,
                my_summary, partner_summary, completed_at, currency
            )
            VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
            "#,
            params![
                id,
                room_code,
                my_total_cents,
                partner_total_cents,
                my_summary,
                partner_summary,
                completed_at,
                currency,
            ],
        )?;
        Ok(TradeHistoryRecord {
            id,
            room_code: room_code.to_string(),
            my_total_cents,
            partner_total_cents,
            my_summary: my_summary.to_string(),
            partner_summary: partner_summary.to_string(),
            completed_at,
            currency: currency.to_string(),
        })
    }

    pub fn list_trade_history(&self) -> Result<Vec<TradeHistoryRecord>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            "SELECT id, room_code, my_total_cents, partner_total_cents, my_summary, partner_summary, completed_at, currency \
             FROM trade_history ORDER BY completed_at DESC LIMIT 50",
        )?;
        let rows = stmt.query_map([], |r| {
            Ok(TradeHistoryRecord {
                id: r.get(0)?,
                room_code: r.get(1)?,
                my_total_cents: r.get(2)?,
                partner_total_cents: r.get(3)?,
                my_summary: r.get(4)?,
                partner_summary: r.get(5)?,
                completed_at: r.get(6)?,
                currency: r.get(7)?,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Calcule la courbe historique réelle du portefeuille sur `days` jours (Valeur marché vs Investi)
    /// à partir des `price_quotes` réelles en base.
    pub fn compute_portfolio_history(&self, days: u32) -> Result<Vec<PortfolioHistoryPoint>, DbError> {
        let entries = self.list_collection_entries(None)?;
        let now = Utc::now();
        let buckets: Vec<i64> = match days {
            0..=7 => vec![7, 6, 5, 4, 3, 2, 1, 0],
            8..=30 => vec![30, 25, 20, 15, 10, 7, 3, 0],
            31..=90 => vec![90, 75, 60, 45, 30, 15, 7, 0],
            _ => vec![365, 300, 240, 180, 120, 60, 30, 0],
        };

        let conn = self.lock()?;
        let mut quote_stmt = conn.prepare(
            r#"
            SELECT price_cents
            FROM price_quotes
            WHERE item_kind = ?1
              AND catalog_id = ?2
              AND language = ?3
              AND ((?4 IS NULL AND graded_key IS NULL) OR graded_key = ?4)
              AND recorded_at <= ?5
            ORDER BY recorded_at DESC
            LIMIT 1
            "#,
        )?;
        let mut earliest_stmt = conn.prepare(
            r#"
            SELECT price_cents
            FROM price_quotes
            WHERE item_kind = ?1
              AND catalog_id = ?2
              AND language = ?3
              AND ((?4 IS NULL AND graded_key IS NULL) OR graded_key = ?4)
            ORDER BY recorded_at ASC
            LIMIT 1
            "#,
        )?;

        let mut points = Vec::with_capacity(buckets.len());
        for d in buckets {
            let cutoff = now - Duration::days(d);
            let cutoff_str = cutoff.to_rfc3339();
            let mut market_sum = 0i64;
            let mut invested_sum = 0i64;

            for entry in &entries {
                // Mêmes replis que la valeur affichée : cote Cardmarket, puis langue de
                // l'exemplaire, puis EN ; pour une carte gradée sans cote à sa note, cote brute
                // × coefficient de la note.
                let gkey = entry
                    .graded
                    .as_ref()
                    .map(pricedex_domain::format_graded_key);
                let langs = pricedex_domain::valuation_languages(entry.language);
                let raw_multiplier = match (&entry.graded, entry.item_kind) {
                    (Some(g), ItemKind::Card) => {
                        pricedex_domain::graded_value_multiplier(g.company, g.grade)
                    }
                    (None, ItemKind::Card) => entry.condition.price_multiplier(),
                    _ => 1.0,
                };
                let mut candidates: Vec<(CardLanguage, Option<&str>, f64)> = Vec::new();
                if let Some(key) = gkey.as_deref() {
                    candidates.extend(langs.iter().map(|l| (*l, Some(key), 1.0)));
                }
                candidates.extend(langs.iter().map(|l| (*l, None, raw_multiplier)));

                let mut unit = 0i64;
                for (lang, key, multiplier) in candidates {
                    let at_cutoff: Option<i64> = quote_stmt
                        .query_row(
                            params![
                                entry.item_kind.as_str(),
                                entry.catalog_id,
                                lang.as_str(),
                                key,
                                cutoff_str
                            ],
                            |r| r.get(0),
                        )
                        .optional()?;
                    let cents = match at_cutoff {
                        Some(c) => Some(c),
                        None => earliest_stmt
                            .query_row(
                                params![
                                    entry.item_kind.as_str(),
                                    entry.catalog_id,
                                    lang.as_str(),
                                    key
                                ],
                                |r| r.get(0),
                            )
                            .optional()?,
                    };
                    if let Some(c) = cents {
                        unit = (c as f64 * multiplier).round() as i64;
                        break;
                    }
                }
                market_sum += unit * entry.quantity as i64;
                if let Some(cost) = entry.purchase_price_cents {
                    invested_sum += cost * entry.quantity as i64;
                }
            }

            points.push(PortfolioHistoryPoint {
                date_label: cutoff.format("%d/%m").to_string(),
                epoch_day: cutoff.timestamp().div_euclid(86_400),
                market_value_cents: market_sum,
                invested_cents: invested_sum,
            });
        }
        Ok(points)
    }

    /// Cote Cardmarket jour par jour, sur `days` jours, des cartes et scellés de la collection.
    /// Les moyennes d'amorce (30 et 7 jours) n'y sont pas : ce ne sont pas des relevés du jour.
    /// Quand la cote passe de la tendance à l'estimation (ou l'inverse), la série repart de là :
    /// comparer les deux montrerait une hausse ou une baisse qui n'a pas eu lieu.
    pub fn owned_price_series(&self, days: u32) -> Result<Vec<OwnedPriceSeries>, DbError> {
        let since = (Utc::now() - Duration::days(i64::from(days))).date_naive();
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT q.item_kind, q.catalog_id, substr(q.recorded_at, 1, 10) AS day, q.price_cents,
                   q.source
            FROM (SELECT DISTINCT item_kind, catalog_id FROM collection_entries) e
            JOIN price_quotes q ON q.item_kind = e.item_kind AND q.catalog_id = e.catalog_id
            WHERE q.language = 'FR'
              AND q.graded_key IS NULL
              AND q.source IN ('cardmarket_trend', 'cardmarket_estimate')
              AND substr(q.recorded_at, 1, 10) >= ?1
            ORDER BY q.item_kind, q.catalog_id, q.recorded_at
            "#,
        )?;
        let mut rows = stmt.query(params![since.format("%Y-%m-%d").to_string()])?;
        let mut series: Vec<OwnedPriceSeries> = Vec::new();
        let mut last_source = String::new();
        while let Some(r) = rows.next()? {
            let kind: String = r.get(0)?;
            let catalog_id: String = r.get(1)?;
            let day: String = r.get(2)?;
            let cents: i64 = r.get(3)?;
            let source: String = r.get(4)?;
            let (Some(item_kind), Ok(day)) =
                (ItemKind::from_str_code(&kind), NaiveDate::parse_from_str(&day, "%Y-%m-%d"))
            else {
                continue;
            };
            let same = series
                .last()
                .is_some_and(|s| s.item_kind == item_kind && s.catalog_id == catalog_id);
            if !same {
                series.push(OwnedPriceSeries { item_kind, catalog_id, days: Vec::new() });
            }
            let current = &mut series.last_mut().expect("série ajoutée juste au-dessus").days;
            if source != last_source {
                current.clear();
                last_source = source;
            }
            match current.last_mut() {
                // Plusieurs relevés le même jour : le dernier fait foi.
                Some(last) if last.0 == day => last.1 = cents,
                _ => current.push((day, cents)),
            }
        }
        Ok(series)
    }

    /// Top hausses et baisses du marché (en priorité parmi la collection, sinon tout le catalogue).
    pub fn compute_top_movers(&self, limit: usize) -> Result<Vec<CardMoverRecord>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            WITH ranked AS (
                SELECT catalog_id, price_cents, recorded_at,
                       ROW_NUMBER() OVER (PARTITION BY catalog_id ORDER BY recorded_at ASC) AS rn_first,
                       ROW_NUMBER() OVER (PARTITION BY catalog_id ORDER BY recorded_at DESC) AS rn_last
                FROM price_quotes
                WHERE item_kind = 'card' AND language = 'FR' AND graded_key IS NULL AND source IN ('cardmarket_trend', 'cardmarket_estimate')
            )
            SELECT c.id, c.name_fr, c.number, NULLIF(c.image_url, ''),
                   f.price_cents AS first_price,
                   l.price_cents AS last_price,
                   c.name_en
            FROM cards c
            JOIN ranked f ON f.catalog_id = c.id AND f.rn_first = 1
            JOIN ranked l ON l.catalog_id = c.id AND l.rn_last = 1
            WHERE f.price_cents >= 200 AND l.price_cents > 0 AND f.price_cents != l.price_cents
            ORDER BY ABS(CAST(l.price_cents - f.price_cents AS REAL) / f.price_cents) DESC
            LIMIT ?1
            "#,
        )?;
        let rows = stmt.query_map(params![limit.max(1) as i64], |r| {
            let prev: i64 = r.get(4)?;
            let curr: i64 = r.get(5)?;
            let delta = ((curr - prev) as f32 / prev as f32) * 100.0;
            Ok(CardMoverRecord {
                card_id: r.get(0)?,
                name_fr: r.get(1)?,
                name_en: r.get(6)?,
                number: r.get(2)?,
                image_url: r.get(3)?,
                previous_cents: prev,
                current_cents: curr,
                delta_percent: delta,
            })
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Retourne toutes les cartes correspondant à un Pokémon précis (ex. « Dracaufeu ») sur toutes les extensions.
    pub fn list_cards_by_pokemon_name(&self, name_query: &str, limit: usize) -> Result<Vec<Card>, DbError> {
        let q = name_query.trim();
        if q.is_empty() {
            return Ok(Vec::new());
        }
        let pattern = format!("%{}%", q.to_lowercase());
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT id, game, set_id, number, name_fr, name_en, name_jp, rarity,
                   illustrator, pokedex_number, default_finish, image_url, visual_hash
            FROM cards
            WHERE LOWER(name_fr) LIKE ?1
               OR LOWER(name_en) LIKE ?1
               OR LOWER(COALESCE(name_jp, '')) LIKE ?1
            ORDER BY
                CASE WHEN set_id LIKE 'pkmn-jp-%' THEN 1 ELSE 0 END,
                CASE WHEN image_url IS NOT NULL AND image_url != '' THEN 0 ELSE 1 END,
                set_id DESC,
                CAST(number AS INTEGER),
                number
            LIMIT ?2
            "#,
        )?;
        let rows = stmt.query_map(params![pattern, limit.max(1) as i64], row_to_card)?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    pub fn delete_binder(&self, binder_id: &str) -> Result<(), DbError> {
        let conn = self.lock()?;
        conn.execute("DELETE FROM binders WHERE id = ?1", params![binder_id])?;
        Ok(())
    }

    /// Cartes contenues dans un classeur personnalisé (groupées par carte avec quantité cumulée).
    pub fn list_custom_binder_slots(&self, binder_id: &str) -> Result<Vec<(Card, u32)>, DbError> {
        let conn = self.lock()?;
        let mut stmt = conn.prepare(
            r#"
            SELECT c.id, c.game, c.set_id, c.number, c.name_fr, c.name_en, c.name_jp, c.rarity,
                   c.illustrator, c.pokedex_number, c.default_finish, c.image_url, c.visual_hash,
                   SUM(e.quantity) AS total_qty
            FROM collection_entries e
            JOIN cards c ON c.id = e.catalog_id
            WHERE e.item_kind = 'card' AND e.binder_id = ?1
            GROUP BY c.id
            ORDER BY MAX(e.updated_at) DESC
            "#,
        )?;
        let rows = stmt.query_map(params![binder_id], |r| {
            let card = row_to_card(r)?;
            let qty: u32 = r.get(13)?;
            Ok((card, qty))
        })?;
        rows.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
    }

    /// Statistiques globales du catalogue embarqué (sets, cartes, empreintes dHash, produits scellés).
    pub fn catalog_stats(&self) -> Result<(u32, u32, u32, u32), DbError> {
        let conn = self.lock()?;
        let sets: u32 = conn.query_row("SELECT COUNT(*) FROM card_sets", [], |r| r.get(0))?;
        let cards: u32 = conn.query_row("SELECT COUNT(*) FROM cards", [], |r| r.get(0))?;
        let hashed: u32 = conn.query_row(
            "SELECT COUNT(*) FROM cards WHERE visual_hash IS NOT NULL",
            [],
            |r| r.get(0),
        )?;
        let sealed: u32 =
            conn.query_row("SELECT COUNT(*) FROM sealed_products", [], |r| r.get(0))?;
        Ok((sets, cards, hashed, sealed))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::seed::seed_pokemon_starter_catalog;
    use pricedex_domain::{CardCondition, CardFinish};

    #[test]
    fn a_species_is_not_named_after_one_of_its_cards() {
        let name = |cards: &[&str]| species_name(cards.iter().copied()).unwrap();
        assert_eq!(name(&["Raichu d'Alola", "Raichu", "Raichu-GX"]), "Raichu");
        assert_eq!(name(&["Ectoplasma-ex", "Ectoplasma", "Ectoplasma obscur"]), "Ectoplasma");
        assert_eq!(name(&["Flygon - 110/160 (Cosmos Holo)", "Flygon", "Flygon ex"]), "Flygon");
        assert_eq!(name(&["Thundurus - 052/198"]), "Thundurus");
        assert_eq!(name(&["Arceus-VSTAR", "Arceus V"]), "Arceus");
        // Ces noms contiennent un tiret, un point ou une lettre finale qui leur appartiennent.
        assert_eq!(name(&["Ho-Oh ex", "Ho-Oh"]), "Ho-Oh");
        assert_eq!(name(&["Porygon-Z", "Porygon-Z GX"]), "Porygon-Z");
        assert_eq!(name(&["M. Mime", "M. Mime de Galar"]), "M. Mime");
        assert_eq!(species_name(std::iter::empty()), None);
    }

    #[test]
    fn wishlist_sold_duplicates_and_history_work() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let now = Utc::now();

        // Wishlist toggle
        assert!(db.toggle_wishlist("pkmn-sv3pt5-199", CardLanguage::Fr, Some(18000)).unwrap());
        assert!(db.is_in_wishlist("pkmn-sv3pt5-199").unwrap());
        assert_eq!(db.list_wishlist().unwrap().len(), 1);
        assert!(!db.toggle_wishlist("pkmn-sv3pt5-199", CardLanguage::Fr, None).unwrap());
        assert!(!db.is_in_wishlist("pkmn-sv3pt5-199").unwrap());

        // Add 2 copies -> duplicate + sell 1 copy -> realized profit
        db.upsert_collection_entry(&CollectionEntry {
            id: "e-dup".into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::NM,
            graded: None,
            quantity: 2,
            purchase_price_cents: Some(15000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        })
        .unwrap();

        assert_eq!(db.list_duplicate_card_ids().unwrap(), vec![("pkmn-sv3pt5-199".into(), 2)]);
        let sold = db.mark_entry_sold("e-dup", 22000, Currency::Eur).unwrap();
        assert_eq!(sold.realized_profit_cents, 7000);
        assert_eq!(db.total_realized_profit_cents().unwrap(), 7000);
        assert!(db.list_duplicate_card_ids().unwrap().is_empty());
        // Il reste un exemplaire : pas encore de pierre tombale.
        assert!(!db
            .export_sync_entries_json()
            .unwrap()
            .contains("\"deleted\""));

        // Portfolio history & trade log
        let hist = db.compute_portfolio_history(30).unwrap();
        assert_eq!(hist.len(), 8);
        assert_eq!(hist[7].epoch_day - hist[0].epoch_day, 30);
        assert!(hist.last().unwrap().market_value_cents > 0);

        // Mini-courbe d'une carte possédée : un point par jour, le dernier relevé du jour, et la
        // série repart quand la source change.
        let quote = |days_ago: i64, source, cents| pricedex_domain::PriceQuote {
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            graded_key: None,
            source,
            price_cents: cents,
            currency: Currency::Eur,
            sales_30d: 0,
            recorded_at: now - Duration::days(days_ago),
        };
        db.lock().unwrap().execute("DELETE FROM price_quotes", []).unwrap();
        use pricedex_domain::PriceSource::{CardmarketAverage, CardmarketEstimate, CardmarketTrend};
        db.insert_price_quote(&quote(40, CardmarketTrend, 5_000)).unwrap();
        db.insert_price_quote(&quote(6, CardmarketEstimate, 90_000)).unwrap();
        db.insert_price_quote(&quote(4, CardmarketTrend, 10_000)).unwrap();
        db.insert_price_quote(&quote(3, CardmarketAverage, 77_000)).unwrap();
        db.insert_price_quote(&quote(2, CardmarketTrend, 11_000)).unwrap();
        db.insert_price_quote(&quote(0, CardmarketTrend, 12_500)).unwrap();
        let series = db.owned_price_series(30).unwrap();
        assert_eq!(series.len(), 1);
        assert_eq!(series[0].days.iter().map(|d| d.1).collect::<Vec<_>>(), [10_000, 11_000, 12_500]);
        assert_eq!(series[0].change(), Some((25.0, 4)));
        assert_eq!(db.owned_price_series(1).unwrap()[0].change(), None);

        let tr = db
            .record_trade_history("PDX-42", 19800, 19500, "Dracaufeu ex", "Noctali", "EUR")
            .unwrap();
        assert_eq!(tr.room_code, "PDX-42");
        assert_eq!(db.list_trade_history().unwrap().len(), 1);

        // Vendre le dernier exemplaire laisse une pierre tombale pour la synchronisation.
        db.mark_entry_sold("e-dup", 22000, Currency::Eur).unwrap();
        let export: Vec<pricedex_domain::SyncEntry> =
            serde_json::from_str(&db.export_sync_entries_json().unwrap()).unwrap();
        assert_eq!(export.len(), 1);
        assert!(export[0].deleted);
        assert_eq!(export[0].entry.id, "e-dup");
    }

    #[test]
    fn owned_cards_are_counted_once_per_set() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();
        let now = Utc::now();
        let entry = |id: &str, catalog_id: &str, finish: CardFinish| CollectionEntry {
            id: id.into(),
            binder_id: None,
            item_kind: ItemKind::Card,
            catalog_id: catalog_id.into(),
            language: CardLanguage::Fr,
            finish,
            condition: CardCondition::NM,
            graded: None,
            quantity: 1,
            purchase_price_cents: None,
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: None,
            created_at: now,
            updated_at: now,
        };
        assert!(db.owned_card_count_by_set().unwrap().is_empty());
        // Two copies of the same card count once; another card of the set counts too.
        db.upsert_collection_entry(&entry("a", "pkmn-sv3pt5-199", CardFinish::AltArt))
            .unwrap();
        db.upsert_collection_entry(&entry("b", "pkmn-sv3pt5-199", CardFinish::Normal))
            .unwrap();
        db.upsert_collection_entry(&entry("c", "pkmn-sv3pt5-198", CardFinish::AltArt))
            .unwrap();
        db.upsert_collection_entry(&entry("d", "pkmn-sv8pt5-161", CardFinish::Normal))
            .unwrap();

        let mut owned: Vec<String> = db
            .list_owned_cards()
            .unwrap()
            .into_iter()
            .map(|c| c.id)
            .collect();
        owned.sort();
        assert_eq!(
            owned,
            vec!["pkmn-sv3pt5-198", "pkmn-sv3pt5-199", "pkmn-sv8pt5-161"]
        );

        let mut counts = db.owned_card_count_by_set().unwrap();
        counts.sort();
        let set_of = |card: &str| db.get_card_by_id(card).unwrap().unwrap().set_id;
        let mut expected = vec![
            (set_of("pkmn-sv3pt5-199"), 2),
            (set_of("pkmn-sv8pt5-161"), 1),
        ];
        expected.sort();
        assert_eq!(counts, expected);
    }
}
