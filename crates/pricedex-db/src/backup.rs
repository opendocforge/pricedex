//! Sauvegarde légère : seulement ce que l'utilisateur a saisi (collection, classeurs, wishlist,
//! alertes, ventes, échanges). Le catalogue et les cotes, qui pèsent plusieurs dizaines de Mo, se
//! retrouvent tout seuls et n'y sont pas.

use rusqlite::{types::ValueRef, Connection};
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};

use crate::{DbError, PriceDexDb};

/// Tables de l'utilisateur, dans l'ordre où les restaurer (un exemplaire pointe vers son classeur).
const USER_TABLES: &[&str] = &[
    "binders",
    "collection_entries",
    "wishlist_items",
    "price_alerts",
    "sold_entries",
    "trade_history",
    "collection_tombstones",
];

pub const BACKUP_VERSION: u32 = 1;

#[derive(Debug, Serialize, Deserialize)]
struct UserBackup {
    version: u32,
    tables: Map<String, Value>,
}

fn columns(conn: &Connection, table: &str) -> Result<Vec<String>, DbError> {
    let mut stmt = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let names = stmt.query_map([], |r| r.get::<_, String>(1))?;
    names.collect::<Result<Vec<_>, _>>().map_err(DbError::from)
}

fn to_sql(value: &Value) -> rusqlite::types::Value {
    use rusqlite::types::Value as Sql;
    match value {
        Value::Null => Sql::Null,
        Value::Bool(b) => Sql::Integer(i64::from(*b)),
        Value::Number(n) => match n.as_i64() {
            Some(i) => Sql::Integer(i),
            None => Sql::Real(n.as_f64().unwrap_or(0.0)),
        },
        Value::String(s) => Sql::Text(s.clone()),
        other => Sql::Text(other.to_string()),
    }
}

impl PriceDexDb {
    /// Sauvegarde des données de l'utilisateur, en JSON.
    pub fn export_user_backup(&self) -> Result<String, DbError> {
        let conn = self.lock()?;
        let mut tables = Map::new();
        for table in USER_TABLES {
            let names = columns(&conn, table)?;
            let mut stmt = conn.prepare(&format!("SELECT * FROM {table}"))?;
            let mut rows = stmt.query([])?;
            let mut out = Vec::new();
            while let Some(row) = rows.next()? {
                let mut item = Map::new();
                for (i, name) in names.iter().enumerate() {
                    let value = match row.get_ref(i)? {
                        ValueRef::Null | ValueRef::Blob(_) => continue,
                        ValueRef::Integer(n) => Value::from(n),
                        ValueRef::Real(f) => Value::from(f),
                        ValueRef::Text(t) => Value::from(String::from_utf8_lossy(t).into_owned()),
                    };
                    item.insert(name.clone(), value);
                }
                out.push(Value::Object(item));
            }
            tables.insert((*table).to_string(), Value::Array(out));
        }
        serde_json::to_string(&UserBackup {
            version: BACKUP_VERSION,
            tables,
        })
        .map_err(|e| DbError::CorruptData(e.to_string()))
    }

