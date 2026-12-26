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
            name: self.sealed_name(&p),
            id: p.id,
            name_en: p.name_en,
            category: p.category.as_str().to_string(),
            ean_barcode: p.ean_barcode,
            language: p.language.as_str().to_string(),
            market_price_is_estimate: quoted.is_none() && catalog_value.is_some(),
            market_price_eur_cents: quoted.or(catalog_value),
        }
    }

    /// Nom à afficher. Une caisse le dit d'entrée, avec le nombre de produits quand Cardmarket le donne : à
    /// la fin d'un nom long, le mot disparaît, et une caisse vaut bien plus que la boîte.
    pub(crate) fn sealed_name(&self, p: &SealedProduct) -> String {
        let name = self.shown(p.name_fr.clone(), &p.name_en);
        if p.category != SealedCategory::Case {
            return name;
        }
        let listed = self.db.market_refs(&p.id).ok().and_then(|r| r.cardmarket_name);
        let size = listed.and_then(|listed| case_size(&listed, &p.name_en));
        case_name(&name, size, self.english())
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

/// Nombre de produits dans une caisse, tel que Cardmarket l'écrit dans son nom : « Hidden Fates 10 Elite
/// Trainer Box Case », face à notre « Hidden Fates Elite Trainer Box Case ». Rien quand il ne le dit pas.
fn case_size(listed: &str, name_en: &str) -> Option<u32> {
    let numbers = |s: &str| s.split(|c: char| !c.is_ascii_alphanumeric()).filter_map(|w| w.parse::<u32>().ok()).collect::<Vec<_>>();
    let ours = numbers(name_en);
    let mut added = numbers(listed).into_iter().filter(|n| !ours.contains(n));
    let size = added.next().filter(|n| (2..=100).contains(n))?;
    added.next().is_none().then_some(size)
}

/// « X Case (Exclusive) » devient « Caisse de 10 : X (Exclusive) ». Un nom où « case » dit autre chose (« Case
/// File », « Pencil Case 2024 ») ne change pas.
fn case_name(name: &str, size: Option<u32>, english: bool) -> String {
    // Les précisions entre parenthèses ou crochets viennent après le mot.
    let mut core = name.trim_end();
    while let Some(open) = [(')', '('), (']', '[')].iter().find_map(|(close, open)| core.ends_with(*close).then(|| core.rfind(*open)).flatten()) {
        core = core[..open].trim_end();
    }
    let Some(product) = core.strip_suffix(" Case").or_else(|| core.strip_suffix(" case")).filter(|p| !p.ends_with("Pencil")) else {
        return name.to_string();
    };
    let details = &name[core.len()..];
    match (size, english) {
        (Some(n), false) => format!("Caisse de {n} : {product}{details}"),
        (None, false) => format!("Caisse : {product}{details}"),
        (Some(n), true) => format!("Case of {n}: {product}{details}"),
        (None, true) => format!("Case: {product}{details}"),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_size_of_a_case_comes_from_its_cardmarket_name() {
        let ours = "Hidden Fates Elite Trainer Box Case";
        assert_eq!(case_size("Hidden Fates 10 Elite Trainer Box Case", ours), Some(10));
        assert_eq!(case_size("Hidden Fates Elite Trainer Box Case", ours), None);
        // Un nombre du nom n'est pas celui de la caisse.
        assert_eq!(case_size("151 3-Pack Blister Case", "151 3 Pack Blister Case"), None);
        assert_eq!(case_size("Back to School 2024 Case", "Back to School Case"), None);
    }

    #[test]
    fn a_case_says_so_first() {
        let etb = "Destinées Occultes Coffret Dresseur d'Élite (ETB) Case";
        assert_eq!(case_name(etb, Some(10), false), "Caisse de 10 : Destinées Occultes Coffret Dresseur d'Élite (ETB)");
        assert_eq!(case_name(etb, None, false), "Caisse : Destinées Occultes Coffret Dresseur d'Élite (ETB)");
        assert_eq!(case_name("Hidden Fates Elite Trainer Box Case", Some(10), true), "Case of 10: Hidden Fates Elite Trainer Box");
        assert_eq!(
            case_name("Faille Paradoxe ETB Pokémon Center (Exclusive) Case [Iron Valiant]", None, false),
            "Caisse : Faille Paradoxe ETB Pokémon Center (Exclusive) [Iron Valiant]"
        );
        assert_eq!(
            case_name("Célébrations ETB Pokémon Center Case [Zacian] (Exclusive)", None, false),
            "Caisse : Célébrations ETB Pokémon Center [Zacian] (Exclusive)"
        );
        for other in ["Détective Pikachu Case File", "Back to School Pencil Case 2024", "Couronne Stellaire Master Carton", "(ETB)"] {
            assert_eq!(case_name(other, Some(6), false), other);
        }
    }
}
