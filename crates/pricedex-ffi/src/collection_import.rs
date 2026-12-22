//! Import d'une collection venue d'une autre application : aperçu, puis ajout des lignes retenues.

use pricedex_db::collection_import::{ImportMatch, ImportPreview, ImportRow};
use pricedex_domain::{
    CardCondition, CardFinish, CardLanguage, Currency, GradedInfo, GradingCompany, ItemKind,
};

use crate::{finish_label, FfiError, PriceDexEngine};

/// Au-delà, ce n'est pas la liste d'une collection : on ne charge pas le fichier en mémoire.
const MAX_FILE_BYTES: usize = 20_000_000;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum FfiImportMatch {
    Sure,
    Check,
    NotFound,
}

/// Carte ou scellé du catalogue, tel qu'il s'affiche dans l'aperçu.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiImportItem {
    pub catalog_id: String,
    pub item_kind: String,
    pub name: String,
    /// Extension et numéro ; vide pour un scellé.
    pub origin: String,
    pub image_url: Option<String>,
    /// Version à enregistrer si c'est bien cette carte.
    pub finish: String,
    /// Version, langue, état ou note : « Reverse, FR, NM ».
    pub details: String,
    /// Le même exemplaire est déjà dans la collection.
    pub already_owned: bool,
}

/// Ligne lue dans un fichier. L'app change `item` quand l'utilisateur choisit une autre carte, puis
/// rend les lignes à garder à `import_collection_rows`.
#[derive(Debug, Clone, uniffi::Record)]
pub struct FfiImportRow {
    pub line: u32,
    /// Ce qui est écrit dans le fichier.
    pub written: String,
    pub quality: FfiImportMatch,
    pub item: Option<FfiImportItem>,
    pub alternatives: Vec<FfiImportItem>,
    pub language: String,
    pub condition: String,
    pub graded_company: Option<String>,
    pub graded_score: Option<f32>,
    pub graded_cert: Option<String>,
    pub quantity: u32,
    pub purchase_price_cents: Option<i64>,
    pub purchase_currency: String,
    /// AAAA-MM-JJ.
    pub acquired_at: Option<String>,
    pub notes: Option<String>,
}

#[uniffi::export]
impl PriceDexEngine {
    /// Lit un fichier de collection (CSV, texte ou Excel) sans rien enregistrer. Une à deux secondes pour
    /// quelques milliers de lignes : à appeler hors du fil d'affichage.
    pub fn read_collection_file(&self, content: Vec<u8>) -> Result<Vec<FfiImportRow>, FfiError> {
        let english = self.english();
        if content.len() > MAX_FILE_BYTES {
            return Err(FfiError::InvalidArgument {
                msg: if english { "this file is too large" } else { "ce fichier est trop gros" }.into(),
            });
        }
        let preview = self.db.read_collection_file(&content).map_err(|_| FfiError::InvalidArgument {
            msg: if english {
                "no card list found: the file needs a column with the card names or numbers"
            } else {
                "aucune liste de cartes trouvée : il faut une colonne avec le nom ou le numéro des cartes"
            }
            .into(),
        })?;
        Ok(preview.rows.iter().map(|r| self.to_ffi_import_row(r, &preview)).collect())
    }

    /// Ajoute ces lignes à la collection, toutes ou aucune ; celles sans carte sont ignorées.
    pub fn import_collection_rows(&self, rows: Vec<FfiImportRow>) -> Result<u32, FfiError> {
        let rows: Vec<ImportRow> = rows.into_iter().map(from_ffi_import_row).collect();
        self.db
            .import_rows(&rows)
            .map(|n| n as u32)
            .map_err(|e| FfiError::Database { msg: e.to_string() })
    }
}

impl PriceDexEngine {
    fn to_ffi_import_row(&self, r: &ImportRow, preview: &ImportPreview) -> FfiImportRow {
        let state = r.graded.as_ref().map_or_else(
            || r.condition.as_str().to_string(),
            |g| format!("{} {}", g.company.as_str(), g.grade),
        );
        let item = |id: &String| -> Option<FfiImportItem> {
            let i = preview.items.get(id)?;
            let set = self.shown(i.set_fr.clone(), &i.set_en);
            let finish = preview.finish_of(r, id);
            let version = (finish != CardFinish::Normal).then(|| finish_label(finish, self.english()).to_string());
            let language = r.language.as_str().to_string();
            Some(FfiImportItem {
                catalog_id: id.clone(),
                item_kind: i.kind.as_str().to_string(),
                name: self.shown(i.name_fr.clone(), &i.name_en),
                origin: joined([set, i.number.clone()]),
                image_url: i.image_url.clone(),
                finish: finish.as_str().to_string(),
                details: match i.kind {
                    ItemKind::Sealed => language,
                    ItemKind::Card => joined([version.unwrap_or_default(), language, state.clone()]),
                },
                already_owned: preview.already_owned(r, id),
            })
        };
        FfiImportRow {
            line: r.line,
            written: r.written.clone(),
            quality: match r.quality {
                ImportMatch::Sure => FfiImportMatch::Sure,
                ImportMatch::Check => FfiImportMatch::Check,
                ImportMatch::NotFound => FfiImportMatch::NotFound,
            },
            item: r.catalog_id.as_ref().and_then(item),
            alternatives: r.alternatives.iter().filter_map(item).collect(),
            language: r.language.as_str().to_string(),
            condition: r.condition.as_str().to_string(),
            graded_company: r.graded.as_ref().map(|g| g.company.as_str().to_string()),
            graded_score: r.graded.as_ref().map(|g| g.grade),
            graded_cert: r.graded.as_ref().and_then(|g| g.cert_number.clone()),
            quantity: r.quantity,
            purchase_price_cents: r.purchase_price_cents,
            purchase_currency: r.purchase_currency.as_str().to_string(),
            acquired_at: r.acquired_at.map(|d| d.to_string()),
            notes: r.notes.clone(),
        }
    }
}

fn joined<const N: usize>(parts: [String; N]) -> String {
    parts.into_iter().filter(|p| !p.is_empty()).collect::<Vec<_>>().join(", ")
}

fn from_ffi_import_row(r: FfiImportRow) -> ImportRow {
    let company = r.graded_company.as_deref().and_then(GradingCompany::from_str_code);
    ImportRow {
        line: r.line,
        written: r.written,
        item_kind: r.item.as_ref().and_then(|i| ItemKind::from_str_code(&i.item_kind)).unwrap_or(ItemKind::Card),
        finish: r.item.as_ref().and_then(|i| CardFinish::from_str_code(&i.finish)).unwrap_or(CardFinish::Normal),
        written_finish: None,
        catalog_id: r.item.map(|i| i.catalog_id),
        quality: ImportMatch::Sure,
        alternatives: Vec::new(),
        language: CardLanguage::from_str_code(&r.language).unwrap_or(CardLanguage::Fr),
        condition: CardCondition::from_str_code(&r.condition).unwrap_or(CardCondition::NM),
        graded: company.zip(r.graded_score).map(|(company, grade)| GradedInfo {
            company,
            grade,
            cert_number: r.graded_cert,
        }),
        quantity: r.quantity,
        purchase_price_cents: r.purchase_price_cents,
        purchase_currency: Currency::from_str_code(&r.purchase_currency).unwrap_or(Currency::Eur),
        acquired_at: r.acquired_at.and_then(|d| d.parse().ok()),
        notes: r.notes,
    }
}