    /// Remet en place une sauvegarde après une réinstallation. Rien n'est écrasé : ce qui a été
    /// saisi entre-temps reste, la sauvegarde ne fait qu'ajouter ce qui manque. À appeler une fois
    /// le catalogue installé (un classeur pointe vers son extension). Rend le nombre de lignes
    /// restaurées.
    pub fn restore_user_backup(&self, json: &str) -> Result<usize, DbError> {
        let backup: UserBackup =
            serde_json::from_str(json).map_err(|e| DbError::CorruptData(e.to_string()))?;
        if backup.version > BACKUP_VERSION {
            return Err(DbError::CorruptData(format!(
                "sauvegarde d'une version plus récente ({})",
                backup.version
            )));
        }
        let mut conn = self.lock()?;
        let tx = conn.transaction()?;
        let mut restored = 0;
        for table in USER_TABLES {
            let known = columns(&tx, table)?;
            let Some(rows) = backup.tables.get(*table).and_then(Value::as_array) else {
                continue;
            };
            for row in rows.iter().filter_map(Value::as_object) {
                // Seules les colonnes de ce schéma sont reprises : rien du fichier ne sert de SQL.
                let cells: Vec<(&String, &Value)> =
                    known.iter().filter_map(|c| row.get(c).map(|v| (c, v))).collect();
                if cells.is_empty() {
                    continue;
                }
                let names: Vec<&str> = cells.iter().map(|(c, _)| c.as_str()).collect();
                let marks = vec!["?"; cells.len()].join(", ");
                // OR IGNORE : classeur par défaut déjà créé, extension disparue du catalogue…
                let sql =
                    format!("INSERT OR IGNORE INTO {table} ({}) VALUES ({marks})", names.join(", "));
                let values = rusqlite::params_from_iter(cells.iter().map(|(_, v)| to_sql(v)));
                match tx.execute(&sql, values) {
                    Ok(n) => restored += n,
                    // Une clé étrangère absente ne doit pas faire perdre tout le reste.
                    Err(rusqlite::Error::SqliteFailure(e, _))
                        if e.code == rusqlite::ErrorCode::ConstraintViolation => {}
                    Err(e) => return Err(e.into()),
                }
            }
        }
        crate::catalog_update::follow_merged_cards(&tx)?;
        tx.commit()?;
        Ok(restored)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::seed::seed_pokemon_starter_catalog;
    use chrono::Utc;
    use pricedex_domain::{
        AlertDirection, CardCondition, CardFinish, CardLanguage, CollectionEntry, Currency,
        ItemKind, PriceAlert,
    };

    #[test]
    fn backup_restores_the_collection_on_a_new_device_only() {
        let old = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&old).unwrap();
        let now = Utc::now();
        old.upsert_collection_entry(&CollectionEntry {
            id: "e1".into(),
            binder_id: Some("binder-default-151-fr".into()),
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            finish: CardFinish::AltArt,
            condition: CardCondition::NM,
            graded: None,
            quantity: 2,
            purchase_price_cents: Some(15_000),
            purchase_currency: Currency::Eur,
            acquired_at: None,
            notes: Some("l'original d'Élodie".into()),
            created_at: now,
            updated_at: now,
        })
        .unwrap();
        old.toggle_wishlist("pkmn-sv3pt5-199", CardLanguage::Fr, Some(9_000)).unwrap();
        old.upsert_price_alert(&PriceAlert {
            id: "a1".into(),
            item_kind: ItemKind::Card,
            catalog_id: "pkmn-sv3pt5-199".into(),
            language: CardLanguage::Fr,
            direction: AlertDirection::Below,
            threshold_cents: 10_000,
            currency: Currency::Eur,
            active: true,
            created_at: now,
        })
        .unwrap();
        let json = old.export_user_backup().unwrap();
        assert!(json.len() < 4_000, "le catalogue et les cotes n'y sont pas");

        let new = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&new).unwrap();
        assert!(new.restore_user_backup(&json).unwrap() >= 3);
        let entries = new.list_collection_entries(None).unwrap();
        assert_eq!(entries, old.list_collection_entries(None).unwrap());
        assert_eq!(new.list_active_alerts().unwrap().len(), 1);
        assert_eq!(new.list_wishlist().unwrap().len(), 1);

        // La même sauvegarde une seconde fois : rien ne change, rien n'est en double.
        assert_eq!(new.restore_user_backup(&json).unwrap(), 0);
        // Une carte ajoutée avant la restauration est gardée.
        let used = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&used).unwrap();
        let mut other = entries[0].clone();
        other.id = "e2".into();
        used.upsert_collection_entry(&other).unwrap();
        used.restore_user_backup(&json).unwrap();
        assert_eq!(used.list_collection_entries(None).unwrap().len(), 2);
        assert!(PriceDexDb::open_in_memory().unwrap().restore_user_backup("pas du json").is_err());
    }
}
