//! Ce que le scanner reconnaît en plus d'une carte nue : l'étiquette d'un boîtier de gradation, et
//! les produits scellés, par leur code-barres ou leur photo.

use std::sync::Arc;

use pricedex_domain::{CardFinish, Currency, ItemKind, SealedCategory, SealedProduct};
use pricedex_vision::{
    locate_product, normalize_barcode, parse_slab_qr_or_cert, read_slab_label, SealedIndex, SealedName, VisualIndex,
};

use chrono::Utc;

use crate::{FfiError, FfiParsedSlab, FfiSealedCandidate, FfiSealedProduct, FfiSlabLabel, PriceDexEngine};

#[uniffi::export]
impl PriceDexEngine {
    /// Société, note et certificat d'après le texte lu sur `FfiLocatedCard::label_jpeg`. Absent si
    /// la carte n'est pas en boîtier ; la note manque quand elle n'est pas lisible à coup sûr.
    pub fn read_slab_label(&self, text: String) -> Option<FfiSlabLabel> {
        read_slab_label(&text).map(|l| FfiSlabLabel {
            company: l.company.as_str().to_string(),
            grade: l.grade,
            cert_number: l.cert_number,
        })
    }

    pub fn parse_slab_qr(&self, raw_qr: String) -> Option<FfiParsedSlab> {
        parse_slab_qr_or_cert(&raw_qr)
            .map(|p| FfiParsedSlab { company: p.company.as_str().to_string(), cert_number: p.cert_number })
    }

    /// Reconnaît un produit scellé (boîte, coffret, booster, tin) sur une photo : son image et le
    /// texte lu sur toute la photo. À essayer quand aucune carte n'est reconnue. `confidence` est
    /// une probabilité, comme pour les cartes ; rien n'est proposé quand aucun produit ne colle.
    pub fn identify_sealed(&self, image_bytes: Vec<u8>, text: String, top_k: u32) -> Result<Vec<FfiSealedCandidate>, FfiError> {
        let photo = image::load_from_memory(&image_bytes).map_err(|e| FfiError::Vision { msg: e.to_string() })?;
        let found = locate_product(&photo, VisualIndex::embedded_sealed());
        let similarities = found.map(|v| v.similarities).unwrap_or_default();
        let mut out = Vec::new();
        for m in self.sealed_index()?.identify(&similarities, &text, top_k as usize) {
            if let Some(product) = self.db.get_sealed_product(&m.id).map_err(database)? {
                out.push(FfiSealedCandidate { product: self.sealed_with_price(product)?, confidence: m.confidence });
            }
        }
        Ok(out)
    }

    pub fn scan_sealed_barcode(&self, raw_barcode: String) -> Result<Option<FfiSealedProduct>, FfiError> {
        let Some(ean) = normalize_barcode(&raw_barcode) else { return Ok(None) };
        let found = self.db.find_sealed_by_ean(&ean).map_err(database)?;
        found.map(|p| self.sealed_with_price(p)).transpose()
    }
}

impl PriceDexEngine {
    fn sealed_with_price(&self, p: SealedProduct) -> Result<FfiSealedProduct, FfiError> {
        let quote = self
            .db
            .latest_shown_quote(ItemKind::Sealed, &p.id, p.language, CardFinish::Normal)
            .map_err(database)?;
        let quoted = quote.map(|q| self.fx.convert_minor(q.price_cents, q.currency, Currency::Eur));
        Ok(self.shown_sealed(p, quoted))
    }

    /// Sans cote, la valeur relevée à l'import du catalogue, signalée comme estimation.
    pub(crate) fn shown_sealed(&self, p: SealedProduct, quoted: Option<i64>) -> FfiSealedProduct {
        let catalog_value = p.catalog_value_cents();
        FfiSealedProduct {
            price_confidence: quoted.and_then(|_| self.price_confidence(&p.id, Some(Utc::now()))),
            id: p.id,
            name: self.shown(p.name_fr, &p.name_en),
            name_en: p.name_en,
            category: p.category.as_str().to_string(),
            ean_barcode: p.ean_barcode,
            language: p.language.as_str().to_string(),
            market_price_is_estimate: quoted.is_none() && catalog_value.is_some(),
            market_price_eur_cents: quoted.or(catalog_value),
        }
    }

    /// Construit au premier produit photographié, oublié quand le catalogue change.
    fn sealed_index(&self) -> Result<Arc<SealedIndex>, FfiError> {
        let mut guard =
            self.sealed.lock().map_err(|_| FfiError::Database { msg: "sealed index mutex poisoned".into() })?;
        if let Some(index) = guard.as_ref() {
            return Ok(index.clone());
        }
        let products = self.db.list_sealed_products().map_err(database)?;
        // Les cartons de revente se ressemblent tous et ne se scannent pas.
        let names = products.iter().filter(|p| p.category != SealedCategory::Case).map(|p| SealedName {
            id: &p.id,
            name_fr: &p.name_fr,
            name_en: &p.name_en,
            category: p.category.as_str(),
        });
        let index = Arc::new(SealedIndex::build(names, VisualIndex::embedded_sealed()));
        *guard = Some(index.clone());
        Ok(index)
    }
}

fn database(e: pricedex_db::DbError) -> FfiError {
    FfiError::Database { msg: e.to_string() }
}
