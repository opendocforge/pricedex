//! Versions imprimées d'une carte (reverse, 1re édition, motif Poké Ball…) et leur prix américain,
//! lues chez TCGplayer.

use std::collections::{BTreeMap, HashSet};

use pricedex_domain::CardFinish;

use crate::market_sources::TcgcsvPrice;
use crate::tcgplayer_cards::{card_market_cents, short_number, PricesByProduct, TcgProduct};

/// Le « Set de Base » en 1re édition est rangé à part, avec le tirage « Shadowless ».
pub const FIRST_EDITION_GROUPS: [(&str, u64); 1] = [("pkmn-base1", 1663)];

/// Versions vendues comme une fiche à part : ce que TCGplayer écrit entre parenthèses après le nom.
const PATTERNS: [(&str, CardFinish); 13] = [
    ("Poke Ball", CardFinish::PokeBall),
    ("Master Ball", CardFinish::MasterBall),
    ("Energy Symbol", CardFinish::EnergySymbol),
    ("Friend Ball", CardFinish::FriendBall),
    ("Love Ball", CardFinish::LoveBall),
    ("Quick Ball", CardFinish::QuickBall),
    ("Dusk Ball", CardFinish::DuskBall),
    ("Team Rocket", CardFinish::TeamRocket),
    ("Reverse Holo", CardFinish::ReverseHolo),
    // Reverse des extensions japonaises.
    ("Mirror Holofoil", CardFinish::ReverseHolo),
    ("Mirror Holo", CardFinish::ReverseHolo),
    ("Mirror Foil", CardFinish::ReverseHolo),
    ("Mirror", CardFinish::ReverseHolo),
];

/// « Pikachu (Master Ball Pattern) » → « Pikachu » et sa version.
pub fn pattern_of(name: &str) -> Option<(&str, CardFinish)> {
    let (base, note) = name.strip_suffix(')')?.rsplit_once(" (")?;
    let note = note.strip_suffix(" Pattern").unwrap_or(note);
    PATTERNS.iter().find(|(text, _)| *text == note).map(|(_, finish)| (base, *finish))
}

/// Nom sans le numéro que TCGplayer ajoute parfois (« Pikachu - 010/142 »).
fn plain(name: &str) -> &str {
    match name.rsplit_once(" - ") {
        Some((head, tail)) if tail.starts_with(|c: char| c.is_ascii_digit()) => head,
        _ => name,
    }
}

/// Fiche TCGplayer d'une carte dans son groupe, et versions vendues à part, par numéro.
pub struct GroupVersions<'a> {
    by_number: BTreeMap<String, Vec<&'a TcgProduct>>,
}

impl<'a> GroupVersions<'a> {
    pub fn new(products: &'a [TcgProduct]) -> Self {
        let mut by_number: BTreeMap<String, Vec<&TcgProduct>> = BTreeMap::new();
        for p in products {
            if let Some(n) = p.number() {
                by_number.entry(short_number(n)).or_default().push(p);
            }
        }
        Self { by_number }
    }

    /// Autres versions que celle du catalogue, avec leur prix en centimes de dollar ; 0 quand la version
    /// existe sans vente connue. `cards` : les fiches qui sont déjà des cartes du catalogue (les reverses
    /// japonaises à motif y ont chacune la leur).
    pub fn of(
        &self,
        product: &TcgProduct,
        default: CardFinish,
        prices: &PricesByProduct,
        cards: &HashSet<i64>,
    ) -> BTreeMap<CardFinish, i64> {
        let own = prices.get(&product.product_id).map_or(&[][..], Vec::as_slice);
        let mut out = printed_versions(own, default);
        let same = product.number().and_then(|n| self.by_number.get(&short_number(n)));
        for p in same.into_iter().flatten().filter(|p| !cards.contains(&p.product_id)) {
            let Some((base, finish)) = pattern_of(&p.name) else { continue };
            if finish != default && plain(base) == plain(&product.name) {
                let sold = prices.get(&p.product_id).and_then(|l| card_market_cents(l, true));
                out.insert(finish, sold.unwrap_or(0));
            }
        }
        out
    }

    /// Prix de la 1re édition d'une carte dans un groupe à part.
    pub fn first_edition(&self, product: &TcgProduct, prices: &PricesByProduct) -> Option<i64> {
        let same = self.by_number.get(&short_number(product.number()?))?;
        let p = same.iter().find(|p| plain(&p.name) == plain(&product.name))?;
        first_edition(prices.get(&p.product_id)?)
    }
}

fn sold(prices: &[TcgcsvPrice], kinds: &[&str]) -> Option<i64> {
    let mut of_kind = prices.iter().filter(|p| kinds.contains(&p.sub_type_name.as_str())).peekable();
    of_kind.peek()?;
    Some(of_kind.find_map(TcgcsvPrice::sold_cents).unwrap_or(0))
}

