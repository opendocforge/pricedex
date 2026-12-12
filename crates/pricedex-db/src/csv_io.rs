use chrono::{NaiveDate, Utc};
use pricedex_domain::{
    CardCondition, CardFinish, CardLanguage, CollectionEntry, Currency, GradedInfo, GradingCompany,
    ItemKind,
};
use serde::{Deserialize, Serialize};
use uuid::Uuid;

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
}

impl PriceDexDb {
    /// Exports the user's entire collection to open standard CSV (zero vendor lock-in).
    pub fn export_collection_csv(&self) -> Result<String, DbError> {
        let entries = self.list_collection_entries(None)?;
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
            })?;
        }

        let bytes = wtr.into_inner().map_err(|e| DbError::Csv(e.to_string()))?;
        String::from_utf8(bytes).map_err(|e| DbError::Csv(e.to_string()))
    }

    /// Imports collection rows from CSV and returns the number of inserted entries.
    pub fn import_collection_csv(
        &self,
        csv_data: &str,
        binder_id: Option<String>,
    ) -> Result<usize, DbError> {
        let mut rdr = csv::Reader::from_reader(csv_data.as_bytes());
        let mut imported = 0usize;
        let now = Utc::now();

        for result in rdr.deserialize::<CsvCollectionRow>() {
            let row = result?;
            let item_kind = ItemKind::from_str_code(&row.item_kind).unwrap_or(ItemKind::Card);
            let language = CardLanguage::from_str_code(&row.language).unwrap_or(CardLanguage::Fr);
            let finish = CardFinish::from_str_code(&row.finish).unwrap_or(CardFinish::Normal);
            let condition =
                CardCondition::from_str_code(&row.condition).unwrap_or(CardCondition::NM);
            let purchase_currency =
                Currency::from_str_code(&row.purchase_currency).unwrap_or(Currency::Eur);

            let graded = if !row.graded_company.trim().is_empty() {
                GradingCompany::from_str_code(row.graded_company.trim()).and_then(|company| {
                    row.graded_score.trim().parse::<f32>().ok().map(|grade| {
                        GradedInfo {
                            company,
                            grade,
                            cert_number: if row.graded_cert.trim().is_empty() {
                                None
                            } else {
                                Some(row.graded_cert.trim().to_string())
                            },
                        }
                    })
                })
            } else {
                None
            };

            let purchase_price_cents = if row.purchase_price.trim().is_empty() {
                None
            } else {
                row.purchase_price
                    .trim()
                    .replace(',', ".")
                    .parse::<f64>()
                    .ok()
                    .map(|v| (v * 100.0).round() as i64)
            };

            let acquired_at = if row.acquired_at.trim().is_empty() {
                None
            } else {
                NaiveDate::parse_from_str(row.acquired_at.trim(), "%Y-%m-%d").ok()
            };

            let entry = CollectionEntry {
                id: Uuid::new_v4().to_string(),
                binder_id: binder_id.clone(),
                item_kind,
                catalog_id: row.catalog_id.trim().to_string(),
                language,
                finish,
                condition,
                graded,
                quantity: row.quantity.max(1),
                purchase_price_cents,
                purchase_currency,
                acquired_at,
                notes: if row.notes.trim().is_empty() {
                    None
                } else {
                    Some(row.notes)
                },
                created_at: now,
                updated_at: now,
            };

            self.upsert_collection_entry(&entry)?;
            imported += 1;
        }

        Ok(imported)
    }
}
