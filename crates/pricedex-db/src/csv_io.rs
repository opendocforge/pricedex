use std::collections::HashMap;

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

    /// Importe un CSV de manière universelle : détecte automatiquement le séparateur (`,` ou `;`)
    /// et le format (**PriceDex**, **PokéCardex**, **PokéItem**), avec résolution des cartes dans le catalogue.
    pub fn import_collection_csv(
        &self,
        csv_data: &str,
        binder_id: Option<String>,
    ) -> Result<usize, DbError> {
        let trimmed = csv_data.trim_start_matches('\u{feff}').trim();
        if trimmed.is_empty() {
            return Ok(0);
        }

        let first_line = trimmed.lines().next().unwrap_or("");
        let delimiter = if first_line.matches(';').count() > first_line.matches(',').count() {
            b';'
        } else {
            b','
        };

        // Si le format natif PriceDex (`catalog_id`) est détecté, utiliser le décodeur typé rapide.
        if first_line.to_ascii_lowercase().contains("catalog_id") && delimiter == b',' {
            return self.import_native_csv(trimmed, binder_id);
        }

        // Sinon, import flexible compatible PokéCardex / PokéItem / tableurs FR & EN.
        let mut rdr = csv::ReaderBuilder::new()
            .delimiter(delimiter)
            .flexible(true)
            .from_reader(trimmed.as_bytes());

        let headers: Vec<String> = rdr
            .headers()?
            .iter()
            .map(normalize_header)
            .collect();
        let col = |names: &[&str]| -> Option<usize> {
            headers.iter().position(|h| names.iter().any(|n| h == n))
        };

        let idx_name = col(&["nom", "name", "carte", "card", "card_name", "name_fr"]);
        let idx_num = col(&["numero", "number", "num", "card_number", "no"]);
        let idx_set = col(&["extension", "set", "serie", "series", "set_code", "code"]);
        let idx_qty = col(&["quantite", "quantity", "qty", "nombre", "qte"]);
        let idx_lang = col(&["langue", "language", "lang"]);
        let idx_cond = col(&["etat", "condition", "state"]);
        let idx_finish = col(&["version", "variante", "finish", "variant", "reverse"]);
        let idx_price = col(&[
            "prix_achat",
            "purchase_price",
            "prix",
            "price",
            "unit_price",
            "achat",
        ]);
        let idx_currency = col(&["devise", "currency"]);
        let idx_notes = col(&["notes", "note", "commentaire"]);

        // Index léger du catalogue pour associer rapidement `(nom, numéro)` -> `card.id`.
        let all_cards = self.list_all_cards(50_000)?;
        let mut by_num_name: HashMap<(String, String), String> = HashMap::new();
        let mut by_name: HashMap<String, String> = HashMap::new();
        for c in &all_cards {
            let n_fr = c.name_fr.to_ascii_lowercase();
            let n_en = c.name_en.to_ascii_lowercase();
            let short_num = c.number.split('/').next().unwrap_or(&c.number).trim_start_matches('0').to_string();
            by_num_name.insert((short_num.clone(), n_fr.clone()), c.id.clone());
            by_num_name.insert((short_num, n_en.clone()), c.id.clone());
            by_name.entry(n_fr).or_insert_with(|| c.id.clone());
            by_name.entry(n_en).or_insert_with(|| c.id.clone());
        }

        let now = Utc::now();
        let mut imported = 0usize;

        for rec in rdr.records() {
            let rec = rec?;
            let get = |idx: Option<usize>| -> String {
                idx.and_then(|i| rec.get(i))
                    .map(|s| s.trim().to_string())
                    .unwrap_or_default()
            };

            let name = get(idx_name);
            let num = get(idx_num);
            let set_hint = get(idx_set);
            if name.is_empty() && num.is_empty() {
                continue;
            }

            let short_num = num.split('/').next().unwrap_or(&num).trim_start_matches('0').to_string();
            let lower_name = name.to_ascii_lowercase();
            let catalog_id = by_num_name
                .get(&(short_num.clone(), lower_name.clone()))
                .or_else(|| by_name.get(&lower_name))
                .cloned()
                .or_else(|| {
                    // Recherche FTS hors-ligne en dernier recours
                    let q = if !num.is_empty() && !name.is_empty() {
                        format!("{name} {num}")
                    } else if !name.is_empty() {
                        name.clone()
                    } else {
                        num.clone()
                    };
                    self.search_cards(&q, 1).ok()?.into_iter().next().map(|c| c.id)
                })
                .unwrap_or_else(|| {
                    format!(
                        "import-{}-{}",
                        set_hint.to_ascii_lowercase().replace(' ', "-"),
                        if !num.is_empty() { num.clone() } else { name.clone() }
                    )
                });

            let qty = get(idx_qty).parse::<u32>().unwrap_or(1).max(1);
            let language = parse_flexible_lang(&get(idx_lang));
            let condition = parse_flexible_condition(&get(idx_cond));
            let finish = parse_flexible_finish(&get(idx_finish));
            let purchase_currency =
                Currency::from_str_code(&get(idx_currency)).unwrap_or(Currency::Eur);
            let purchase_price_cents = parse_price_cents(&get(idx_price));
            let notes_raw = get(idx_notes);

            let entry = CollectionEntry {
                id: Uuid::new_v4().to_string(),
                binder_id: binder_id.clone(),
                item_kind: ItemKind::Card,
                catalog_id,
                language,
                finish,
                condition,
                graded: None,
                quantity: qty,
                purchase_price_cents,
                purchase_currency,
                acquired_at: None,
                notes: if notes_raw.is_empty() {
                    Some("Import CSV".into())
                } else {
                    Some(notes_raw)
                },
                created_at: now,
                updated_at: now,
            };
            self.upsert_collection_entry(&entry)?;
            imported += 1;
        }
        Ok(imported)
    }

    fn import_native_csv(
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

            let purchase_price_cents = parse_price_cents(&row.purchase_price);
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

fn normalize_header(raw: &str) -> String {
    raw.trim()
        .to_lowercase()
        .replace(['é', 'è', 'ê'], "e")
        .replace('à', "a")
        .replace([' ', '-'], "_")
}

fn parse_price_cents(raw: &str) -> Option<i64> {
    let cleaned: String = raw
        .trim()
        .replace(',', ".")
        .chars()
        .filter(|c| c.is_ascii_digit() || *c == '.')
        .collect();
    if cleaned.is_empty() {
        return None;
    }
    cleaned.parse::<f64>().ok().map(|v| (v * 100.0).round() as i64)
}

fn parse_flexible_lang(raw: &str) -> CardLanguage {
    let s = raw.trim().to_ascii_lowercase();
    if s.starts_with("fr") {
        CardLanguage::Fr
    } else if s.starts_with("en") || s.starts_with("ang") {
        CardLanguage::En
    } else if s.starts_with("jp") || s.starts_with("ja") || s.contains("japon") {
        CardLanguage::Jp
    } else {
        CardLanguage::from_str_code(&s).unwrap_or(CardLanguage::Fr)
    }
}

fn parse_flexible_condition(raw: &str) -> CardCondition {
    let s = raw.trim().to_ascii_lowercase();
    match s.as_str() {
        "neuve" | "mint" | "m" | "mt" => CardCondition::MT,
        "proche du neuf" | "near mint" | "nm" | "" => CardCondition::NM,
        "excellente" | "excellent" | "ex" => CardCondition::EX,
        "bonne" | "bon" | "good" | "gd" => CardCondition::GD,
        "jouee" | "jouée" | "played" | "pl" => CardCondition::PL,
        "abimee" | "abîmée" | "poor" | "po" => CardCondition::PO,
        _ => CardCondition::from_str_code(&s).unwrap_or(CardCondition::NM),
    }
}

fn parse_flexible_finish(raw: &str) -> CardFinish {
    let s = raw.trim().to_ascii_lowercase();
    if s.contains("reverse") || s == "1" || s == "oui" || s == "true" {
        CardFinish::ReverseHolo
    } else if s.contains("holo") {
        CardFinish::Holo
    } else if s.contains("alt") || s.contains("sir") || s.contains("sar") {
        CardFinish::AltArt
    } else if s.contains("1st") || s.contains("edition 1") || s.contains("ed1") {
        CardFinish::FirstEdition
    } else {
        CardFinish::from_str_code(&s).unwrap_or(CardFinish::Normal)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::seed::seed_pokemon_starter_catalog;

    #[test]
    fn imports_pokecardex_and_pokeitem_csv_formats() {
        let db = PriceDexDb::open_in_memory().unwrap();
        seed_pokemon_starter_catalog(&db).unwrap();

        let pokecardex = "Extension;Numéro;Nom;Quantité;État;Langue;Version\n151;199/165;Dracaufeu ex;2;Near Mint;Français;Alt Art\n";
        let n1 = db.import_collection_csv(pokecardex, None).unwrap();
        assert_eq!(n1, 1);

        let pokeitem = "Name,Set,Number,Language,Condition,Quantity,Purchase price\nCharizard ex,151,199/165,JP,Excellent,1,145.50 €\n";
        let n2 = db.import_collection_csv(pokeitem, None).unwrap();
        assert_eq!(n2, 1);

        let entries = db.list_collection_entries(None).unwrap();
        assert_eq!(entries.len(), 2);
        assert!(entries.iter().all(|e| e.catalog_id == "pkmn-sv3pt5-199"));
        assert!(entries.iter().any(|e| e.language == CardLanguage::Jp && e.condition == CardCondition::EX));
    }
}