fn first_edition(prices: &[TcgcsvPrice]) -> Option<i64> {
    sold(prices, &["1st Edition", "1st Edition Holofoil"])
}

/// Versions d'une même fiche : TCGplayer distingue l'impression (normale, holo, reverse) et l'édition.
fn printed_versions(prices: &[TcgcsvPrice], default: CardFinish) -> BTreeMap<CardFinish, i64> {
    let mut out = BTreeMap::new();
    let has = |kinds: &[&str]| prices.iter().any(|p| kinds.contains(&p.sub_type_name.as_str()));
    if let Some(cents) = sold(prices, &["Reverse Holofoil"]).filter(|_| default != CardFinish::ReverseHolo) {
        // Une carte qui n'existe qu'en reverse n'a pas d'autre version.
        if has(&["Normal", "Holofoil"]) {
            out.insert(CardFinish::ReverseHolo, cents);
        }
    }
    // Certaines cartes japonaises n'ont eu qu'une 1re édition : c'est alors la version du catalogue.
    if has(&["Normal", "Holofoil", "Unlimited", "Unlimited Holofoil"]) {
        out.extend(first_edition(prices).map(|cents| (CardFinish::FirstEdition, cents)));
    }
    // Normale et holo côte à côte : celle que le catalogue ne montre pas est une autre version.
    if has(&["Normal"]) && has(&["Holofoil"]) {
        match default {
            CardFinish::Normal => out.extend(sold(prices, &["Holofoil"]).map(|c| (CardFinish::Holo, c))),
            CardFinish::Holo => out.extend(sold(prices, &["Normal"]).map(|c| (CardFinish::Normal, c))),
            _ => {}
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tcgplayer_cards::TcgField;

    fn product(id: i64, name: &str, number: &str) -> TcgProduct {
        TcgProduct {
            product_id: id,
            name: name.into(),
            extended_data: vec![TcgField { name: "Number".into(), value: number.into() }],
        }
    }

    fn price(id: i64, kind: &str, market: Option<f64>) -> TcgcsvPrice {
        TcgcsvPrice {
            product_id: id,
            sub_type_name: kind.into(),
            market_price: market,
            low_price: None,
            high_price: None,
        }
    }

    fn market(prices: Vec<TcgcsvPrice>) -> PricesByProduct {
        let mut out = PricesByProduct::new();
        for p in prices {
            out.entry(p.product_id).or_default().push(p);
        }
        out
    }

    #[test]
    fn ball_patterns_are_versions_of_the_same_card() {
        let products = [
            product(1, "Exeggcute", "001/131"),
            product(2, "Exeggcute (Poke Ball Pattern)", "001/131"),
            product(3, "Exeggcute (Master Ball Pattern)", "001/131"),
            product(4, "Leafeon ex", "006/131"),
            product(5, "Exeggcute (Prize Pack)", "001/131"),
        ];
        let prices = market(vec![
            price(1, "Normal", Some(0.05)),
            price(1, "Reverse Holofoil", Some(0.2)),
            price(2, "Holofoil", Some(0.75)),
            price(3, "Holofoil", None),
            price(4, "Holofoil", Some(1.5)),
        ]);
        let group = GroupVersions::new(&products);
        let known = HashSet::from([1]);
        assert_eq!(
            group.of(&products[0], CardFinish::Normal, &prices, &known),
            BTreeMap::from([
                (CardFinish::ReverseHolo, 20),
                (CardFinish::PokeBall, 75),
                // Imprimée, mais jamais vendue : elle existe, sans prix.
                (CardFinish::MasterBall, 0),
            ])
        );
        assert!(group.of(&products[3], CardFinish::Holo, &prices, &known).is_empty());

        // La version Master Ball est déjà une carte du catalogue : ce n'est plus une version.
        let known = HashSet::from([1, 3]);
        assert!(!group.of(&products[0], CardFinish::Normal, &prices, &known).contains_key(&CardFinish::MasterBall));
    }

    #[test]
    fn first_editions_only_exist_where_they_were_printed() {
        let jungle = product(1, "Scyther (10)", "10/64");
        let prices = market(vec![
            price(1, "1st Edition Holofoil", Some(90.0)),
            price(1, "Unlimited Holofoil", Some(30.0)),
        ]);
        let products = [jungle];
        let group = GroupVersions::new(&products);
        let versions = group.of(&products[0], CardFinish::Holo, &prices, &HashSet::from([1]));
        assert_eq!(versions, BTreeMap::from([(CardFinish::FirstEdition, 9_000)]));
        assert_eq!(group.first_edition(&product(9, "Scyther (10)", "10/64"), &prices), Some(9_000));

        let only_first = market(vec![price(1, "1st Edition", Some(3.0))]);
        assert!(group.of(&products[0], CardFinish::Normal, &only_first, &HashSet::from([1])).is_empty());
    }
}
