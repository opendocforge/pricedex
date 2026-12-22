use std::collections::HashMap;

use serde::{Deserialize, Serialize};

use crate::{DbError, PriceDexDb};

#[derive(Debug, Serialize, Deserialize)]
pub struct CsvCollectionRow {
    pub item_kind: String,
    pub catalog_id: String,
    pub language: String,
    pub finish: String,
    pub condition: String,
    pub graded_company: String,
    pub graded_score: String,
    pub graded_cert: String,
    pub quantity: u32,
    pub purchase_price: String,
    pub purchase_currency: String,
    pub acquired_at: String,
    pub notes: String,
    /// Pour lire le fichier ailleurs, et retrouver la carte si son identifiant change.
    pub name: String,
    pub set: String,
    pub number: String,
}

impl PriceDexDb {
    /// Exports the user's entire collection to open standard CSV (zero vendor lock-in).
    pub fn export_collection_csv(&self) -> Result<String, DbError> {
        let entries = self.list_collection_entries(None)?;
        let sealed: HashMap<String, String> =
            self.list_sealed_products()?.into_iter().map(|p| (p.id, p.name_fr)).collect();
        let sets: HashMap<String, String> = self.list_sets(None)?.into_iter().map(|s| (s.id, s.name_fr)).collect();
        let mut wtr = csv::Writer::from_writer(Vec::new());

        for entry in entries {
            let (g_company, g_score, g_cert) = match entry.graded {
                Some(g) => (
                    g.company.as_str().to_string(),
                    format!("{:.1}", g.grade),
                    g.cert_number.unwrap_or_default(),
                ),
                None => (String::new(), String::new(), String::new()),
            };

            let price_str = entry
                .purchase_price_cents
                .map(|c| format!("{:.2}", c as f64 / 100.0))
                .unwrap_or_default();

            let card = self.get_card(&entry.catalog_id)?;
            let (name, set, number) = match card {
                Some(c) => (c.name_fr, sets.get(&c.set_id).cloned().unwrap_or_default(), c.number),
                None => (sealed.get(&entry.catalog_id).cloned().unwrap_or_default(), String::new(), String::new()),
            };

            wtr.serialize(CsvCollectionRow {
                item_kind: entry.item_kind.as_str().to_string(),
                catalog_id: entry.catalog_id,
                language: entry.language.as_str().to_string(),
                finish: entry.finish.as_str().to_string(),
                condition: entry.condition.as_str().to_string(),
                graded_company: g_company,
                graded_score: g_score,
                graded_cert: g_cert,
                quantity: entry.quantity,
                purchase_price: price_str,
                purchase_currency: entry.purchase_currency.as_str().to_string(),
                acquired_at: entry
                    .acquired_at
                    .map(|d| d.to_string())
                    .unwrap_or_default(),
                notes: entry.notes.unwrap_or_default(),
                name,
                set,
                number,
            })?;
        }

        let bytes = wtr.into_inner().map_err(|e| DbError::Csv(e.to_string()))?;
        String::from_utf8(bytes).map_err(|e| DbError::Csv(e.to_string()))
    }
}
