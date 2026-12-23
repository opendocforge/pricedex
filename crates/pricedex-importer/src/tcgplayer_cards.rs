//! Fiche TCGplayer de chaque carte (via tcgcsv.com) : prix du marché américain des cartes que
//! Cardmarket ne cote pas, et nom anglais des cartes japonaises.

use std::collections::HashMap;

use serde::Deserialize;

use crate::card_match::comparable_name;
use crate::market_sources::TcgcsvPrice;
use crate::versions::pattern_of;

/// Catégories TCGplayer des cartes Pokémon : internationales et japonaises.
pub const POKEMON: u32 = 3;
pub const POKEMON_JAPAN: u32 = 85;

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TcgProduct {
    pub product_id: i64,
    pub name: String,
    #[serde(default)]
    pub extended_data: Vec<TcgField>,
}

#[derive(Debug, Clone, Deserialize)]
pub struct TcgField {
    pub name: String,
    #[serde(default)]
    pub value: String,
}

impl TcgProduct {
    /// Numéro imprimé ; absent des scellés.
    pub fn number(&self) -> Option<&str> {
        self.field("Number").filter(|n| *n != "N/A")
    }

    /// Une carte à l'unité a une rareté, même sans numéro ; un scellé n'en a pas.
    pub fn is_card(&self) -> bool {
        self.field("Rarity").is_some_and(|r| r != "Code Card") && !self.name.contains("[Set of")
    }

    pub fn field(&self, name: &str) -> Option<&str> {
        self.extended_data.iter().find(|f| f.name == name).map(|f| f.value.as_str()).filter(|v| !v.is_empty())
    }
}

/// Produit TCGplayer déjà connu du catalogue : dans l'identifiant de la carte
/// (`pkmn-jp-tcg-709115`, `pkmn-wcd-477605`) ou dans l'adresse de son image.
pub fn catalog_product_id(card_id: &str, set_id: &str, image_url: Option<&str>) -> Option<i64> {
    // Un numéro imprimé est court (« pkmn-base1-4 ») : un identifiant TCGplayer a cinq chiffres
    // ou plus.
    let own = card_id
        .strip_prefix("pkmn-jp-tcg-")
        .or_else(|| card_id.strip_prefix(set_id)?.strip_prefix('-'))
        .filter(|tail| tail.len() >= 5)
        .and_then(|tail| tail.parse().ok());
    // L'image ne vient qu'après : une carte sans image emprunte parfois celle de sa version miroir.
    own.or_else(|| {
        image_url
            .filter(|u| u.contains("tcgplayer"))?
            .split("/product/")
            .nth(1)?
            .split(['_', '.'])
            .next()?
            .parse()
            .ok()
    })
}

/// Groupe TCGplayer d'une extension dont aucune carte ne porte d'identifiant TCGplayer.
///
/// Japonaises : le code de l'extension ouvre le nom du groupe (« SV2a: Pokemon Card 151 »).
/// Internationales : même nom (« Gym Heroes »).
pub fn group_for_set<'a>(
    set_id: &str,
    set_name_en: &str,
    groups: impl IntoIterator<Item = (u64, &'a str)>,
) -> Option<u64> {
    let mut groups = groups.into_iter();
    if let Some(code) = set_id.strip_prefix("pkmn-jp-") {
        // « SM2+ » chez TCGplayer, « SM2p » au catalogue.
        let code = code.to_lowercase();
        return groups
            .find(|(_, name)| {
                let head = name.split(':').next().unwrap_or("").trim().to_lowercase();
                name.contains(':') && (head == code || head.replace('+', "p") == code)
            })
            .map(|(id, _)| id);
    }
    let words = |s: &str| {
        s.to_lowercase()
            .replace('&', "and")
            .split(|c: char| !c.is_alphanumeric())
            .filter(|w| !w.is_empty())
            .collect::<Vec<_>>()
            .join(" ")
    };
    let ours = words(set_name_en);
    groups.find(|(_, name)| !ours.is_empty() && words(name) == ours).map(|(id, _)| id)
}

/// Numéro sans total ni zéros : « 001/102 » → « 1 », « TG01/TG30 » → « TG1 ».
pub fn short_number(number: &str) -> String {
    let head = number.split('/').next().unwrap_or(number).trim().to_uppercase();
    let prefix: String = head.chars().take_while(|c| !c.is_ascii_digit()).collect();
    let rest = head[prefix.len()..].trim_start_matches('0');
    format!("{prefix}{rest}")
}

/// Produit d'un groupe qui correspond à une carte : même numéro, et même nom quand le nôtre se lit.
/// Ses versions à part (« (Master Ball Pattern) », « (Mirror Foil) ») ne comptent que si elles sont
/// seules.
pub fn product_for_card<'a>(
    number: &str,
    name: &str,
    products: &'a [TcgProduct],
) -> Option<&'a TcgProduct> {
    let wanted = short_number(number);
    let ours = comparable_name(name);
    let same: Vec<&TcgProduct> = products
        .iter()
        .filter(|p| p.number().is_some_and(|n| short_number(n) == wanted))
        .filter(|p| !p.name.contains("Pattern)") && (ours.is_none() || comparable_name(&p.name) == ours))
        .collect();
    let plain: Vec<&TcgProduct> = same.iter().copied().filter(|p| pattern_of(&p.name).is_none()).collect();
    match (plain.as_slice(), same.as_slice()) {
        ([one], _) | ([], [one]) => Some(one),
        _ => None,
    }
}

/// Prix de marché d'une carte, en centimes de dollar : la version que montre le catalogue (holo ou
/// non), jamais la première édition s'il en existe une autre.
pub fn card_market_cents(prices: &[TcgcsvPrice], holo: bool) -> Option<i64> {
    let order: [&str; 6] = if holo {
        ["Holofoil", "Unlimited Holofoil", "Normal", "Unlimited", "1st Edition Holofoil", "1st Edition"]
    } else {
        ["Normal", "Unlimited", "Holofoil", "Unlimited Holofoil", "1st Edition", "1st Edition Holofoil"]
    };
    order
        .iter()
        .find_map(|kind| {
            prices.iter().filter(|p| p.sub_type_name == *kind).find_map(TcgcsvPrice::sold_cents)
        })
        .or_else(|| prices.iter().find_map(TcgcsvPrice::sold_cents))
}

/// Prix par produit, tous groupes confondus.
pub type PricesByProduct = HashMap<i64, Vec<TcgcsvPrice>>;

#[cfg(test)]
mod tests {
    use super::*;

    fn product(id: i64, name: &str, number: &str) -> TcgProduct {
        TcgProduct {
            product_id: id,
            name: name.into(),
            extended_data: vec![TcgField { name: "Number".into(), value: number.into() }],
        }
    }

    fn price(kind: &str, market: Option<f64>, asked: Option<f64>) -> TcgcsvPrice {
        TcgcsvPrice {
            product_id: 1,
            sub_type_name: kind.into(),
            market_price: market,
            low_price: asked,
            high_price: asked,
        }
    }

    #[test]
    fn the_catalog_already_knows_many_products() {
        let img = "https://tcgplayer-cdn.tcgplayer.com/product/575571_in_400x400.jpg";
        assert_eq!(catalog_product_id("pkmn-jp-PMCG1-001", "pkmn-jp-PMCG1", Some(img)), Some(575571));
        assert_eq!(catalog_product_id("pkmn-jp-tcg-709115", "pkmn-jp-tcg24793", None), Some(709115));
        assert_eq!(catalog_product_id("pkmn-wcd-477605", "pkmn-wcd", None), Some(477605));
        assert_eq!(catalog_product_id("pkmn-base1-4", "pkmn-base1", Some("https://assets.tcgdex.net/x")), None);
    }

    #[test]
    fn sets_find_their_group() {
        let groups = [(23599, "SV2a: Pokemon Card 151"), (23693, "SM2+: Facing a New Trial"), (1440, "Gym Heroes")];
        assert_eq!(group_for_set("pkmn-jp-SV2a", "ポケモンカード151 (SV2a)", groups), Some(23599));
        assert_eq!(group_for_set("pkmn-jp-SM2p", "", groups), Some(23693));
        assert_eq!(group_for_set("pkmn-gym1", "Gym Heroes", groups), Some(1440));
        assert_eq!(group_for_set("pkmn-jp-SV2", "", groups), None);
    }

    #[test]
    fn cards_find_their_product_by_number_and_name() {
        let products = [
            product(1, "Bulbasaur", "001/165"),
            product(2, "Bulbasaur (Master Ball Pattern)", "001/165"),
            product(3, "Ivysaur", "002/165"),
            product(4, "Mew", "151/165"),
            product(5, "Mew ex", "151/165"),
        ];
        assert_eq!(product_for_card("001/165", "Bulbasaur", &products).map(|p| p.product_id), Some(1));
        assert_eq!(product_for_card("2/165", "フシギソウ", &products).map(|p| p.product_id), Some(3));
        assert!(product_for_card("002/165", "Venusaur", &products).is_none(), "autre nom : autre carte");
        assert_eq!(product_for_card("151/165", "Mew ex", &products).map(|p| p.product_id), Some(5));
        assert!(product_for_card("151/165", "ミュウ", &products).is_none(), "deux cartes possibles");
    }

    #[test]
    fn the_common_version_gives_the_price() {
        let prices = [
            price("1st Edition Holofoil", Some(900.0), None),
            price("Unlimited Holofoil", Some(120.5), None),
        ];
        assert_eq!(card_market_cents(&prices, true), Some(12050));
        // Prix demandé sans aucune vente : pas un prix de marché.
        assert_eq!(card_market_cents(&[price("Normal", None, Some(500.0))], false), None);
    }
}
